package com.tony.opengbox.core.engine.event

/**
 * 引擎事件总线（对应 GBox 的 `com.vlite.sdk.event`，5 个类）。
 *
 * 用途：组件桩（`engine/proxy/StubComponents`）被系统创建、Service 被绑定、
 * Provider 被初始化这些"发生了什么事"要能被引擎各处订阅 —— 而不是让桩直接调用
 * 某个具体实现（否则又变成紧耦合）。
 *
 * 设计取舍：同步分发 + 监听器异常隔离（一个监听器抛异常不影响其它监听器）。
 * 引擎事件量级很小（启动/绑定/初始化），不需要异步队列。
 */
sealed interface EngineEvent {
    val name: String

    data class StubActivityCreated(val stubClass: String, val handled: Boolean) : EngineEvent {
        override val name: String get() = "stub.activity.created"
    }

    data class StubServiceBound(val stubClass: String, val hasBinder: Boolean) : EngineEvent {
        override val name: String get() = "stub.service.bound"
    }

    data class StubProviderCreated(val stubClass: String, val ok: Boolean) : EngineEvent {
        override val name: String get() = "stub.provider.created"
    }

    data class GuestLaunched(val packageName: String, val processName: String, val pid: Int) : EngineEvent {
        override val name: String get() = "guest.launched"
    }

    data class GuestCrashed(val packageName: String, val reason: String) : EngineEvent {
        override val name: String get() = "guest.crashed"
    }
}

object EngineEventBus {

    fun interface Listener {
        fun onEvent(event: EngineEvent)
    }

    private val all = ArrayList<Listener>()

    @Synchronized
    fun subscribe(eventName: String?, listener: Listener) {
        if (eventName == null) all += listener else register(eventName, listener)
    }

    private val byName = HashMap<String, MutableList<Listener>>()

    private fun register(name: String, listener: Listener) {
        byName.getOrPut(name) { ArrayList() } += listener
    }

    @Synchronized
    fun unsubscribe(listener: Listener) {
        all.remove(listener)
        byName.values.forEach { it.remove(listener) }
    }

    @Synchronized
    fun clear() {
        all.clear()
        byName.clear()
    }

    /**
     * 同步分发；每个监听器单独 try/catch，互不影响。
     * @return 实际收到事件的监听器数量
     */
    @Synchronized
    fun publish(event: EngineEvent): List<Throwable> {
        val errors = ArrayList<Throwable>(0)
        val targets = ArrayList<Listener>(all.size + 4)
        targets += all
        byName[event.name]?.let { targets += it }
        targets.forEach { listener ->
            runCatching { listener.onEvent(event) }.onFailure { errors += it }
        }
        return errors
    }

    @Synchronized
    fun listenerCount(eventName: String? = null): Int =
        if (eventName == null) all.size else (byName[eventName]?.size ?: 0)
}
