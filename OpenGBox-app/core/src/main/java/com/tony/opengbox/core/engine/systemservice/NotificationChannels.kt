package com.tony.opengbox.core.engine.systemservice

/**
 * 一条 guest 通知渠道（从 `createNotificationChannel` 的 parcel 里抓下来的）。
 *
 * 为什么需要：guest 的渠道建在我们进程名下，系统会以"包名与调用方不符"拒绝；
 * 而所有通知都被塞进同一个宿主渠道的话，**应用自建的渠道（重要度/声音/免打扰）就丢了**，
 * 用户在系统设置里也没法按渠道调。
 *
 * 做法：抓下渠道定义 → 在宿主侧重建一个**同参数**的渠道（id 加前缀避免与其它应用撞名），
 * 发通知时用这个宿主渠道 id。
 */
data class GuestChannel(
    val packageName: String,
    val id: String,
    val name: String,
    /** `NotificationManager.IMPORTANCE_*`，0..5。 */
    val importance: Int,
    val soundUri: String? = null,
    val vibration: Boolean = false,
    val lights: Boolean = false,
    val description: String? = null,
)

/** 渠道 id 映射与"是否像一条合法渠道"的纯逻辑（可 JVM 单测）。 */
object ChannelMapping {

    /** 宿主侧渠道 id 的前缀：区分容器渠道与宿主自己的渠道。 */
    const val PREFIX = "g:"

    /** id 上限（`NotificationChannel` 对 id 长度有限制，太长会被系统截断/拒绝）。 */
    private const val MAX_ID = 120

    /**
     * guest 渠道 id → 宿主渠道 id。
     *
     * 带上包名是为了多开/多应用之间不撞名；非法字符替换掉，超长截断。
     */
    fun hostId(packageName: String, guestChannelId: String): String {
        val raw = PREFIX + packageName + ":" + guestChannelId
        val sanitized = raw.map { ch ->
            if (ch.isLetterOrDigit() || ch in ":_-.") ch else '_'
        }.joinToString("")
        if (sanitized.length <= MAX_ID) return sanitized
        // 超长：截断 + 短哈希（保留区分度），保证总长不超过上限
        val suffix = ":" + Integer.toHexString(raw.hashCode())
        return sanitized.take(MAX_ID - suffix.length) + suffix
    }

    /** importance 是否落在系统允许的范围（用来判断 parcel 解析是否靠谱）。 */
    fun plausibleImportance(value: Int): Boolean = value in 0..5

    /** 渠道名兜底：很多应用 `setName("")`，宿主渠道必须有名字才好辨认。 */
    fun displayName(appLabel: String, channelName: String?): String {
        val name = channelName?.trim().orEmpty()
        return when {
            name.isEmpty() -> "$appLabel 通知"
            name.startsWith(appLabel) -> name
            else -> "$appLabel · $name"
        }
    }
}
