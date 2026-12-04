package com.tony.opengbox.core.engine.systemservice

/**
 * 每个系统服务的 **transaction code 直方图**（纯逻辑，可单测）。
 *
 * 为什么需要：观察层能告诉我们"`package` 被调了 5 万次"，但**语义化必须落到具体 code 上**
 * （`BinderTap` 的 handler 是按 code 挂的）。没有直方图就只能猜 code，代价是挂错方法、
 * 改坏别的调用。
 *
 * 有了它，R13 的语义化流程变成：
 * ```
 * 观察一轮 → histogram.top("package", 5) → 拿到真实高频 code
 *          → 在反编译的 AIDL 里查到该 code 对应的方法 → 只改那个方法的入参/回包
 * ```
 */
class CodeHistogram {

    data class Entry(val service: String, val code: Int, val count: Int)

    private val data = HashMap<String, HashMap<Int, Int>>()

    @Synchronized
    fun record(service: String, code: Int) {
        val perService = data.getOrPut(service) { HashMap() }
        perService[code] = (perService[code] ?: 0) + 1
    }

    /** 某服务总调用次数。 */
    @Synchronized
    fun total(service: String): Int = data[service]?.values?.sum() ?: 0

    /** 某服务出现过的不同 code 数量。 */
    @Synchronized
    fun codeCount(service: String): Int = data[service]?.size ?: 0

    /** 某服务调用最多的前 N 个 code（降序，同频按 code 升序稳定排序）。 */
    @Synchronized
    fun top(service: String, limit: Int = 5): List<Entry> {
        val codes = data[service] ?: return emptyList()
        return codes
            .map { (code, count) -> Entry(service, code, count) }
            .sortedWith(compareByDescending<Entry> { it.count }.thenBy { it.code })
            .take(limit)
    }

    /** 全部服务的总调用数。 */
    @Synchronized
    fun grandTotal(): Int = data.values.sumOf { it.values.sum() }

    /** 快照（服务 → code → 次数）。 */
    @Synchronized
    fun snapshot(): Map<String, Map<Int, Int>> =
        data.mapValues { (_, codes) -> codes.toMap() }

    @Synchronized
    fun clear() = data.clear()

    /** 一行摘要（日志/设置页）。 */
    fun summary(): String {
        val snap = snapshot()
        if (snap.isEmpty()) return "暂无 transaction 统计"
        return snap.entries.joinToString("；") { (service, codes) ->
            val top = top(service, 3).joinToString(",") { "c${it.code}×${it.count}" }
            "$service: 共${codes.values.sum()}次（$top）"
        }
    }
}
