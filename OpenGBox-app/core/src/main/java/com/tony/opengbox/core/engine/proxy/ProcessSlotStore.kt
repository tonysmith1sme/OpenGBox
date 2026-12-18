package com.tony.opengbox.core.engine.proxy

import android.content.Context

/** Existing destinations are stable. A free index must also have no live Android process. */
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

    fun assignExclusive(
        instanceKey: String,
        hint: Int? = null,
        available: (Int) -> Boolean = { true },
    ): Int? {
        byInstance[instanceKey]?.let { return it.takeIf { isExclusive(instanceKey) } }
        val used = byInstance.values.toSet()
        val free = hint?.takeIf { it in 1..count && it !in used && available(it) }
            ?: (1..count).firstOrNull { it !in used && it != hint && available(it) }
            ?: return null
        byInstance[instanceKey] = free
        return free
    }

    fun assign(instanceKey: String, hint: Int? = null): Pair<Int, Boolean> =
        checkNotNull(assignExclusive(instanceKey, hint)) { "没有空闲的独立进程槽位" } to true

    fun releaseInstance(key: String) {
        byInstance.keys.removeAll { it == key || it.startsWith("$key@process:") }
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

    data class Assignment(val index: Int)

    fun assign(instanceKey: String, hint: Int? = null): Assignment =
        Assignment(checkNotNull(assignExclusive(instanceKey, hint)) { "没有空闲的独立进程槽位" })

    fun assignExclusive(instanceKey: String, hint: Int? = null): Int? = transaction { table ->
        require(instanceKey.isNotEmpty() && instanceKey.none { it == '\n' || it == '\r' || it == '=' })
        table.assignExclusive(instanceKey, hint) { LiveProcessSlot.available(root, it) }
    }

    /** Called with the install lock held, after the atomic registry removal.
     * Keep the mapping until delayed writers have stopped. Never erase live data. */
    internal fun retireInstance(key: String): Boolean {
        val owned = snapshot().filterKeys { it == key || it.startsWith("$key@process:") }
        val started = android.os.SystemClock.elapsedRealtime()
        var notified = false
        while (owned.values.any { !LiveProcessSlot.available(root, it) }) {
            val waited = android.os.SystemClock.elapsedRealtime() - started
            if (waited >= 2_000L) return false
            if (waited >= 120L && !notified) {
                notified = true
                // A cached process can be frozen, including its FileObserver.
                // Only wake our own still-locked manifest receivers. The
                // observer checks the registry and the lock remains decisive.
                for (index in owned.values.distinct()) {
                    if (LiveProcessSlot.available(root, index)) continue
                    val signal = android.content.Intent(LiveProcessSlot.WAKE_FOR_RETIREMENT)
                        .setClassName(app.packageName, SlotProcesses.receiverClassName(index))
                        .addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND)
                    runCatching { app.sendBroadcast(signal) }
                }
            }
            android.os.SystemClock.sleep(10)
        }
        return transaction { table ->
            if (owned.any { (name, index) -> table.indexOf(name) != index }) return@transaction false
            table.releaseInstance(key)
            true
        }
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
