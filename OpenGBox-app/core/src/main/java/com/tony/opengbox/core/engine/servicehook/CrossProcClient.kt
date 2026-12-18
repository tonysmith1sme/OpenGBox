package com.tony.opengbox.core.engine.servicehook

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * **调用方一侧**的跨进程客户端（跑在 guest 进程 `:gN` 里）。
 *
 * 流程（异步，符合 `bindService` 的语义）：
 * ```
 * bindService(intent) → 立即返回 true
 *   后台线程：绑定主进程的 ContainerBrokerService → 拿到 IBroker 代理
 *           → transact(BIND, caller, target, class, intentUri)  → 目标进程的 IBinder
 *           → transact(WATCH, …, notifier)   ← 把本进程的回调 binder 交给中转站保存
 *   回主线程：conn.onServiceConnected(component, binder)
 * ```
 *
 * 死亡处理（两条路同时上）：
 * 1. **本地**：对拿到的 binder `linkToDeath`（内核级，最快）；
 * 2. **远端**：中转站观察到目标进程死亡后，transact 我们传过去的 notifier（跨进程回调）。
 * 任一先到都会回调 `onServiceDisconnected`，重复通知由 [Binding] 里的标记去重。
 */
class CrossProcClient(
    private val context: Context,
    private val log: (String) -> Unit = {},
) {

    private val main = Handler(Looper.getMainLooper())
    private val io = ServiceDispatchQueue()
    private val connector = SelfServiceConnector(context)

    @Volatile
    private var brokerConnection: SelfServiceConnector.Result? = null

    private fun CrossProcProtocol.Request.destination() =
        ServiceDispatchQueue.Target(targetUserId, targetPackage, targetInstanceId, processName)

    private data class Binding(
        val request: CrossProcProtocol.Request,
        val component: ComponentName,
        val notifier: IBinder,
        var recipient: IBinder.DeathRecipient? = null,
        var binder: IBinder? = null,
        val notified: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(),
    )

    private val bindings = Collections.synchronizedMap(HashMap<ServiceConnection, Binding>())

    private val currentUser get() = com.tony.opengbox.core.ContainerEngine.get(context).settings.currentUserId

    fun bind(
        intent: Intent, conn: ServiceConnection?, callerPackage: String, targetPackage: String,
        targetInstanceId: Int = 1, targetUserId: Int = currentUser, processName: String? = null,
        callerInstanceId: Int = if (callerPackage == targetPackage) targetInstanceId else 1,
        installationId: String? = null,
    ): Boolean {
        lateinit var binding: Binding
        val notifier = DeathNotifierBinder { _, _ -> notifyDisconnectedOf(binding) }
        val request = CrossProcProtocol.Request(
            callerPackage = callerPackage,
            targetPackage = targetPackage,
            className = intent.component?.className,
            intentUri = null,
            intent = Intent(intent),
            bindingToken = notifier,
            targetUserId = targetUserId,
            targetInstanceId = targetInstanceId,
            processName = processName,
            callerInstanceId = callerInstanceId,
            installationId = installationId,
        )
        val component = ComponentName(targetPackage, intent.component?.className ?: "")
        binding = Binding(request, component, notifier)
        conn?.let { bindings[it] = binding }

        io.execute(request.destination()) {
            val b = connectBroker()
            if (b == null) {
                log("crossproc: Broker 不可用（target=$targetPackage）")
                fail(conn, binding)
                return@execute
            }
            val binder = BinderCall.transactBinder(
                b,
                CrossProcProtocol.BROKER_DESCRIPTOR,
                CrossProcProtocol.CODE_BIND,
            ) { data ->
                CrossProcProtocol.writePayload(data, request)
            }

            if (binder != null) {
                watchLocally(binding, binder)
                registerDeathWatch(b, binding)
            }

            log("crossproc: bind ${request.targetPackage}/${request.className} binder=${binder != null}")
            main.post {
                if (conn != null && bindings[conn] !== binding) return@post
                if (binder == null) {
                    fail(conn, binding)
                } else {
                    runCatching { conn?.onServiceConnected(component, binder) }
                        .onFailure { log("crossproc: connection callback failed ${it.javaClass.simpleName}") }
                }
            }
        }
        return true
    }

    fun unbind(conn: ServiceConnection?): Boolean {
        val binding = conn?.let { bindings.remove(it) } ?: return false
        // This runs after the bind transaction, including when unbind races it.
        io.execute(binding.request.destination()) {
            binding.binder?.let { binder ->
                binding.recipient?.let { recipient -> runCatching { binder.unlinkToDeath(recipient, 0) } }
            }
            val b = brokerConnection?.binder ?: return@execute
            if (binding.binder == null) return@execute
            BinderCall.transactVoid(
                b,
                CrossProcProtocol.BROKER_DESCRIPTOR,
                CrossProcProtocol.CODE_UNWATCH,
            ) { data ->
                CrossProcProtocol.writePayload(data, binding.request.copy(intent = null))
                data.writeStrongBinder(binding.notifier)
            }
            BinderCall.transactVoid(
                b,
                CrossProcProtocol.BROKER_DESCRIPTOR,
                CrossProcProtocol.CODE_UNBIND,
            ) { data ->
                CrossProcProtocol.writePayload(data, binding.request.copy(intent = null))
            }
        }
        return true
    }

    /** Ordering is shared with bind and unbind. The return value indicates
     * acceptance by this process. Do not block its UI waiting on another app. */
    internal fun changeStartedState(
        intent: Intent, callerPackage: String, callerInstanceId: Int,
        route: com.tony.opengbox.core.engine.server.virtualservice.GuestServiceHost.Destination,
        start: Boolean, foreground: Boolean = false,
    ): Boolean {
        val app = route.app
        val request = CrossProcProtocol.Request(
            callerPackage, app.packageName, route.component.className, null,
            Intent(intent).setComponent(route.component), route.process,
            targetUserId = app.userId, targetInstanceId = app.instanceId,
            callerInstanceId = callerInstanceId, installationId = app.installationId, foreground = foreground,
        )
        val destination = request.destination()
        if (!start && !io.hasPending(destination)) {
            val engine = com.tony.opengbox.core.ContainerEngine.get(context)
            if (engine.processSlots.indexOf(request.slotKey(app)) == null) return false
        }
        io.execute(destination) {
            val b = connectBroker() ?: return@execute
            val ok = BinderCall.transactVoid(
                b,
                CrossProcProtocol.BROKER_DESCRIPTOR,
                if (start) CrossProcProtocol.CODE_START else CrossProcProtocol.CODE_STOP,
            ) { data -> CrossProcProtocol.writePayload(data, request) }
            log("crossproc: start=$start ${route.component.flattenToShortString()} ok=$ok")
        }
        return true
    }

    // ---------------------------------------------------------------- 死亡处理

    /** 本地 linkToDeath：目标进程死亡时内核会直接回调，无需中转。 */
    private fun watchLocally(binding: Binding, binder: IBinder) {
        val recipient = IBinder.DeathRecipient {
            log("crossproc: 本地检测到 ${binding.request.targetPackage} 进程死亡")
            notifyDisconnectedOf(binding)
        }
        binding.binder = binder
        runCatching { binder.linkToDeath(recipient, 0) }
            .onSuccess { binding.recipient = recipient }
            .onFailure { log("crossproc: linkToDeath 失败：${it.javaClass.simpleName}") }
    }

    /** 远端观察：把本进程的 notifier 交给中转站，进程死亡时它反向调用。 */
    private fun registerDeathWatch(brokerBinder: IBinder, binding: Binding) {
        val data = android.os.Parcel.obtain()
        val reply = android.os.Parcel.obtain()
        try {
            data.writeInterfaceToken(CrossProcProtocol.BROKER_DESCRIPTOR)
            CrossProcProtocol.writePayload(data, binding.request.copy(intent = null))
            data.writeStrongBinder(binding.notifier)
            val ok = brokerBinder.transact(CrossProcProtocol.CODE_WATCH, data, reply, 0)
            runCatching { reply.readException() }
            val accepted = runCatching { reply.readInt() == 1 }.getOrDefault(false)
            log("crossproc: 死亡观察注册 ok=$ok accepted=$accepted")
        } catch (t: Throwable) {
            log("crossproc: 死亡观察注册失败 ${t.javaClass.simpleName}")
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** 去重后回调调用方（本地 linkToDeath 与远端 notifier 可能都触发）。 */
    private fun notifyDisconnectedOf(binding: Binding) {
        if (!binding.notified.compareAndSet(false, true)) return
        main.post {
            val conn = synchronized(bindings) { bindings.entries.firstOrNull { it.value === binding }?.key }
            runCatching { conn?.onServiceDisconnected(binding.component) }
            log("crossproc: onServiceDisconnected ${binding.component.flattenToShortString()}")
        }
    }

    private fun fail(conn: ServiceConnection?, binding: Binding) {
        main.post {
            if (conn == null || bindings[conn] !== binding) return@post
            runCatching { conn.onNullBinding(binding.component) }
                .onFailure { log("crossproc: null-binding callback failed " + it.javaClass.simpleName) }
        }
    }

    /** 绑定主进程的 Broker（本进程内第一次调用时建立）。 */
    @Synchronized
    private fun connectBroker(): IBinder? {
        brokerConnection?.let { previous ->
            previous.binder?.takeIf { it.isBinderAlive }?.let { return it }
            brokerConnection = null
            previous.close()
        }
        val component = ComponentName(
            context.packageName,
            ContainerBrokerService::class.java.name,
        )
        val result = connector.bindAndWait(component)
        if (result.binder == null) {
            log("crossproc: 连接 Broker 失败：${result.note}")
        } else brokerConnection = result
        return result.binder
    }

    companion object {
        private val instances = ConcurrentHashMap<String, CrossProcClient>()

        fun of(context: Context, log: (String) -> Unit = {}): CrossProcClient =
            instances.getOrPut(context.packageName) { CrossProcClient(context.applicationContext ?: context, log) }
    }
}
