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
    private val descriptor: String,
    private val handlers: Map<Int, (Parcel, Parcel?) -> Boolean>,
    private val label: String,
    private val log: (String) -> Unit = {},
) : Binder() {

    private var forwarded = 0

    override fun getInterfaceDescriptor(): String = descriptor

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        val handler = handlers[code]
        if (handler != null) {
            val ok = runCatching { handler(data, reply) }.getOrElse {
                log("$label code=$code 处理失败 ${it.javaClass.simpleName}: ${it.message}")
                false
            }
            if (ok) return true
        }

        val target = real ?: run {
            log("$label code=$code 无真实 binder 可转发")
            return false
        }
        forwarded++
        return runCatching { target.transact(code, data, reply, flags) }
            .getOrElse {
                log("$label code=$code 转发失败 ${it.javaClass.simpleName}: ${it.message}")
                false
            }
    }

    fun forwardedCount(): Int = forwarded
}
