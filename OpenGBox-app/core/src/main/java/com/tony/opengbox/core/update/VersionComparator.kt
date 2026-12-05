package com.tony.opengbox.core.update

/**
 * 版本号比较（只服务于"有没有新版本"，不做完整 semver 语义）。
 *
 * 现实中 tag 的形状很杂：`v0.2.0`、`0.2.0`、`0.2.0-beta1`、`0.2`、`release-2024.11.3`。
 * 规则：
 * 1. 去掉前缀 `v/V`，按非数字字符切成数字段（`0.2.0-beta1` → `0,2,0,1`）；
 * 2. 从左到右逐段比较，缺的段按 0 处理（`0.2` == `0.2.0`）；
 * 3. 数字全等 → 视为"同版本"（`v0.2.0+build5` 不会因为 build 号被认为是新版本）。
 */
object VersionComparator {

    /** 切出数字段（忽略字母前缀/后缀与分隔符）。 */
    fun numericParts(version: String): List<Long> =
        Regex("\\d+").findAll(version.trim().removePrefix("v").removePrefix("V"))
            .map { it.value.toLongOrNull() ?: 0L }
            .toList()

    /** @return >0 表示 [a] 比 [b] 新，0 表示相同，<0 表示更旧 */
    fun compare(a: String, b: String): Int {
        val left = numericParts(a)
        val right = numericParts(b)
        val size = maxOf(left.size, right.size)
        for (i in 0 until size) {
            val l = left.getOrElse(i) { 0L }
            val r = right.getOrElse(i) { 0L }
            if (l != r) return if (l > r) 1 else -1
        }
        return 0
    }

    fun isNewer(remoteTag: String, localVersion: String): Boolean = compare(remoteTag, localVersion) > 0

    /** 展示用：去掉前缀 `v`，空值回退成"未知"。 */
    fun display(tag: String): String = tag.trim().removePrefix("v").removePrefix("V").ifBlank { "未知" }
}
