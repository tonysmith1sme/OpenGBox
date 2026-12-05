package com.tony.opengbox.core.engine.servicehook

import android.os.Binder
import android.os.IBinder
import android.os.Parcel

/**
 * 通用"系统服务 Binder 转发代理"。
 *
 * 为什么需要它：`ServiceManager.getService(name)` 返回的是 `IBinder`，而客户端会用
 * `IInterface.Stub.asInterface(binder)` 判断走本地还是代理路径。我们不实现整套 AIDL，
 * 只做两件事：
 *
 * 1. **已知 transaction code**：自己回包（例如账号的 `getAccounts*`）；
 * 2. **其它 code**：把**同一个 parcel** 原样转给真实 binder —— 因为接口描述符与参数布局
 *    完全一致，透传是安全的，而且不用逐个实现几百个方法。
 *
 * 因为我们是本地 `Binder`，`queryLocalInterface` 返回 null，客户端一定会走
 * `transact` 路径，也就一定能被这里看到。
 */
class BinderTap(
    private val real: IBinder?,
    private val descriptor: String? = null,
    private val handlers: Map<Int, (Parcel, Parcel?) -> Boolean> = emptyMap(),
    private val label: String,
    /** 每个 transaction 的观察回调（只计数/记录，不改包）。 */
    private val observer: ((Int) -> Unit)? = null,
    /**
     * "按内容识别"的兜底处理器（在 [handlers] 未命中之后、转发之前调用）。
     *
     * 用途：Android 14+ 把 `TRANSACTION_*` 常量内联了，未知 code 拿不到方法名；
     * 但有些调用（例如创建通知渠道）**parcel 里有可识别的对象**，
     * 可以按内容认出来，返回 true 表示已处理、不再转发。
     */
    private val sniffer: ((Int, Parcel, Parcel?) -> Boolean)? = null,
    private val log: (String) -> Unit = {},
) : Binder() {

    private var forwarded = 0

    /** 没有显式描述符时，直接透传真实 binder 的描述符（避免客户端校验失败）。 */
    override fun getInterfaceDescriptor(): String? = descriptor ?: real?.interfaceDescriptor

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        runCatching { observer?.invoke(code) }
        val handler = handlers[code]
        if (handler != null) {
            val ok = runCatching { handler(data, reply) }.getOrElse {
                log("$label code=$code 处理失败 ${it.javaClass.simpleName}: ${it.message}")
                false
            }
            if (ok) return true
        }

        val snifferHandler = sniffer
        if (snifferHandler != null) {
            val ok = runCatching { snifferHandler(code, data, reply) }.getOrElse {
                log("$label code=$code 识别失败 ${it.javaClass.simpleName}: ${it.message}")
                false
            }
            if (ok) return true
        }

        val target = real ?: run {
            log("$label code=$code 无真实 binder 可转发")
            return false
        }
        // 上面的处理可能读过 parcel，转发前必须回到起点，否则目标端读到的参数是错位的
        runCatching { data.setDataPosition(0) }
        forwarded++
        return runCatching { target.transact(code, data, reply, flags) }
            .getOrElse {
                log("$label code=$code 转发失败 ${it.javaClass.simpleName}: ${it.message}")
                false
            }
    }

    fun forwardedCount(): Int = forwarded
}
