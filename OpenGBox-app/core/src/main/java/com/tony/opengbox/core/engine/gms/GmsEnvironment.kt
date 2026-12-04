package com.tony.opengbox.core.engine.gms

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.tony.opengbox.core.engine.model.GmsStatus

/**
 * 探测宿主设备上的 GMS 环境。
 *
 * 判定 microG 的依据（按可靠性排序）：
 * 1. 应用名包含 "microG"；
 * 2. versionCode 远小于官方量级（microG 的 0.3.x 是 3 位数/4 位数，官方是 2.5e8 量级）。
 *
 * 复刻说明：GBox 用 `GMS_PACKAGE_HASH` 判宿主 GMS 是否官方包（docs/04 §4.4）；
 * 我们这里用更保守的启发式，避免硬编码哈希随 Google 版本失效。
 */
class GmsEnvironment(private val context: Context) {

    fun detect(): GmsStatus {
        val pi = packageInfo(GMS_PACKAGE) ?: return GmsStatus(GmsStatus.Kind.NONE)

        val versionCode = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
        val versionName = pi.versionName.orEmpty()
        val label = runCatching {
            val ai = pi.applicationInfo ?: return@runCatching ""
            context.packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault("")

        val looksMicroG = label.contains("microG", ignoreCase = true) ||
            versionName.contains("microG", ignoreCase = true) ||
            versionCode < MICROG_VERSION_CEILING

        return GmsStatus(
            kind = if (looksMicroG) GmsStatus.Kind.MICROG else GmsStatus.Kind.GOOGLE,
            versionName = versionName,
            versionCode = versionCode,
            label = label,
        )
    }

    /** Play 商店是否存在（用于提示"为什么需要 microG"）。 */
    fun hasPlayStore(): Boolean = packageInfo(PLAY_PACKAGE) != null

    fun hasMicroGCompanion(): Boolean = packageInfo(MGC_PACKAGE) != null

    private fun packageInfo(pkg: String): android.content.pm.PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(pkg, 0)
        }
    }.getOrNull()

    companion object {
        const val GMS_PACKAGE = "com.google.android.gms"
        const val PLAY_PACKAGE = "com.android.vending"
        const val MGC_PACKAGE = "com.android.vending.mgc"

        /** microG 的版本号上限（官方 GMS 从 2019 年起就已超过 1e8）。 */
        private const val MICROG_VERSION_CEILING = 10_000_000L
    }
}
