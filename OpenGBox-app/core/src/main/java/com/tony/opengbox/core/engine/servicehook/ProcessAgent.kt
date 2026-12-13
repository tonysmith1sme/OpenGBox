package com.tony.opengbox.core.engine.servicehook

import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import com.tony.opengbox.core.engine.server.virtualservice.GuestServiceHost
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import com.tony.opengbox.core.engine.server.virtualservice.*
import com.tony.opengbox.core.engine.proxy.*

/**
 * **guest 进程内的代理端**（跑在 `:gN` 里）。
 *
 * 主进程的 [CrossProcessBroker] 通过 `bindService(SlotServiceN)` 拿到这个 Binder，
 * 然后要求它"在本进程里把某个 guest 的 Service 起起来，并把它的 IBinder 回给我"。
 *
 * 之所以可行：`Service` 是容器自己 new 出来的（不走系统组件模型），
 * 而它返回的 IBinder 一旦写进 reply parcel，Binder 驱动就会在对端生成代理 ——
 * 于是调用方拿到的是**指向 `:gN` 的合法跨进程 Binder**。
 */
class ProcessAgent(
    private val guestServices: GuestServiceHost,
    private val log: (String) -> Unit = {},
) : DescriptorBinder(CrossProcProtocol.AGENT_DESCRIPTOR) {

    private val pendingBindings = java.util.concurrent.ConcurrentHashMap.newKeySet<IBinder>()
    private val remoteBindings = java.util.concurrent.ConcurrentHashMap<IBinder, Pair<String, String?>>()

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == CrossProcProtocol.CODE_PING) {
            reply?.writeNoException()
            reply?.writeInt(1)
            return true
        }

        data.enforceInterface(CrossProcProtocol.AGENT_DESCRIPTOR)
        val request = CrossProcProtocol.readRequest(data)
        log("agent(${SlotProcesses.currentProcessName("?")}) code=$code target=${request.targetPackage}/${request.className}")

        val intent = request.intent ?: Intent().apply {
            request.className?.let { setClassName(request.targetPackage, it) }
        }
        if (intent.component == null && request.className != null) {
            intent.setClassName(request.targetPackage, request.className)
        }

        com.tony.opengbox.core.engine.client.GuestAppRuntime.requestedProcessName =
            request.processName

        when (code) {
            CrossProcProtocol.CODE_BIND -> {
                val token = requireNotNull(request.bindingToken) { "Missing binding token" }
                check(pendingBindings.add(token)) { "Binding token already registered" }
                val binder = try {
                    guestServices.bindAndGet(intent, request.callerPackage).also { result ->
                        if (result != null) remoteBindings[token] = request.targetPackage to request.className
                        else pendingBindings.remove(token)
                    }
                } catch (failure: Throwable) {
                    pendingBindings.remove(token)
                    throw failure
                }
                BinderCall.writeBinderResult(reply ?: return true, binder)
                return true
            }

            CrossProcProtocol.CODE_UNBIND -> {
                val token = requireNotNull(request.bindingToken) { "Missing binding token" }
                remoteBindings.remove(token)?.let { (pkg, cls) ->
                    try { guestServices.unbindComponent(pkg, cls) } finally { pendingBindings.remove(token) }
                }
                reply?.writeNoException()
                return true
            }

            CrossProcProtocol.CODE_START -> {
                val ok = guestServices.startAndForget(intent, request.callerPackage)
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
                return true
            }
        }

        log("agent 未知 code=$code")
        reply?.writeNoException()
        reply?.writeInt(0)
        return true
    }

    @Suppress("unused")
    private fun asBinder(): IBinder = this
}
