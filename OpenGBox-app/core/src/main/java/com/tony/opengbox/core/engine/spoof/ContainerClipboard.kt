package com.tony.opengbox.core.engine.spoof

/**
 * 容器**自己的**剪贴板（纯逻辑，可 JVM 单测）。
 *
 * 为什么需要：默认情况下 guest 读写的就是宿主的系统剪贴板 ——
 * 容器里复制一段密码，退出来在宿主别的应用里能直接粘贴；反过来也一样。
 * 这既是隐私问题，也让"容器内复制/粘贴"和宿主互相污染。
 *
 * 做法：拦 `IClipboard` 服务，把 guest 的读写都落到这个内存对象上：
 * - 容器内复制 → 只存这里，**不写宿主剪贴板**；
 * - 容器内粘贴 → 读这里；容器刚启动时是空的（不会读到宿主之前复制的内容）；
 * - 同一个进程里的多个页面/服务共享同一份（与真实设备的"系统剪贴板"语义一致）。
 *
 * 用 `Any?` 承载载荷而不是 `ClipData`：这一层不需要认识 Android 类型，
 * 也就能在 JVM 上直接单测（真实调用方传的就是 `ClipData`，同进程直接传引用，不需序列化）。
 */
class ContainerClipboard {

    private var payload: Any? = null
    private var label: String? = null
    private var updatedAt: Long = 0L

    /** guest 写入（覆盖）。返回是否发生了变化。 */
    @Synchronized
    fun set(value: Any?, valueLabel: String? = null): Boolean {
        val changed = payload !== value || label != valueLabel
        payload = value
        label = valueLabel
        updatedAt = System.currentTimeMillis()
        return changed
    }

    /** guest 读取（容器内最近一次复制的内容）。 */
    @Synchronized
    fun get(): Any? = payload

    @Synchronized
    fun has(): Boolean = payload != null

    @Synchronized
    fun clear() {
        payload = null
        label = null
        updatedAt = System.currentTimeMillis()
    }

    /** 诊断用：容器剪贴板里是什么类型的载荷 + 多长（不打印内容本身）。 */
    @Synchronized
    fun describe(): String = when {
        payload == null -> "容器剪贴板：空"
        else -> "容器剪贴板：${payload!!.javaClass.simpleName}" +
            (label?.let { "（$it）" } ?: "") +
            "，更新于 $updatedAt（不写宿主剪贴板）"
    }
}
