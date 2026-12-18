package com.tony.opengbox.core.installer

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.storage.AppRegistry
import com.tony.opengbox.core.storage.ContainerPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed interface InstallOutcome {
    data class Success(val app: InstalledApp, val reinstalled: Boolean) : InstallOutcome
    data class Failure(val reason: String, val legacyStatus: Int = -110) : InstallOutcome
}

/**
 * 把 APK 装进"容器库"：拷贝到私有目录 + 解析 + 登记，**不进入系统 PackageManager**。
 *
 * 流程（与 docs/附录B 一致）：
 * ```
 * Uri/File → cache/staging/base.apk
 *          → PackageManager.getPackageArchiveInfo 校验
 *          → files/container/users/<id>/apps/<pkg>/base.apk
 *          → icon.png + apps.json 登记（slot / virtualUid）
 * ```
 */
class AppInstaller(
    private val context: Context,
    private val paths: ContainerPaths,
    private val registry: AppRegistry,
    private val inspector: ApkInspector,
) {

    suspend fun install(uri: Uri, userId: Int = ContainerPaths.DEFAULT_USER_ID): InstallOutcome =
        withContext(Dispatchers.IO) {
            val staged = File(paths.stagingDir(context), "install-${System.currentTimeMillis()}.apk")
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    staged.outputStream().use { output -> input.copyTo(output) }
                } ?: return@withContext InstallOutcome.Failure("无法读取所选文件")
                installFile(staged, userId)
            } catch (t: Throwable) {
                InstallOutcome.Failure(t.message ?: t.javaClass.simpleName)
            } finally {
                staged.delete()
            }
        }

    /**
     * 安装一个文件。
     *
     * 输入可能是单个 APK，也可能是容器（`.apks` / `.xapk` / `.apkm` / `.apkx`，
     * 甚至被改名的 ZIP）。容器先交给 [BundleExtractor] 解出 base + split，
     * 再按普通安装提交 —— split 必须一起进容器，否则 App Bundle 应用缺资源会闪退。
     */
    suspend fun installFile(apk: File, userId: Int = ContainerPaths.DEFAULT_USER_ID): InstallOutcome =
        withContext(Dispatchers.IO) {
            val workDir = File(paths.stagingDir(context), "bundle-${System.currentTimeMillis()}")
            // extractIfContainer 本身返回 Result，不要再套一层 runCatching（会得到 Result<Result<…>>）
            val bundle = BundleExtractor(context).extractIfContainer(apk, workDir)
                .getOrElse { t ->
                    workDir.deleteRecursively()
                    return@withContext InstallOutcome.Failure(
                        "解包失败：${t.message ?: t.javaClass.simpleName}",
                    )
                }

            try {
                if (bundle != null) {
                    val label = bundle.kind.label
                    when (val r = inspector.inspect(bundle.base)) {
                        is InspectResult.Error -> InstallOutcome.Failure("[$label] ${r.reason}")
                        is InspectResult.Ok -> commit(
                            info = r.info,
                            apk = bundle.base,
                            splits = bundle.splits,
                            obb = bundle.obb,
                            userId = userId,
                            sourceLabel = label,
                        )
                    }
                } else {
                    when (val r = inspector.inspect(apk)) {
                        is InspectResult.Error -> InstallOutcome.Failure(r.reason)
                        is InspectResult.Ok -> commit(r.info, apk, userId = userId)
                    }
                }
            } finally {
                if (bundle != null) bundle.cleanup() else workDir.deleteRecursively()
            }
        }

    /**
     * 从宿主已安装应用导入（"克隆"）：把系统的 `base.apk` 复制进容器库。
     * 与 GBox 的 `SDK().y("package:" + pkg, cfg)` 语义一致——容器自己保存一份 APK。
     */
    suspend fun importFromHost(
        hostApkPath: String?,
        userId: Int = ContainerPaths.DEFAULT_USER_ID,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        if (hostApkPath.isNullOrBlank()) {
            return@withContext InstallOutcome.Failure("无法读取该应用的安装包路径")
        }
        val src = File(hostApkPath)
        if (!src.isFile) return@withContext InstallOutcome.Failure("安装包不可读：$hostApkPath")

        val staged = File(paths.stagingDir(context), "import-${System.currentTimeMillis()}.apk")
        try {
            src.copyTo(staged, overwrite = true)
            installFile(staged, userId)
        } catch (t: Throwable) {
            InstallOutcome.Failure(t.message ?: t.javaClass.simpleName)
        } finally {
            staged.delete()
        }
    }

    /** Session payloads already identify base and selected configuration splits. */
    suspend fun installSession(base: File, splits: List<File>): InstallOutcome = withContext(Dispatchers.IO) {
        when (val result = inspector.inspect(base)) {
            is InspectResult.Error -> InstallOutcome.Failure(result.reason, -2)
            is InspectResult.Ok -> commit(result.info, base, splits = splits, userId = ContainerPaths.DEFAULT_USER_ID)
        }
    }
    private fun commit(
        info: ApkInfo,
        apk: File,
        splits: List<File> = emptyList(),
        obb: List<File> = emptyList(),
        userId: Int,
        instanceId: Int = 1,
        sourceLabel: String? = null,
    ): InstallOutcome {
        if (info.minSdk > android.os.Build.VERSION.SDK_INT) {
            return InstallOutcome.Failure("该应用要求 Android ${info.minSdk}，高于当前系统", -12)
        }

        ApkSetIdentity.validateBase(info.packageName, info.versionCode, ManifestLauncher.resolve(apk))?.let {
            return InstallOutcome.Failure(it, -2)
        }
        val splitManifests = splits.map { ManifestLauncher.resolve(it) }
        ApkSetIdentity.validate(info.packageName, info.versionCode, splitManifests)?.let {
            return InstallOutcome.Failure(it, -2)
        }
        val existing = registry.find(info.packageName, instanceId)
        val pkgDir = paths.appDir(userId, info.packageName, instanceId)
        val target = paths.apkFile(userId, info.packageName, instanceId)
        val iconFile = paths.iconFile(userId, info.packageName, instanceId)

        var prepared: File? = null
        return runCatching {
            val stage = java.nio.file.Files.createTempDirectory(paths.stagingDir(context).toPath(), "commit-").toFile()
            prepared = stage
            val stagedBase = File(stage, "base.apk")
            apk.copyTo(stagedBase)
            val stagedSplits = splits.mapIndexed { index, file ->
                File(stage, "split-$index.apk").also { file.copyTo(it) }
            }
            pkgDir.mkdirs()
            if (target.exists()) target.delete()
            if (!stagedBase.renameTo(target)) {
                stagedBase.copyTo(target, overwrite = true)
            }

            // split APK 落到包目录；重装时先清掉上一份，避免残留旧配置
            pkgDir.listFiles { f ->
                f.isFile && f.name.startsWith("split-") && f.name.endsWith(".apk")
            }?.forEach { runCatching { it.delete() } }

            val splitPaths = ArrayList<String>(splits.size)
            stagedSplits.forEachIndexed { index, file ->
                val splitTarget = File(pkgDir, "split-$index.apk")
                file.copyTo(splitTarget, overwrite = true)
                splitPaths += splitTarget.absolutePath
            }

            // OBB 不走包目录：guest 读 Android/obb/<pkg>/ 时被路径规则映射到
            // dataDir/external/obb，所以直接放那里
            if (obb.isNotEmpty()) {
                val obbDir = File(paths.dataDir(userId, info.packageName, instanceId), "external/obb")
                if (obbDir.mkdirs() || obbDir.isDirectory) {
                    obbDir.listFiles { f -> f.name.endsWith(".obb") }?.forEach { runCatching { it.delete() } }
                    obb.filter { it.isFile }.forEach { file ->
                        runCatching { file.copyTo(File(obbDir, file.name), overwrite = true) }
                    }
                }
            }

            val iconPath = info.icon?.let { bmp -> saveIcon(bmp, iconFile) }

            val app = InstalledApp(
                packageName = info.packageName,
                label = info.label,
                versionName = info.versionName,
                versionCode = info.versionCode,
                userId = userId,
                virtualUid = existing?.virtualUid ?: registry.nextVirtualUid(),
                slot = existing?.slot ?: registry.allocateSlot(),
                abi = info.abi,
                minSdk = info.minSdk,
                targetSdk = info.targetSdk,
                installedAt = System.currentTimeMillis(),
                apkPath = target.absolutePath,
                iconPath = iconPath,
                launchComponent = info.launchComponent,
                signatures = info.signatures,
                sizeBytes = info.sizeBytes,
                splits = splitPaths,
                splitNames = splitManifests.map { requireNotNull(it.splitName) },
                instanceId = instanceId,
            )
            registry.upsert(app)
            InstallOutcome.Success(app, reinstalled = existing != null)
        }.also { prepared?.deleteRecursively()
        }.getOrElse { t ->
            InstallOutcome.Failure(t.message ?: "安装失败")
        }
    }

    suspend fun uninstall(
        packageName: String,
        instanceId: Int = 1,
        userId: Int = ContainerPaths.DEFAULT_USER_ID,
    ): Boolean = withContext(Dispatchers.IO) {
        val app = registry.find(packageName, instanceId) ?: return@withContext false
        if (app.userId != userId) return@withContext false
        com.tony.opengbox.core.storage.GuestLocaleStore(paths.root).set(app, "")
        com.tony.opengbox.core.engine.gms.compat.ComponentStateStore(
            paths.componentStateDir(app.userId, app.instanceId),
        ).removePackage(packageName)
        registry.remove(packageName, instanceId)
        paths.appDir(userId, packageName, instanceId).deleteRecursively()
        paths.dataDir(userId, packageName, instanceId).deleteRecursively()
        app.apkPath.let { runCatching { File(it).delete() } }
        true
    }

    /**
     * 多开：为已有应用创建一个独立实例（独立的 APK 目录、数据目录、槽位与虚拟 uid）。
     *
     * 不复制应用数据（副本是"新装一份"），只复用同一份 APK 内容。
     */
    suspend fun createInstance(
        source: InstalledApp,
        userId: Int = ContainerPaths.DEFAULT_USER_ID,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        runCatching {
            val instanceId = registry.allocateInstanceId(source.packageName)
            val sourceFiles = com.tony.opengbox.core.engine.client.GuestApkFiles.requireComplete(source)
            val srcApk = sourceFiles.first()

            val pkgDir = paths.appDir(userId, source.packageName, instanceId).apply { mkdirs() }
            val target = paths.apkFile(userId, source.packageName, instanceId)
            srcApk.copyTo(target, overwrite = true)

            // split 一起复制
            val splitPaths = ArrayList<String>(source.splits.size)
            sourceFiles.drop(1).forEachIndexed { index, file ->
                val splitTarget = File(pkgDir, "split-$index.apk")
                file.copyTo(splitTarget, overwrite = true)
                splitPaths += splitTarget.absolutePath
            }

            // 图标一起复制（没有就留空）
            val iconPath = source.iconPath?.let { path ->
                val src = File(path)
                if (!src.isFile) null else {
                    val dst = paths.iconFile(userId, source.packageName, instanceId)
                    src.copyTo(dst, overwrite = true)
                    dst.absolutePath
                }
            }

            val clone = source.copy(
                userId = userId,
                virtualUid = registry.nextVirtualUid(),
                slot = registry.allocateSlot(),
                installedAt = System.currentTimeMillis(),
                apkPath = target.absolutePath,
                iconPath = iconPath,
                splits = splitPaths,
                instanceId = instanceId,
            )
            registry.upsert(clone)
            InstallOutcome.Success(clone, reinstalled = false)
        }.getOrElse { InstallOutcome.Failure(it.message ?: "创建多开失败") }
    }

    private fun saveIcon(bitmap: Bitmap, dst: File): String? = runCatching {
        dst.parentFile?.mkdirs()
        dst.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        dst.absolutePath
    }.getOrNull()
}
