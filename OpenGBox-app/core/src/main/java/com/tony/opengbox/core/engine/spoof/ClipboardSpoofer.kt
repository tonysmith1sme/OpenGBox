package com.tony.opengbox.core.engine.spoof

import android.content.ClipData
import android.content.ClipDescription

/**
 * 容器内的 **剪贴板隔离**。
 *
 * 默认行为下 guest 读写的就是宿主的系统剪贴板：容器里复制的密码，切到宿主其它应用
 * 直接能粘贴；宿主之前复制的内容也会被容器读到。既不隐私，也会让容器内外互相污染。
 *
 * 做法：把 `clipboard` 服务的 binder 换成 [ServiceBinderSpoofer] 的代理，
 * 读/写/清空全部落到容器自己的 [ContainerClipboard]（内存对象）：
 * ```
 * setPrimaryClip(ClipData)     → 只存容器内（不写宿主）
 * getPrimaryClip(...)          → 返回容器内那份（可为 null）
 * hasPrimaryClip / getPrimaryClipDescription → 反映容器内状态
 * clearPrimaryClip             → 清空容器内
 * ```
 *
 * **只装在跑 guest 的进程里**（见 `SpoofRuntime.installGuestServices`）：
 * 宿主主进程必须保留真实剪贴板，否则应用自己的「复制」按钮就废了。
 */
class ClipboardSpoofer(
    private val config: () -> SpoofConfig,
    private val log: (String) -> Unit,
) {

    private val clipboard = ContainerClipboard()

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    private var writes = 0
    private var reads = 0

    fun status(): String = when {
        installed -> "剪贴板隔离：已接管（写入 $writes 次 / 读取 $reads 次，${clipboard.describe()}）"
        failure != null -> "剪贴板隔离：不可用（$failure）"
        else -> "剪贴板隔离：未初始化"
    }

    @Synchronized
    fun install(): Boolean {
        if (installed) return true
        if (failure != null) return false
        val result = ServiceBinderSpoofer.install(
            serviceName = "clipboard",
            interfaceName = "android.content.IClipboard",
            label = "clipboard",
            log = log,
            fabricate = ::fabricate,
        )
        installed = result.installed
        if (!result.installed) failure = result.note
        log(status())
        return installed
    }

    /** 诊断：容器剪贴板当前承载的内容类型（不含正文）。 */
    fun containerState(): String = clipboard.describe()

    private fun fabricate(
        method: String,
        args: Array<Any?>?,
        returnType: Class<*>?,
        forward: () -> Any?,
    ): ServiceBinderSpoofer.Fabricated? = when {
        // 写：只落容器内，不转发（转发就把内容写进宿主剪贴板了）
        method == "setPrimaryClip" || method == "setPrimaryClipAsPackage" -> {
            val data = args?.filterIsInstance<ClipData>()?.firstOrNull()
            clipboard.set(data, data?.description?.label?.toString())
            writes++
            if (writes <= 5 || writes % 20 == 0) log("剪贴板：容器内写入 ${data?.itemCount ?: 0} 项（不写宿主）")
            ServiceBinderSpoofer.fabricated(null)
        }

        // 清空：只清容器内
        method == "clearPrimaryClip" -> {
            clipboard.clear()
            ServiceBinderSpoofer.fabricated(null)
        }

        // 读：返回容器内那份；没有就是 null（读不到宿主之前复制的东西）
        method == "getPrimaryClip" -> {
            reads++
            ServiceBinderSpoofer.fabricated(clipboard.get() as? ClipData)
        }

        method == "hasPrimaryClip" || method == "hasClipboardText" ->
            ServiceBinderSpoofer.fabricated(clipboard.has())

        method == "getPrimaryClipDescription" ->
            ServiceBinderSpoofer.fabricated(
                (clipboard.get() as? ClipData)?.description as? ClipDescription,
            )

        else -> null
    }
}
