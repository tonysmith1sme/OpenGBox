package com.tony.opengbox.core.installer

/**
 * 判断一个 APK 是 base 还是 split（纯逻辑，可 JVM 单测）。
 *
 * 依据是 APK manifest 里的 `split=` 属性：base APK 没有它，split 有名字
 * （`config.arm64_v8a`、`config.zh` 之类）。`PackageManager` 把两种命名放在
 * 两个地方，任一有值都算 split：
 *
 * - `PackageInfo.splitNames`（现代 API 的主要来源）
 * - `ApplicationInfo.splitNames`（个别 ROM / API 版本才填）
 */
internal object BundleSplitRules {

    /** @return split 名；base APK 返回空串。 */
    fun firstSplitName(
        packageSplitNames: Array<out String>?,
        appSplitNames: Array<out String>?,
    ): String {
        packageSplitNames?.firstOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        appSplitNames?.firstOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        return ""
    }

    fun isBase(
        packageSplitNames: Array<out String>?,
        appSplitNames: Array<out String>?,
    ): Boolean = firstSplitName(packageSplitNames, appSplitNames).isEmpty()
}
