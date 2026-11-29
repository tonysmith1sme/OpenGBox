package com.tony.opengbox.core.installer

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build

/** 宿主系统上已安装、且可从容器库"导入"的应用。 */
data class HostApp(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val apkPath: String?,
    val icon: Bitmap?,
)

/**
 * 扫描宿主已安装的桌面应用（等价于 GBox 的"克隆已安装应用"入口）。
 *
 * 只读 `queryIntentActivities(MAIN/LAUNCHER)`，不请求 QUERY_ALL_PACKAGES 权限，
 * 依赖 Manifest 里的 `<queries>` 声明（见 app/AndroidManifest.xml）。
 */
class HostAppScanner(private val context: Context) {

    fun scan(excludePackages: Set<String> = emptySet()): List<HostApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())

        return resolved.asSequence()
            .mapNotNull { it.activityInfo?.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != context.packageName && it.packageName !in excludePackages }
            .map { ai ->
                val pi = runCatching {
                    if (Build.VERSION.SDK_INT >= 33) {
                        pm.getPackageInfo(ai.packageName, PackageManager.PackageInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(ai.packageName, 0)
                    }
                }.getOrNull()

                HostApp(
                    packageName = ai.packageName,
                    label = runCatching { pm.getApplicationLabel(ai).toString() }
                        .getOrDefault(ai.packageName),
                    versionName = pi?.versionName.orEmpty(),
                    versionCode = when {
                        pi == null -> 0L
                        Build.VERSION.SDK_INT >= 28 -> pi.longVersionCode
                        else -> @Suppress("DEPRECATION") pi.versionCode.toLong()
                    },
                    apkPath = ai.sourceDir,
                    icon = runCatching { pm.getApplicationIcon(ai) }.getOrNull()?.toBitmap(96),
                )
            }
            .sortedBy { it.label.lowercase() }
            .toList()
    }

    private fun android.graphics.drawable.Drawable.toBitmap(size: Int): Bitmap {
        val w = intrinsicWidth.takeIf { it > 0 } ?: size
        val h = intrinsicHeight.takeIf { it > 0 } ?: size
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        setBounds(0, 0, canvas.width, canvas.height)
        draw(canvas)
        return Bitmap.createScaledBitmap(bmp, size, size, true)
    }
}
