package com.tony.opengbox.core.installer

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.tony.opengbox.core.model.InstalledApp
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

    private fun commit(info: ApkInfo, apk: File, userId: Int): InstallOutcome {
        if (info.minSdk > android.os.Build.VERSION.SDK_INT) {
            return InstallOutcome.Failure("该应用要求 Android ${info.minSdk}，高于当前系统")
        }

        val existing = registry.find(info.packageName)
        val pkgDir = paths.appDir(userId, info.packageName)
        val target = paths.apkFile(userId, info.packageName)
        val iconFile = paths.iconFile(userId, info.packageName)

        return runCatching {
            pkgDir.mkdirs()
            if (target.exists()) target.delete()
            if (!apk.renameTo(target) && !apk.copyTo(target, overwrite = true).let { true }) {
                error("拷贝 APK 失败")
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
            )
            registry.upsert(app)
            InstallOutcome.Success(app, reinstalled = existing != null)
        }.getOrElse { t ->
            InstallOutcome.Failure(t.message ?: "安装失败")
        }
    }

    suspend fun uninstall(packageName: String, userId: Int = ContainerPaths.DEFAULT_USER_ID): Boolean =
        withContext(Dispatchers.IO) {
            val app = registry.find(packageName) ?: return@withContext false
            registry.remove(packageName)
            paths.appDir(userId, packageName).deleteRecursively()
            paths.dataDir(userId, packageName).deleteRecursively()
            app.apkPath.let { runCatching { File(it).delete() } }
            true
        }

    private fun saveIcon(bitmap: Bitmap, dst: File): String? = runCatching {
        dst.parentFile?.mkdirs()
        dst.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        dst.absolutePath
    }.getOrNull()
}
