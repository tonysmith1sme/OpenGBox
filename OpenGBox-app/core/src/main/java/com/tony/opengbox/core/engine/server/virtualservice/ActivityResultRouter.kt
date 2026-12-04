package com.tony.opengbox.core.engine.server.virtualservice

/**
 * Activity 结果回传路由（对应 GBox `server/virtualservice` 里独立的 Result 回传类）。
 *
 * 背景：guest 的 `startActivityForResult` 在容器里要绕一圈 ——
 * guest Activity → 宿主真实页面（桩/ProxyActivity）→ 系统 → 回来 →
 * 再交还给**发起它的那个 guest 实例**。GBox 把这段拆成独立类，
 * 我们之前挤在 `GuestActivityHost` 里，这里抽出来（纯逻辑、可单测）。
 *
 * 关键约束：
 * 1. `requestCode` 是**容器内局部编号**，不能直接给系统用（不同实例会撞号）；
 *    真实下发时用 {@link encode} 编成全局唯一号，回来再 {@link decode}。
 * 2. 结果只能交给发起者；发起者已销毁则丢弃（不能投给新页面，否则串数据）。
 */
class ActivityResultRouter {

    data class Pending(
        val globalCode: Int,
        val instanceKey: String,
        val guestRequestCode: Int,
    )

    /** globalCode → 发起信息。 */
    private val pending = LinkedHashMap<Int, Pending>()
    private var nextGlobal = BASE

    /**
     * 登记一次 forResult 请求。
     *
     * @return 应该下发给宿主的全局 requestCode
     */
    @Synchronized
    fun register(instanceKey: String, guestRequestCode: Int): Int {
        val global = nextGlobal++
        pending[global] = Pending(global, instanceKey, guestRequestCode)
        return global
    }

    /** 回传时解码：拿到发起实例与 guest 的原始 requestCode。 */
    @Synchronized
    fun resolve(globalCode: Int): Pending? = pending[globalCode]

    /** 消费（交付后移除，避免重复投递）。 */
    @Synchronized
    fun consume(globalCode: Int): Pending? = pending.remove(globalCode)

    /** 发起页面被销毁：丢弃它所有待回传结果。 */
    @Synchronized
    fun dropInstance(instanceKey: String): Int {
        val victims = pending.values.filter { it.instanceKey == instanceKey }.map { it.globalCode }
        victims.forEach { pending.remove(it) }
        return victims.size
    }

    @Synchronized
    fun size(): Int = pending.size

    @Synchronized
    fun clear() {
        pending.clear()
        nextGlobal = BASE
    }

    companion object {
        /** 全局编号起点：避开系统常用的小数值（0/1/2 等被框架占用）。 */
        const val BASE = 0x1000

        /** 解析结果码：宿主可能返回 RESULT_OK(-1) / RESULT_CANCELED(0) / 自定义。 */
        fun normalizeResultCode(code: Int): Int = code

        /** 只有 RESULT_OK 才携带 data 值得转发（其它情况 data 通常为 null）。 */
        fun shouldForwardData(resultCode: Int): Boolean = resultCode == -1
    }
}
