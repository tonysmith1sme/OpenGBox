package com.tony.opengbox.core.engine.proxy

import android.content.Context

/**
 * 进程独占分配表（纯逻辑部分，可 JVM 单测）。
 *
 * 目标：**尽量让每个 guest 实例独占一个 `:gN`**。
 * 独占之后 native hook（IO/属性）集合只属于该应用，等价于 GBox 的"一 App 一进程"。
 *
 * 分配规则：
 * 1. 已分配过的实例号直接复用（重启进程后仍指向同一进程）；
 * 2. 优先用调用方给的 hint（通常是实例号），空着就给；
 * 3. 否则取编号最小的空闲进程；
 * 4. 全占满时退化为"占用最少的进程"（共享），并把这情况暴露给调用方记日志。
 *
 * 同包名不同实例：hint 阶段就已经不同（实例号不同），全满退化的极端情况才会撞车，
 * 由调用方（[ProcessSlotStore.assign] 的调用点）检测并告警。
 */
class ProcessSlotTable(private val count: Int = SlotProcesses.COUNT) {

    private val byInstance = LinkedHashMap<String, Int>()

    fun snapshot(): Map<String, Int> = LinkedHashMap(byInstance)

    fun restore(entries: Map<String, Int>) {
        byInstance.clear()
        entries.forEach { (key, index) ->
            if (index in 1..count) byInstance[key] = index
        }
    }

    fun indexOf(instanceKey: String): Int? = byInstance[instanceKey]

    fun ownersOf(index: Int): List<String> = byInstance.filterValues { it == index }.keys.toList()

    fun isExclusive(instanceKey: String): Boolean {
        val index = byInstance[instanceKey] ?: return false
        return ownersOf(index).size <= 1
    }

    /**
     * @return (进程下标, 是否独占)
     */
    fun assign(instanceKey: String, hint: Int? = null): Pair<Int, Boolean> {
        byInstance[instanceKey]?.let { return it to (ownersOf(it).size <= 1) }

        val used = byInstance.values.toSet()
        val preferred = hint?.takeIf { it in 1..count && it !in used }
        val chosen = preferred
            ?: (1..count).firstOrNull { it !in used }
            ?: (1..count).minByOrNull { index -> ownersOf(index).size }
            ?: 1

        byInstance[instanceKey] = chosen
        return chosen to (ownersOf(chosen).size <= 1)
    }

    fun release(instanceKey: String) {
        byInstance.remove(instanceKey)
    }

    fun releaseAll() = byInstance.clear()

    fun size(): Int = byInstance.size
}

/** 把 [ProcessSlotTable] 落到 SharedPreferences（跨进程重启后仍有效）。 */
class ProcessSlotStore(context: Context) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("opengbox_process_slots", Context.MODE_PRIVATE)

    data class Assignment(val index: Int, val exclusive: Boolean)

    @Synchronized
    fun assign(instanceKey: String, hint: Int? = null): Assignment {
        val table = load()
        val (index, exclusive) = table.assign(instanceKey, hint)
        save(table)
        return Assignment(index, exclusive)
    }

    @Synchronized
    fun release(instanceKey: String) {
        val table = load()
        table.release(instanceKey)
        save(table)
    }

    @Synchronized
    fun indexOf(instanceKey: String): Int? = load().indexOf(instanceKey)

    @Synchronized
    fun snapshot(): Map<String, Int> = load().snapshot()

    private fun load(): ProcessSlotTable {
        val table = ProcessSlotTable()
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return table
        val entries = HashMap<String, Int>()
        raw.split('\n').forEach { line ->
            val parts = line.split('=')
            if (parts.size == 2) {
                parts[1].toIntOrNull()?.let { entries[parts[0]] = it }
            }
        }
        table.restore(entries)
        return table
    }

    private fun save(table: ProcessSlotTable) {
        val text = table.snapshot().entries.joinToString("\n") { "${it.key}=${it.value}" }
        prefs.edit().putString(KEY_ENTRIES, text).apply()
    }

    private companion object {
        const val KEY_ENTRIES = "entries"
    }
}
