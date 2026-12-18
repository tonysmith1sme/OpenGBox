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

    fun assignExclusive(instanceKey: String): Int? {
        byInstance[instanceKey]?.let { return it.takeIf { isExclusive(instanceKey) } }
        val free = (1..count).firstOrNull { it !in byInstance.values } ?: return null
        byInstance[instanceKey] = free
        return free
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

/** SharedPreferences caches a separate snapshot in each process. Guard the
 * entire read/modify/write with a stable lock file and publish atomically. */
class ProcessSlotStore(context: Context) {
    private val app = context.applicationContext ?: context
    private val root = app.noBackupFilesDir
    private val file = java.io.File(root, "opengbox-process-slots")
    private val atomic = android.util.AtomicFile(file)
    private val lock = java.io.File(root, "opengbox-process-slots.lock")

    data class Assignment(val index: Int, val exclusive: Boolean)

    fun assign(instanceKey: String, hint: Int? = null): Assignment = transaction { table ->
        require(instanceKey.isNotEmpty() && instanceKey.none { it == '\n' || it == '\r' || it == '=' })
        val (index, exclusive) = table.assign(instanceKey, hint)
        Assignment(index, exclusive)
    }

    fun assignExclusive(instanceKey: String): Int? = transaction { table ->
        require(instanceKey.isNotEmpty() && instanceKey.none { it == '\n' || it == '\r' || it == '=' })
        table.assignExclusive(instanceKey)
    }

    fun release(instanceKey: String) = transaction { it.release(instanceKey) }

    fun indexOf(instanceKey: String): Int? = transaction { it.indexOf(instanceKey) }

    fun snapshot(): Map<String, Int> = transaction { it.snapshot() }

    private fun <T> transaction(block: (ProcessSlotTable) -> T): T = synchronized(monitor) {
        java.io.RandomAccessFile(lock, "rw").use { handle ->
            handle.channel.lock().use {
                val migrate = !file.exists() && !java.io.File(root, file.name + ".bak").exists()
                val raw = if (migrate) {
                    app.getSharedPreferences("opengbox_process_slots", Context.MODE_PRIVATE)
                        .getString("entries", "").orEmpty()
                } else atomic.openRead().bufferedReader().use { it.readText() }
                val before = linkedMapOf<String, Int>()
                raw.lineSequence().filter { it.isNotBlank() }.forEach { line ->
                    val key = line.substringBefore('=')
                    val index = line.substringAfter('=', "").toIntOrNull()
                    check(key.isNotEmpty() && index != null && index in 1..SlotProcesses.COUNT && key !in before) {
                        "Invalid process slot mapping"
                    }
                    before[key] = index
                }
                val table = ProcessSlotTable().apply { restore(before) }
                val result = block(table)
                val after = table.snapshot()
                if (migrate || before != after) {
                    val output = atomic.startWrite()
                    try {
                        output.write(after.entries.joinToString("\n") { "${it.key}=${it.value}" }.toByteArray())
                        atomic.finishWrite(output)
                    } catch (failure: Throwable) {
                        atomic.failWrite(output)
                        throw failure
                    }
                }
                result
            }
        }
    }

    private companion object { val monitor = Any() }
}
