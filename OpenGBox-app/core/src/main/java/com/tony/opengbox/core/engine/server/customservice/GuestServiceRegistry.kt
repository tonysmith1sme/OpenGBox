package com.tony.opengbox.core.engine.server.customservice

/**
 * guest 自定义服务的登记表（对应 GBox `com.vlite.sdk.server.customservice`，10 个类）。
 *
 * GBox 在这一层登记"由容器自己拉起来的 guest 服务"，用于：
 * - 重复 bind 复用同一实例；
 * - 连接计数归零时销毁；
 * - 跨进程 bind（`servicehook`）时按实例查找。
 *
 * 我们把这份状态从 `GuestServiceHost` 的内部字段抽出来，好处是：
 * 1. 纯逻辑、可单测（不用起 Android）；
 * 2. `server/customservice` 这一层有了真实内容，而不是空包；
 * 3. 将来接 GBox 的 `virtualservice` 分流（Activity/Service/Provider）时，状态可复用。
 */
class GuestServiceRegistry {

    enum class State { CREATED, BOUND, STARTED, STOPPED }

    data class Entry(
        val instanceKey: String,
        val className: String,
        var connections: Int = 0,
        var started: Boolean = false,
        var state: State = State.CREATED,
        /** 是否处于 `startForeground` 状态（通知常驻）。 */
        var foreground: Boolean = false,
    ) {
        val key: String get() = "$instanceKey/$className"
    }

    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized
    fun register(instanceKey: String, className: String): Entry =
        entries.getOrPut("$instanceKey/$className") { Entry(instanceKey, className) }

    @Synchronized
    fun find(instanceKey: String, className: String): Entry? = entries["$instanceKey/$className"]

    /** bind 成功：连接 +1，状态转 BOUND。 */
    @Synchronized
    fun onBind(instanceKey: String, className: String): Entry {
        val entry = register(instanceKey, className)
        entry.connections += 1
        entry.state = State.BOUND
        return entry
    }

    /** start 成功：标记 started（连接归零也要保留实例）。 */
    @Synchronized
    fun onStart(instanceKey: String, className: String): Entry {
        val entry = register(instanceKey, className)
        entry.started = true
        entry.state = State.STARTED
        return entry
    }

    /** Clear start ownership without destroying clients still bound to the service. */
    @Synchronized
    fun onStopStarted(instanceKey: String, className: String): Boolean {
        val entry = find(instanceKey, className) ?: return false
        entry.started = false
        entry.state = if (entry.connections > 0) State.BOUND else State.STOPPED
        return entry.connections == 0
    }

    /** 解绑：连接 -1；返回"是否可以销毁"（无连接且未 start）。 */
    @Synchronized
    fun onUnbind(instanceKey: String, className: String): Boolean {
        val entry = find(instanceKey, className) ?: return false
        entry.connections = (entry.connections - 1).coerceAtLeast(0)
        val canStop = entry.connections == 0 && !entry.started
        entry.state = when {
            entry.connections > 0 -> State.BOUND
            entry.started -> State.STARTED
            else -> State.STOPPED
        }
        return canStop
    }

    /** 前台服务状态变化（`startForeground` / `stopForeground`）。 */
    @Synchronized
    fun onForeground(instanceKey: String, className: String, foreground: Boolean): Entry {
        val entry = register(instanceKey, className)
        entry.foreground = foreground
        return entry
    }

    /** 当前处于前台状态的服务。 */
    @Synchronized
    fun foregroundEntries(): List<Entry> = entries.values.filter { it.foreground }

    /** 停止：从表里移除。 */    @Synchronized
    fun onStop(instanceKey: String, className: String): Boolean =
        entries.remove("$instanceKey/$className") != null

    @Synchronized
    fun all(): List<Entry> = entries.values.toList()

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun forInstance(instanceKey: String): List<Entry> =
        entries.values.filter { it.instanceKey == instanceKey }

    @Synchronized
    fun clear() = entries.clear()
}
