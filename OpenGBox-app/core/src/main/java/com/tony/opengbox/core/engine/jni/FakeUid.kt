package com.tony.opengbox.core.engine.jni

/**
 * 伪 uid 的推导（纯逻辑，可 JVM 单测）。
 *
 * 为什么需要：容器里所有 guest 都跑在宿主 uid 下。应用只要调一次 `getuid()`
 * 与自己"应该"的 uid 对比，就能判断"这不是独立安装"；多个实例共享同一个 uid
 * 更是明显的多开特征。
 *
 * 取值要求：
 * 1. **稳定** —— 同一个包 + 实例每次启动必须一致，否则应用会认为环境在漂移；
 * 2. **落在真实应用 uid 区间**（Android 从 10000 起），别给出 0/1000 这类系统值；
 * 3. **不等于宿主 uid** —— 否则等于没改。
 */
object FakeUid {

    /** 真实应用 uid 的起点。 */
    const val BASE = 10_000

    /** 每个实例在区间内的间隔，避免同包多实例挨太近。 */
    private const val STRIDE = 50

    /**
     * @param packageName guest 包名
     * @param instanceId 多开实例号（1 = 首个实例）
     * @param hostUid 宿主真实 uid；相同则顺延一位，保证"改了"这件事成立
     */
    fun of(packageName: String, instanceId: Int, hostUid: Int = -1): Int {
        val spread = Math.floorMod(packageName.hashCode(), 40_000)
        val candidate = BASE + spread + instanceId.coerceAtLeast(1) * STRIDE
        return if (candidate == hostUid) candidate + 1 else candidate
    }
}
