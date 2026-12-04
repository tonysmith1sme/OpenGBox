package com.tony.opengbox.core.runtime.crossproc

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
 *           → transact(BIND, caller, target, class, intentUri)
 *   回主线程：conn.onServiceConnected(component, 目标进程的 IBinder)
 * ```
 *
 * 为什么必须异步：`bindService` 本身是异步 API，而中间要跨两次进程边界（叫起 Broker、
 * 叫起目标进程），不可能在调用点同步返回。
 */
class CrossProcClient(
    private val context: Context,
    private val log: (String) -> Unit = {},
) {

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool { r -> Thread(r, "opengbox-crossproc").apply { isDaemon = true } }
    private val connector = SelfServiceConnector(context)

    /** 本进程缓存的 Broker 代理。 */
    @Volatile
    private var broker: IBinder? = null

    private val pending = Collections.synchronizedMap(HashMap<ServiceConnection, ServiceRequest>())

    data class ServiceRequest(
        val callerPackage: String,
        val targetPackage: String,
        val className: String?,
        val intentUri: String?,
    )

    fun bind(intent: Intent, conn: ServiceConnection?, callerPackage: String, targetPackage: String): Boolean {
        val request = ServiceRequest(
            callerPackage = callerPackage,
            targetPackage = targetPackage,
            className = intent.component?.className,
            intentUri = CrossProcProtocol.encodeIntent(intent),
        )
        if (conn != null) pending[conn] = request

        io.execute {
            val b = broker ?: connectBroker()
            if (b == null) {
                log("crossproc: Broker 不可用（target=$targetPackage）")
                fail(conn)
                return@execute
            }
            broker = b

            val binder = BinderCall.transactBinder(
                b,
                CrossProcProtocol.BROKER_DESCRIPTOR,
                CrossProcProtocol.CODE_BIND,
            ) { data ->
                data.writeString(request.callerPackage)
                data.writeString(request.targetPackage)
                data.writeString(request.className)
                data.writeString(request.intentUri)
            }

            log("crossproc: bind ${request.targetPackage}/${request.className} binder=${binder != null}")
            main.post {
                val component = ComponentName(request.targetPackage, request.className ?: "")
                if (binder != null) {
                    conn?.onServiceConnected(component, binder)
                } else {
                    conn?.onServiceConnected(component, null)
                }
            }
        }
        return true
    }

    fun unbind(conn: ServiceConnection?): Boolean {
        val request = conn?.let { pending.remove(it) } ?: return false
        io.execute {
            val b = broker ?: return@execute
            BinderCall.transactVoid(
                b,
                CrossProcProtocol.BROKER_DESCRIPTOR,
                CrossProcProtocol.CODE_UNBIND,
            ) { data ->
                data.writeString(request.callerPackage)
                data.writeString(request.targetPackage)
                data.writeString(request.className)
                data.writeString(null)
            }
        }
        return true
    }

    fun start(intent: Intent, callerPackage: String, targetPackage: String): Boolean {
        val uri = CrossProcProtocol.encodeIntent(intent)
        val className = intent.component?.className
        io.execute {
            val b = broker ?: connectBroker() ?: return@execute
            broker = b
            BinderCall.transactVoid(
                b,
                CrossProcProtocol.BROKER_DESCRIPTOR,
                CrossProcProtocol.CODE_START,
            ) { data ->
                data.writeString(callerPackage)
                data.writeString(targetPackage)
                data.writeString(className)
                data.writeString(uri)
            }
            log("crossproc: start $targetPackage/$className")
        }
        return true
    }

    private fun fail(conn: ServiceConnection?) {
        main.post { runCatching { conn?.onServiceConnected(ComponentName("", ""), null) } }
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
        /** 进程内单例（每个 guest 进程一份）。 */
        private val instances = ConcurrentHashMap<String, CrossProcClient>()

        fun of(context: Context, log: (String) -> Unit = {}): CrossProcClient =
            instances.getOrPut(context.packageName) { CrossProcClient(context, log) }
    }
}
