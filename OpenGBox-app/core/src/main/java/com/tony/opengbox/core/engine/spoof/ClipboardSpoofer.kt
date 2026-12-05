package com.tony.opengbox.core.engine.spoof

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import java.io.File

/**
 * 容器内的 **剪贴板隔离（跨进程版）**。
 *
 * 默认行为下 guest 读写的就是宿主的系统剪贴板：容器里复制的密码，切到宿主其它应用
 * 直接能粘贴；宿主之前复制的内容也会被容器读到。
 *
 * 做法：把 `clipboard` 服务的 binder 换成 [ServiceBinderSpoofer] 的代理，
 * 读/写/清空全部落到容器自己的剪贴板存储（[ContainerClipboardStore]，文件后备、
 * **所有槽位进程共享**）：
 * ```
 * setPrimaryClip(ClipData)     → 落到容器剪贴板（不写宿主）
 * getPrimaryClip(...)          → 返回容器剪贴板（可能是别的容器应用写的）
 * hasPrimaryClip / getPrimaryClipDescription → 反映容器剪贴板状态
 * clearPrimaryClip             → 清空容器剪贴板
 * ```
 *
 * 为什么不是进程内存：容器里每个应用跑在独立 `:gN`，"A 复制 → B 粘贴"必须能成立；
 * 真机剪贴板本来就是全设备共享的。
 *
 * **只装在跑 guest 的进程里**（`SpoofRuntime.installGuestServices`）：
 * 宿主主进程必须保留真实剪贴板，否则应用自己的「复制」按钮就废了。
 */
class ClipboardSpoofer(
    private val context: Context,
    private val config: () -> SpoofConfig,
    private val log: (String) -> Unit,
) {

    private val store = ContainerClipboardStore(
        dir = File(context.filesDir, "clipboard"),
        log = log,
    )

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    private var writes = 0
    private var reads = 0

    fun status(): String = when {
        installed -> "剪贴板隔离：已接管（写入 $writes 次 / 读取 $reads 次，${store.describe()}）"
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

    /** 诊断：容器剪贴板当前状态（跨进程共享）。 */
    fun containerState(): String = store.describe()

    /** 诊断：当前容器剪贴板里的文本（供自检判断"是不是别的应用写的"）。 */
    fun peekText(): String? = runCatching {
        store.latest()?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
    }.getOrNull()

    private fun fabricate(
        method: String,
        args: Array<Any?>?,
        returnType: Class<*>?,
        forward: () -> Any?,
    ): ServiceBinderSpoofer.Fabricated? = when {
        // 写：只落容器剪贴板，不转发（转发就把内容写进宿主剪贴板了）
        method == "setPrimaryClip" || method == "setPrimaryClipAsPackage" -> {
            val data = args?.filterIsInstance<ClipData>()?.firstOrNull()
            store.publish(data, data?.description?.label?.toString())
            writes++
            if (writes <= 5 || writes % 20 == 0) {
                log("剪贴板：容器内写入 ${data?.itemCount ?: 0} 项（跨进程共享，不写宿主）")
            }
            ServiceBinderSpoofer.fabricated(null)
        }

        // 清空：只清容器剪贴板
        method == "clearPrimaryClip" -> {
            store.clear()
            ServiceBinderSpoofer.fabricated(null)
        }

        // 读：返回容器剪贴板（可能是别的容器应用写进去的）
        method == "getPrimaryClip" -> {
            reads++
            ServiceBinderSpoofer.fabricated(store.latest())
        }

        method == "hasPrimaryClip" || method == "hasClipboardText" ->
            ServiceBinderSpoofer.fabricated(store.latest() != null)

        method == "getPrimaryClipDescription" ->
            ServiceBinderSpoofer.fabricated(store.latest()?.description as? ClipDescription)

        else -> null
    }
}
