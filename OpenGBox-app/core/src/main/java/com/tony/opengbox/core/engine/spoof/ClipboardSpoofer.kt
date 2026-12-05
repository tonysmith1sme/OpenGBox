package com.tony.opengbox.core.engine.spoof

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import java.io.File

/**
 * 容器内的 **剪贴板隔离（跨进程 + 按实例分组）**。
 *
 * 默认行为下 guest 读写的就是宿主系统剪贴板：容器里复制的密码，切到宿主其它应用
 * 直接能粘贴；宿主之前复制的内容也会被容器读到。
 *
 * 做法：把 `clipboard` 服务的 binder 换成 [ServiceBinderSpoofer] 的代理，
 * 读/写/清空全部落到容器自己的剪贴板存储（[ContainerClipboardStore]，文件后备）：
 * ```
 * setPrimaryClip(ClipData)     → 落到容器剪贴板（不写宿主）
 * getPrimaryClip(...)          → 返回容器剪贴板（可能是同一实例里的另一个应用写的）
 * hasPrimaryClip / getPrimaryClipDescription → 反映容器剪贴板状态
 * clearPrimaryClip             → 清空容器剪贴板
 * ```
 *
 * 两件事和"纯内存版"不同：
 * 1. **跨进程**：容器里每个应用跑在独立 `:gN`，所以存储必须落盘（真机剪贴板也是全设备共享）；
 * 2. **按实例分组**（`dirProvider`）：多开的两个实例各有自己的剪贴板，互不可见。
 *
 * `content://` Uri 在发布时会被 [ClipboardUriRewriter] 转存成容器内可读的 Uri，
 * 否则目标应用拿不到读权限（容器应用没有真实包名）。
 *
 * **只装在跑 guest 的进程里**（`SpoofRuntime.installGuestServices`）：
 * 宿主主进程必须保留真实剪贴板，否则应用自己的「复制」按钮就废了。
 */
class ClipboardSpoofer(
    private val context: Context,
    private val config: () -> SpoofConfig,
    /** 剪贴板目录（按实例分组；见 SpoofRuntime.installGuestServices）。 */
    private val dirProvider: () -> File,
    private val log: (String) -> Unit,
) {

    private val store by lazy {
        ContainerClipboardStore(dir = dirProvider(), log = log)
    }

    private val uriRewriter by lazy { ClipboardUriRewriter(context, log) }

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    private var writes = 0
    private var reads = 0
    private var rewritten = 0

    fun status(): String = when {
        installed -> "剪贴板隔离：已接管（写入 $writes 次 / 读取 $reads 次，Uri 转存 $rewritten 次，" +
            "${store.describe()}）"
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

    /** 诊断：容器剪贴板当前状态。 */
    fun containerState(): String = store.describe()

    /** 诊断：当前容器剪贴板里的文本。 */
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
            val label = data?.description?.label?.toString()
            val prepared = data?.let {
                val hasUri = (0 until it.itemCount).any { i -> it.getItemAt(i).uri != null }
                if (hasUri) {
                    val out = uriRewriter.rewrite(it, label)
                    if (out !== it) rewritten++
                    out
                } else {
                    it
                }
            }
            store.publish(prepared, label)
            writes++
            if (writes <= 5 || writes % 20 == 0) {
                log("剪贴板：容器内写入 ${prepared?.itemCount ?: 0} 项（跨进程共享、按实例分组，不写宿主）")
            }
            ServiceBinderSpoofer.fabricated(null)
        }

        // 清空：只清容器剪贴板
        method == "clearPrimaryClip" -> {
            store.clear()
            ServiceBinderSpoofer.fabricated(null)
        }

        // 读：返回容器剪贴板（可能是同一实例里另一个应用写进去的）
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
