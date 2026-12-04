package com.tony.opengbox.core.runtime.crossproc

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import com.tony.opengbox.core.runtime.SlotProcesses
import java.util.Collections

/**
 * 主进程里的**跨进程 Service 中转站**。
 *
 * 职责：
 * 1. 按目标包名找到它所在的槽位进程；
 * 2. 如果那个进程还没起，就 `bindService(SlotServiceN)` 把它叫起来；
 * 3. 把请求转发给该进程的 [ProcessAgent]，并把拿到的 IBinder 原样回给调用方。
 *
 * 为什么由主进程当中转：guest 进程之间互不认识对方的进程名/代理，而主进程总能通过
 * "绑定自己家的 SlotServiceN"拿到任意 guest 进程的 Agent。
 */
class CrossProcessBroker(
    private val context: Context,
    private val slotOf: (String) -> Int? = { null },
    private val log: (String) -> Unit = {},
) : DescriptorBinder(CrossProcProtocol.BROKER_DESCRIPTOR) {

    private val connector = SelfServiceConnector(context)
    private val agents = Collections.synchronizedMap(HashMap<Int, IBinder>())

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == CrossProcProtocol.CODE_PING) {
            reply?.writeNoException()
            reply?.writeInt(1)
            return true
        }

        data.enforceInterface(CrossProcProtocol.BROKER_DESCRIPTOR)
        val request = CrossProcProtocol.readRequest(data)
        val processIndex = SlotProcesses.indexFor(slotOf(request.targetPackage) ?: 1)
        log("broker code=$code ${request.callerPackage} → ${request.targetPackage} (:g$processIndex)")

        val agent = agentFor(processIndex)
        if (agent == null) {
            log("broker: 无法连接 :g$processIndex")
            when (code) {
                CrossProcProtocol.CODE_BIND -> BinderCall.writeBinderResult(reply ?: return true, null)
                else -> {
                    reply?.writeNoException()
                    reply?.writeInt(0)
                }
            }
            return true
        }

        when (code) {
            CrossProcProtocol.CODE_BIND -> {
                val binder = BinderCall.transactBinder(
                    agent,
                    CrossProcProtocol.AGENT_DESCRIPTOR,
                    CrossProcProtocol.CODE_BIND,
                ) { it.writeString(request.callerPackage); it.writeString(request.targetPackage); it.writeString(request.className); it.writeString(request.intentUri) }
                BinderCall.writeBinderResult(reply ?: return true, binder)
                log("broker: bind 结果 binder=${binder != null}")
                return true
            }

            CrossProcProtocol.CODE_UNBIND -> {
                val ok = BinderCall.transactVoid(
                    agent,
                    CrossProcProtocol.AGENT_DESCRIPTOR,
                    CrossProcProtocol.CODE_UNBIND,
                ) { it.writeString(request.callerPackage); it.writeString(request.targetPackage); it.writeString(request.className); it.writeString(null) }
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
                return true
            }

            CrossProcProtocol.CODE_START -> {
                val ok = BinderCall.transactVoid(
                    agent,
                    CrossProcProtocol.AGENT_DESCRIPTOR,
                    CrossProcProtocol.CODE_START,
                ) { it.writeString(request.callerPackage); it.writeString(request.targetPackage); it.writeString(request.className); it.writeString(request.intentUri) }
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
                return true
            }
        }

        reply?.writeNoException()
        reply?.writeInt(0)
        return true
    }

    /** 拿到某个进程的 Agent（没有就把该进程叫起来）。 */
    private fun agentFor(processIndex: Int): IBinder? {
        agents[processIndex]?.let { if (it.pingBinder()) return it }

        val component = ComponentName(
            context.packageName,
            "com.tony.opengbox.core.runtime.crossproc.SlotService$processIndex",
        )
        val result = connector.bindAndWait(component)
        if (result.binder != null) {
            agents[processIndex] = result.binder!!
            log("broker: 已连接 :g$processIndex（$component）")
        } else {
            log("broker: 连接 :g$processIndex 失败：${result.note}")
        }
        return result.binder
    }
}

/** 主进程里的 Broker Service（无 `android:process`，即主进程）。 */
class ContainerBrokerService : Service() {
    override fun onBind(intent: Intent?): IBinder {
        val ctx = applicationContext
        android.util.Log.i("OpenGBoxTrace", "broker service bound (main process)")
        return CrossProcessBroker(
            context = ctx,
            slotOf = { pkg ->
                runCatching { com.tony.opengbox.core.ContainerEngine.get(ctx).registry.find(pkg)?.slot }.getOrNull()
            },
            log = { android.util.Log.i("OpenGBoxTrace", "broker: $it") },
        )
    }
}
