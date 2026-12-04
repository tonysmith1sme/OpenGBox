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
    data class Failure(val reason: String) : InstallOutcome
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

    suspend fun installFile(apk: File, userId: Int = ContainerPaths.DEFAULT_USER_ID): InstallOutcome =
        withContext(Dispatchers.IO) {
            when (val r = inspector.inspect(apk)) {
                is InspectResult.Error -> InstallOutcome.Failure(r.reason)
                is InspectResult.Ok -> commit(r.info, apk, userId)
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

    private fun commit(info: ApkInfo, apk: File, userId: Int, instanceId: Int = 1): InstallOutcome {
        if (info.minSdk > android.os.Build.VERSION.SDK_INT) {
            return InstallOutcome.Failure("该应用要求 Android ${info.minSdk}，高于当前系统")
        }

        val existing = registry.find(info.packageName, instanceId)
        val pkgDir = paths.appDir(userId, info.packageName, instanceId)
        val target = paths.apkFile(userId, info.packageName, instanceId)
        val iconFile = paths.iconFile(userId, info.packageName, instanceId)

        return runCatching {
            pkgDir.mkdirs()
            if (target.exists()) target.delete()
            if (!apk.renameTo(target)) {
                apk.copyTo(target, overwrite = true)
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
                instanceId = instanceId,
            )
            registry.upsert(app)
            InstallOutcome.Success(app, reinstalled = existing != null)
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
            val srcApk = File(source.apkPath)
            if (!srcApk.isFile) return@runCatching InstallOutcome.Failure("源实例的 APK 不存在")

            val pkgDir = paths.appDir(userId, source.packageName, instanceId).apply { mkdirs() }
            val target = paths.apkFile(userId, source.packageName, instanceId)
            srcApk.copyTo(target, overwrite = true)

            // split 一起复制
            val splitPaths = ArrayList<String>(source.splits.size)
            source.splits.map(::File).filter { it.isFile }.forEachIndexed { index, file ->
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
