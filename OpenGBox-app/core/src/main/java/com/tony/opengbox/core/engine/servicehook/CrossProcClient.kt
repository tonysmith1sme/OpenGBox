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
import java.util.concurrent.Executors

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
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "opengbox-crossproc").apply { isDaemon = true } }
    private val connector = SelfServiceConnector(context)

    @Volatile
    private var broker: IBinder? = null

    private data class Binding(
        val request: ServiceRequest,
        val component: ComponentName,
        val notifier: IBinder,
        var recipient: IBinder.DeathRecipient? = null,
        var binder: IBinder? = null,
        val notified: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(),
    )

    private val bindings = Collections.synchronizedMap(HashMap<ServiceConnection, Binding>())

    data class ServiceRequest(
        val callerPackage: String,
        val targetPackage: String,
        val className: String?,
        val intent: Intent?,
    )

    fun bind(intent: Intent, conn: ServiceConnection?, callerPackage: String, targetPackage: String): Boolean {
        val request = ServiceRequest(
            callerPackage = callerPackage,
            targetPackage = targetPackage,
            className = intent.component?.className,
            intent = Intent(intent),
        )
        val component = ComponentName(targetPackage, intent.component?.className ?: "")
        lateinit var binding: Binding
        binding = Binding(
            request = request,
            component = component,
            notifier = DeathNotifierBinder { _, _ -> notifyDisconnectedOf(binding) },
        )
        conn?.let { bindings[it] = binding }

        io.execute {
            val b = broker ?: connectBroker()
            if (b == null) {
                log("crossproc: Broker 不可用（target=$targetPackage）")
                fail(conn, binding)
                return@execute
            }
            broker = b

            val binder = BinderCall.transactBinder(
                b,
                CrossProcProtocol.BROKER_DESCRIPTOR,
                CrossProcProtocol.CODE_BIND,
            ) { data ->
                CrossProcProtocol.writePayload(data, CrossProcProtocol.Request(
                    request.callerPackage, request.targetPackage, request.className, null, request.intent, bindingToken = binding.notifier))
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
        binding.binder?.let { binder ->
            binding.recipient?.let { recipient -> runCatching { binder.unlinkToDeath(recipient, 0) } }
        }
        io.execute {
            binding.binder?.let { binder ->
                binding.recipient?.let { recipient -> runCatching { binder.unlinkToDeath(recipient, 0) } }
            }
            val b = broker ?: return@execute
            if (binding.binder == null) return@execute
            BinderCall.transactVoid(
                b,
                CrossProcProtocol.BROKER_DESCRIPTOR,
                CrossProcProtocol.CODE_UNWATCH,
            ) { data ->
                CrossProcProtocol.writePayload(data, CrossProcProtocol.Request(
                    binding.request.callerPackage, binding.request.targetPackage, binding.request.className, null, binding.request.intent, bindingToken = binding.notifier))
                data.writeStrongBinder(binding.notifier)
            }
            BinderCall.transactVoid(
                b,
                CrossProcProtocol.BROKER_DESCRIPTOR,
                CrossProcProtocol.CODE_UNBIND,
            ) { data ->
                CrossProcProtocol.writePayload(data, CrossProcProtocol.Request(
                    binding.request.callerPackage, binding.request.targetPackage, binding.request.className, null, binding.request.intent))
            }
        }
        return true
    }

    fun start(intent: Intent, callerPackage: String, targetPackage: String): Boolean {
        val snapshot = Intent(intent)
        val className = intent.component?.className
        io.execute {
            val b = broker ?: connectBroker() ?: return@execute
            broker = b
            BinderCall.transactVoid(
                b,
                CrossProcProtocol.BROKER_DESCRIPTOR,
                CrossProcProtocol.CODE_START,
            ) { data ->
                CrossProcProtocol.writePayload(data, CrossProcProtocol.Request(
                    callerPackage, targetPackage, className, null, snapshot))
            }
            log("crossproc: start $targetPackage/$className")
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
            CrossProcProtocol.writePayload(data, CrossProcProtocol.Request(
                binding.request.callerPackage, binding.request.targetPackage, binding.request.className, null, binding.request.intent))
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
    private fun connectBroker(): IBinder? {
        val component = ComponentName(
            context.packageName,
            ContainerBrokerService::class.java.name,
        )
        val result = connector.bindAndWait(component)
        if (result.binder == null) {
            log("crossproc: 连接 Broker 失败：${result.note}")
        }
        return result.binder
    }

    companion object {
        private val instances = ConcurrentHashMap<String, CrossProcClient>()

        fun of(context: Context, log: (String) -> Unit = {}): CrossProcClient =
            instances.getOrPut(context.packageName) { CrossProcClient(context, log) }
    }
}
