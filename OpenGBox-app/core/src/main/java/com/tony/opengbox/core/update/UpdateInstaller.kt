package com.tony.opengbox.core.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/**
 * 把下载好的 APK 交给**系统安装器**（自更新不经过容器）。
 *
 * 三件事缺一不可：
 * 1. `REQUEST_INSTALL_PACKAGES` 权限（manifest 声明，targetSdk 26+ 必需）；
 * 2. 用户允许"安装未知应用"（`canRequestPackageInstalls()`，没有就引导去设置页）；
 * 3. `FileProvider` 提供的 `content://` URI + `FLAG_GRANT_READ_URI_PERMISSION`
 *    （Android 7 起禁止 `file://` 直传）。
 */
class UpdateInstaller(private val context: Context) {

    /** 是否已被允许安装未知应用（API 26 以下恒为 true）。 */
    fun canInstallPackages(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
    }

    /** "安装未知应用"授权页（针对本应用）。 */
    fun unknownSourcesIntent(): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** 系统安装器的拉起 Intent（也可以自己先 startActivity，便于单测断言）。 */
    fun buildInstallIntent(apk: File): Intent {
        val uri = contentUri(apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun contentUri(apk: File): Uri =
        FileProvider.getUriForFile(context, UpdateDownloader.authorityFor(context.packageName), apk)

    /**
     * 发起安装。
     *
     * @return 结果说明；`NeedsPermission` 表示要让用户先去授权
     */
    fun launch(apk: File): Result {
        if (!apk.isFile || apk.length() == 0L) return Result.Failed("安装包不存在或为空：${apk.name}")
        if (!canInstallPackages()) return Result.NeedsPermission
        return runCatching {
            val intent = buildInstallIntent(apk).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            Result.Started
        }.getOrElse { Result.Failed("无法打开安装器：${it.javaClass.simpleName}: ${it.message}") }
    }

    sealed interface Result {
        data object Started : Result
        data object NeedsPermission : Result
        data class Failed(val message: String) : Result
    }

    companion object {
        const val APK_MIME = "application/vnd.android.package-archive"
    }
}
