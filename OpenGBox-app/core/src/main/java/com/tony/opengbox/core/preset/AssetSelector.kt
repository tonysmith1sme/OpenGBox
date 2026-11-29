package com.tony.opengbox.core.preset

/**
 * Release 资产的选择与版本比较（纯逻辑，可 JVM 单测）。
 *
 * microG 的 Release 里往往同时挂着多个 APK（不同包、不同 ABI、有时还有 `.apk.zip`），
 * 之前"正则匹配第一个"的做法容易选错——装错了会得到一个装不上的包。
 * 这里改成打分选择，并显式降权 ABI 专用包与非 APK 资产。
 */
data class AssetInfo(
    val name: String,
    val url: String,
    val size: Long,
    val digest: String?,
)

object AssetSelector {

    /** x86 资产在真机上装不上，优先度最低。 */
    private val ABI_PENALTY = listOf("x86", "x86_64", "mips", "armeabi")

    /** 通用包标志：这种包所有设备都能装。 */
    private val UNIVERSAL_HINTS = listOf("universal", "all", "noarch")

    /**
     * 在候选资产里挑一个用于 [preset] 的 APK。
     *
     * 规则（同分时按列表顺序，稳定）：
     * 1. 必须匹配 [PresetPackage.assetPattern]；
     * 2. 名字以 `.apk` 结尾（`.apk.zip` 之类跳过）；
     * 3. 带 `universal` 加分，带 x86/mips/armeabi 减分；
     * 4. 体积为 0（GitHub 元数据缺失）减分。
     */
    fun select(assets: List<AssetInfo>, preset: PresetPackage): AssetInfo? {
        val candidates = assets.filter { asset ->
            asset.name.lowercase().endsWith(".apk") && preset.assetPattern.matches(asset.name)
        }
        if (candidates.isEmpty()) return null
        return candidates.maxByOrNull { score(it) }
    }

    fun score(asset: AssetInfo): Int {
        val n = asset.name.lowercase()
        var score = 100
        if (UNIVERSAL_HINTS.any { n.contains(it) }) score += 20
        if (ABI_PENALTY.any { n.contains(it) }) score -= 50
        if (asset.size <= 0) score -= 10
        if (asset.digest != null) score += 5
        return score
    }

    /**
     * 容错的版本比较（`0.3.2.2`、`v0.3.2`、`1.0.0-beta1` 都能比）。
     *
     * @return 负数表示 [a] 更旧，0 相同，正数更[新]
     */
    fun compare(a: String, b: String): Int {
        val pa = parse(a)
        val pb = parse(b)
        val size = maxOf(pa.first.size, pb.first.size)
        for (i in 0 until size) {
            val x = pa.first.getOrElse(i) { 0 }
            val y = pb.first.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        // 数字段相同：正式版 > 预发布版（beta/rc）
        return when {
            pa.second.isEmpty() && pb.second.isEmpty() -> 0
            pa.second.isEmpty() -> 1
            pb.second.isEmpty() -> -1
            else -> pa.second.compareTo(pb.second)
        }
    }

    fun isNewer(candidate: String, installed: String): Boolean = compare(candidate, installed) > 0

    private fun parse(version: String): Pair<List<Int>, String> {
        val cleaned = version.trim().removePrefix("v").removePrefix("V")
        val dash = cleaned.indexOfFirst { it == '-' || it == '+' }
        val numeric = if (dash >= 0) cleaned.substring(0, dash) else cleaned
        val suffix = if (dash >= 0) cleaned.substring(dash + 1) else ""
        val parts = numeric.split('.', '_')
            .map { segment -> segment.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        return parts to suffix
    }
}
