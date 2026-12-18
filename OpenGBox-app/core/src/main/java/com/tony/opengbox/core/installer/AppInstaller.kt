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
    private val installUserId: Int = ContainerPaths.DEFAULT_USER_ID,
) {
    private val publication = PackagePublication(paths, registry, installUserId)

    suspend fun install(uri: Uri, userId: Int = installUserId): InstallOutcome =
        withContext(Dispatchers.IO) {
            val staged = File.createTempFile("install-", ".apk", paths.stagingDir(context))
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
    suspend fun installFile(apk: File, userId: Int = installUserId): InstallOutcome =
        withContext(Dispatchers.IO) {
            val workDir = File(paths.stagingDir(context), "bundle-${java.util.UUID.randomUUID()}")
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

    /** Only import the exact package still installed at the selected path.
     * The platform has already selected its ABI, features and configurations. */
    @Suppress("DEPRECATION")
    suspend fun importFromHost(
        hostApkPath: String?,
        userId: Int = installUserId,
        expectedPackage: String? = null,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        if (hostApkPath.isNullOrBlank()) return@withContext InstallOutcome.Failure("无法读取该应用的安装包路径")
        runCatching {
            val source = File(hostApkPath).canonicalFile
            val pkg = expectedPackage ?: requireNotNull(ManifestLauncher.resolve(source).packageName)
            val pm = context.packageManager
            fun installed(): List<File> {
                val current = pm.getApplicationInfo(pkg, 0)
                require(current.packageName == pkg && File(current.sourceDir).canonicalFile == source) {
                    "设备上的安装包已变化，请刷新后重试"
                }
                return listOf(source) + current.splitSourceDirs.orEmpty().map { File(it).canonicalFile }
            }
            val files = installed()
            require(files.distinct().size == files.size && files.all { it.isFile && it.canRead() }) {
                "应用包含无法读取的分包"
            }
            val result = inspector.inspect(source)
            if (result is InspectResult.Error) return@runCatching InstallOutcome.Failure(result.reason, -2)
            val info = (result as InspectResult.Ok).info
            require(info.packageName == pkg && installed() == files) { "读取期间设备应用已更新，请重试" }
            // PackagePublication copies and checks the complete set before replacing the old version.
            commit(info, source, files.drop(1), userId = userId)
        }.getOrElse { InstallOutcome.Failure(it.message ?: "无法导入设备应用") }
    }

    /** Session payloads already identify base and selected configuration splits. */
    suspend fun installSession(
        base: File, splits: List<File>, userId: Int = installUserId, instanceId: Int = 1,
        beforeRegistration: (InstalledApp) -> Unit = {},
    ): InstallOutcome = withContext(Dispatchers.IO) {
        when (val result = inspector.inspect(base)) {
            is InspectResult.Error -> InstallOutcome.Failure(result.reason, -2)
            is InspectResult.Ok -> commit(result.info, base, splits = splits, userId = userId,
                instanceId = instanceId, beforeRegistration = beforeRegistration)
        }
    }
    internal suspend fun installPayload(
        files: List<File>, packageName: String?, installer: String, userId: Int,
        installerInstance: Int, inherit: Boolean, removed: Set<String>,
        beforeRegistration: (InstalledApp) -> Unit,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        runCatching {
            require(userId == installUserId) { "当前用户与安装请求不一致" }
            val incoming = files.map { SessionApkSet.Item(it) }
            val pkg = packageName?.takeIf { it.isNotBlank() }
                ?: requireNotNull(incoming.firstOrNull()?.manifest?.packageName) { "Missing session package" }
            val instance = if (pkg == installer) installerInstance else 1
            publication.exclusive {
                val current = registry.find(pkg, instance)
                val inherited = if (!inherit) null else {
                    require(current != null && current.userId == userId) { "No installed version to inherit" }
                    com.tony.opengbox.core.engine.client.GuestApkFiles.requireComplete(current)
                        .map { SessionApkSet.Item(it) }
                }
                val plan = SessionApkSet.plan(pkg, incoming, inherited, removed)
                when (val result = inspector.inspect(plan.first())) {
                    is InspectResult.Error -> InstallOutcome.Failure(result.reason, -2)
                    is InspectResult.Ok -> {
                        require(result.info.packageName == pkg)
                        commitLocked(result.info, plan.first(), plan.drop(1), emptyList(),
                            userId, instance, beforeRegistration)
                    }
                }
            }
        }.getOrElse(::failure)
    }

    private fun failure(error: Throwable): InstallOutcome.Failure = InstallOutcome.Failure(
        error.message ?: "安装失败",
        when (error) {
            is ApkSetVerifier.Rejected -> error.status
            is IllegalArgumentException -> -2
            else -> -110
        },
    )

    private fun commit(
        info: ApkInfo,
        apk: File,
        splits: List<File> = emptyList(),
        obb: List<File> = emptyList(),
        userId: Int,
        instanceId: Int = 1,
        beforeRegistration: (InstalledApp) -> Unit = {},
    ): InstallOutcome = runCatching {
        publication.exclusive {
            commitLocked(info, apk, splits, obb, userId, instanceId, beforeRegistration)
        }
    }.getOrElse(::failure)

    private fun PackagePublication.Scope.commitLocked(
        info: ApkInfo, apk: File, splits: List<File>, obb: List<File>, userId: Int,
        instanceId: Int, beforeRegistration: (InstalledApp) -> Unit,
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
        if (userId != installUserId) return InstallOutcome.Failure("当前用户与安装请求不一致")
        val existing = registry.find(info.packageName, instanceId)
        require(instanceId == 1 || existing != null) { "目标分身不存在" }
        val desired = InstalledApp(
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
            installedAt = 0,
            apkPath = paths.apkFile(userId, info.packageName, instanceId).absolutePath,
            iconPath = null,
            launchComponent = info.launchComponent,
            signatures = info.signatures,
            sizeBytes = info.sizeBytes,
            splitNames = splitManifests.map { requireNotNull(it.splitName) },
            instanceId = instanceId,
            legacyPreferences = existing?.legacyPreferences ?: false,
        )
        val app = publish(desired, apk, splits, obb, icon = info.icon?.let { bitmap ->
            { file -> file.outputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.fd.sync()
            } }
        }, register = { prepared ->
            beforeRegistration(prepared)
            registry.upsert(prepared)
        })
        return InstallOutcome.Success(app, reinstalled = existing != null)
    }

    suspend fun uninstall(
        packageName: String,
        instanceId: Int = 1,
        userId: Int = installUserId,
    ): Boolean = withContext(Dispatchers.IO) {
        publication.exclusive {
            val app = registry.find(packageName, instanceId) ?: return@exclusive false
            if (userId != installUserId || app.userId != userId) return@exclusive false
            val slots = com.tony.opengbox.core.engine.proxy.ProcessSlotStore(context)
            registry.remove(packageName, instanceId)
            val retired = try {
                slots.retireInstance(app.processKey)
            } catch (failure: Throwable) {
                registry.upsert(app)
                throw failure
            }
            if (!retired) {
                registry.upsert(app)
                return@exclusive false
            }
            // The registration is gone, and no surviving guest can enqueue more work.
            // Each pending job must match the retired installation before cancellation.
            try {
                val scheduler = context.getSystemService(android.app.job.JobScheduler::class.java)
                com.tony.opengbox.core.engine.systemservice.GuestJobScheduler(
                    context, packageName, scheduler, userId = userId, instanceId = instanceId,
                    installation = app.installationId,
                ).cancelInAllNamespaces()
            } catch (failure: Exception) {
                // Delivery also validates installation identity after a scheduler failure.
                com.tony.opengbox.core.engine.logger.Logger.w("Failed to retire jobs: ${failure.javaClass.simpleName}")
            }
            runCatching {
                com.tony.opengbox.core.engine.systemservice.GuestAlarmRegistry.cancel(context, app)
            }.onFailure { com.tony.opengbox.core.engine.logger.Logger.w("Failed to retire alarms: ${it.javaClass.simpleName}") }
            runCatching {
                com.tony.opengbox.core.engine.systemservice.GuestNotificationLedger.retire(context, app)
            }.onFailure { com.tony.opengbox.core.engine.logger.Logger.w("Failed to retire notifications: ${it.javaClass.simpleName}") }
            com.tony.opengbox.core.storage.GuestLocaleStore(paths.root).set(app, "")
            com.tony.opengbox.core.engine.gms.compat.ComponentStateStore(
                paths.componentStateDir(app.userId, app.instanceId),
            ).removePackage(packageName)
            paths.appDir(userId, packageName, instanceId).deleteRecursively()
            paths.dataDir(userId, packageName, instanceId).deleteRecursively()
            true
        }
    }

    /** 多开只复用安装包和图标，副本有自己的应用数据、槽位和虚拟 UID。 */
    suspend fun createInstance(
        source: InstalledApp,
        userId: Int = installUserId,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        runCatching {
            publication.exclusive {
                require(source.userId == installUserId && userId == installUserId)
                val current = requireNotNull(registry.find(source.packageName, source.instanceId)) { "原应用不存在" }
                val files = com.tony.opengbox.core.engine.client.GuestApkFiles.requireComplete(current)
                val desired = current.copy(
                    virtualUid = registry.nextVirtualUid(),
                    slot = registry.allocateSlot(),
                    instanceId = registry.allocateInstanceId(current.packageName),
                    legacyPreferences = false,
                )
                val icon = current.iconPath?.let(::File)?.takeIf { it.isFile }
                val app = publish(desired, files.first(), files.drop(1), icon = icon?.let { src ->
                    { dst -> src.copyTo(dst); Unit }
                })
                InstallOutcome.Success(app, reinstalled = false)
            }
        }.getOrElse { InstallOutcome.Failure(it.message ?: "创建多开失败") }
    }
}
