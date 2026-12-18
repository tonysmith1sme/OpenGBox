package com.tony.opengbox.core.engine.servicehook

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 跨进程 Service 的**线协议**（纯逻辑部分）。
 *
 * 场景：guest A 跑在 `:g3`，它要 bind 的服务属于 guest B（在 `:g5`）。
 * 一个进程里的 `Binder` 无法直接交给另一个进程，必须经过一次 Binder transaction 中转：
 *
 * ```
 * :g3 调用方
 *   └─ 绑定 ContainerBrokerService（主进程）→ 拿到 IBroker 代理
 *        └─ IBroker.bind(caller, targetPkg, className, intentUri)
 *             └─ 主进程找到目标槽位 → 绑定 SlotServiceN（:g5 进程）
 *                  └─ IProcessAgent.bind(...) → 在 :g5 里起 Service，拿到它的 IBinder
 *             ← 把该 IBinder 写进 reply（跨进程后自动变成代理）
 *   ← 调用方拿到指向 :g5 的 IBinder，直接 transact 即可
 * ```
 *
 * 路由身份和连接令牌独立于业务 Intent；请求方、Broker 与槽位进程随 APK 一同升级。
 */
object CrossProcProtocol {

    const val AGENT_DESCRIPTOR = "opengbox.crossproc.IProcessAgent"
    const val BROKER_DESCRIPTOR = "opengbox.crossproc.IBroker"

    /**
     * 调用方进程里实现、由主进程中转站持有的**回调 Binder**。
     *
     * 这是"回调 binder 代理"的具体落地：`onDied` 由 `:g3` 实现，
     * 写进请求 parcel 后经主进程保存为代理，目标进程死亡时主进程反过来 transact 它。
     */
    const val NOTIFIER_DESCRIPTOR = "opengbox.crossproc.IDeathNotifier"

    const val CODE_BIND = 1
    const val CODE_UNBIND = 2
    const val CODE_START = 3
    const val CODE_PING = 4

    /** 注册死亡观察：参数末尾多一个 notifier binder。 */
    const val CODE_WATCH = 5

    /** 注销死亡观察。 */
    const val CODE_UNWATCH = 6
    const val CODE_STOP = 7

    /** notifier 上的方法：`onDied(targetPackage, className)`。 */
    const val NOTIFIER_CODE_DIED = 1

    /** 一次 bind/start 请求。 */
    data class Request(
        val callerPackage: String,
        val targetPackage: String,
        val className: String?,
        val intentUri: String?,
        val intent: Intent? = null,
        val processName: String? = null,
        val bindingToken: IBinder? = null,
        val targetUserId: Int = 0,
        val targetInstanceId: Int = 1,
        val callerInstanceId: Int = if (callerPackage == targetPackage) targetInstanceId else 1,
        val installationId: String? = null,
        val foreground: Boolean = false,
    ) {
        init {
            require(targetUserId >= 0 && targetInstanceId > 0 && callerInstanceId > 0)
            require(intent?.component?.packageName?.let { it == targetPackage } != false)
            require(intent?.`package`?.let { it == targetPackage } != false)
        }

        fun target(engine: com.tony.opengbox.core.ContainerEngine) =
            engine.registry.find(targetPackage, targetInstanceId)?.takeIf {
                it.userId == targetUserId && it.userId == engine.settings.currentUserId &&
                    (installationId == null || it.installationId == installationId)
            }

        internal fun matchesService(engine: com.tony.opengbox.core.ContainerEngine,
                                    app: com.tony.opengbox.core.engine.model.InstalledApp): Boolean {
            val resolved = engine.services.destination(serviceIntent(), callerPackage, callerInstanceId) ?: return false
            return resolved.app.processKey == app.processKey && resolved.app.installationId == app.installationId &&
                app.processKeyFor(resolved.process) == slotKey(app)
        }

        /** Both broker and slot must resolve the very same component. Keep
         * implicit requests scoped to the target, even without an explicit class. */
        fun serviceIntent(): Intent = (intent?.let { Intent(it) } ?: Intent()).apply {
            if (component == null && className != null) setClassName(targetPackage, className)
            if (component == null && `package` == null && selector == null) setPackage(targetPackage)
        }

        fun slotKey(app: com.tony.opengbox.core.engine.model.InstalledApp): String {
            require(app.userId == targetUserId && app.instanceId == targetInstanceId && app.packageName == targetPackage)
            return app.processKeyFor(processName)
        }
    }

    fun writeRequest(data: Parcel, descriptor: String, code: Int, request: Request) {
        data.writeInterfaceToken(descriptor)
        writePayload(data, request)
    }

    fun writePayload(data: Parcel, request: Request) {
        data.writeInt(7) // protocol version; all in-app endpoints upgrade together
        data.writeString(request.callerPackage)
        data.writeString(request.targetPackage)
        data.writeInt(request.targetUserId)
        data.writeInt(request.targetInstanceId)
        data.writeInt(request.callerInstanceId)
        data.writeString(request.installationId)
        data.writeInt(if (request.foreground) 1 else 0)
        data.writeString(request.className)
        data.writeStrongBinder(request.bindingToken)
        data.writeString(request.processName)
        data.writeTypedObject(request.intent ?: decodeIntent(request.intentUri), 0)
    }

    fun readRequest(data: Parcel): Request {
        require(data.readInt() == 7) { "Unsupported cross-process request version" }
        val caller = data.readString().orEmpty()
        val target = data.readString().orEmpty()
        val user = data.readInt()
        val instance = data.readInt()
        val callerInstance = data.readInt()
        val installation = data.readString()
        val foreground = data.readInt() == 1
        val className = data.readString()
        val bindingToken = data.readStrongBinder()
        val processName = data.readString()
        val intent = data.readTypedObject(Intent.CREATOR)
        return Request(caller, target, className, null, intent, processName, bindingToken, user, instance,
            callerInstance, installation, foreground)
    }

    /** 把 Intent 序列化成可跨进程传输的形式（失败返回 null，由调用方降级）。 */
    fun encodeIntent(intent: Intent): String? =
        runCatching { intent.toUri(Intent.URI_INTENT_SCHEME) }.getOrNull()

    fun decodeIntent(uri: String?): Intent? =
        uri?.let { runCatching { Intent.parseUri(it, Intent.URI_INTENT_SCHEME) }.getOrNull() }
}

/**
 * Service 路由决策（纯函数，可单测）。
 *
 * 决定一次 `bindService` 该走哪条路：完整性拦截 / 本进程 / 跨进程 / 交回系统。
 */
object ServiceRoute {

    enum class Kind {
        /** 目标不在容器内：交回系统。 */
        SYSTEM,

        /** 目标属于**当前** guest 自己：本进程内起 Service。 */
        SAME_PROCESS,

        /** 目标属于**另一个**容器应用：走跨进程中转。 */
        CROSS_PROCESS,
    }

    fun decide(targetPackage: String?, callerPackage: String?, containerPackages: Set<String>): Kind {
        val target = targetPackage ?: return Kind.SYSTEM
        if (target !in containerPackages) return Kind.SYSTEM
        return if (target == callerPackage) Kind.SAME_PROCESS else Kind.CROSS_PROCESS
    }
}

/**
 * 绑定"自己家"的某个服务组件并等待它的 Binder（用于 SlotService / ContainerBrokerService）。
 *
 * 两个进程内的中转都需要这一步：`bindService` 是异步的，这里用有界等待把它变成同步调用，
 * 调用点都在 Binder 线程上，阻塞是允许的（不超过 [timeoutMs]）。
 */
class SelfServiceConnector(
    private val context: Context,
) {

    class Result(
        val binder: IBinder?,
        val note: String,
        private val release: () -> Unit = {},
    ) : AutoCloseable {
        private val closed = java.util.concurrent.atomic.AtomicBoolean()
        override fun close() {
            if (closed.compareAndSet(false, true)) release()
        }
    }

    private val main = Handler(Looper.getMainLooper())

    fun bindAndWait(component: ComponentName, timeoutMs: Long = 5_000): Result {
        require(timeoutMs >= 0)
        check(Looper.myLooper() !== Looper.getMainLooper()) { "Cannot wait for service connection on main thread" }
        val latch = CountDownLatch(1)
        var binder: IBinder? = null

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                binder = service
                latch.countDown()
            }

            override fun onNullBinding(name: ComponentName?) { latch.countDown() }
            override fun onBindingDied(name: ComponentName?) { latch.countDown() }
            override fun onServiceDisconnected(name: ComponentName?) {
                binder = null
                latch.countDown()
            }
        }

        var bindError: Throwable? = null
        val started = runCatching {
            context.bindService(
                Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                conn,
                Context.BIND_AUTO_CREATE,
            )
        }.onFailure { bindError = it }.getOrDefault(false)

        if (!started) {
            return Result(
                null,
                "bindService 被拒绝：$component" +
                    (bindError?.let { "（${it.javaClass.simpleName}: ${it.message}）" } ?: ""),
            )
        }

        val ok = try { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
        catch (interrupted: InterruptedException) {
            runCatching { context.unbindService(conn) }
            Thread.currentThread().interrupt()
            return Result(null, "等待服务连接被中断")
        }
        return if (ok && binder != null) {
            Result(binder, "ok") { runCatching { context.unbindService(conn) }; Unit }
        } else {
            runCatching { context.unbindService(conn) }
            Result(null, if (ok) "服务未提供 Binder：$component" else "等待 ${component.className} 超时")
        }
    }

    /** 供测试/内部使用：在主线程构造一个连接回调。 */
    fun onMain(block: () -> Unit) {
        main.post(block)
    }
}

/** 通用 Binder 调用小工具：写 token + 参数，读异常与返回值。 */
object BinderCall {

    fun transactBinder(
        target: IBinder,
        descriptor: String,
        code: Int,
        writeArgs: (Parcel) -> Unit,
    ): IBinder? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(descriptor)
            writeArgs(data)
            if (!target.transact(code, data, reply, 0)) return null
            reply.readException()
            if (reply.readInt() == 0) null else reply.readStrongBinder()
        } catch (t: Throwable) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun transactVoid(
        target: IBinder,
        descriptor: String,
        code: Int,
        writeArgs: (Parcel) -> Unit,
    ): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(descriptor)
            writeArgs(data)
            if (!target.transact(code, data, reply, 0)) return false
            reply.readException()
            // Some older endpoints only acknowledge the transaction. A
            // service operation can explicitly reject a stale destination.
            reply.dataAvail() == 0 || reply.readInt() == 1
        } catch (t: Throwable) {
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun writeBinderResult(reply: Parcel, binder: IBinder?) {
        reply.writeNoException()
        reply.writeInt(if (binder == null) 0 else 1)
        if (binder != null) reply.writeStrongBinder(binder)
    }

    /** `dispatch` 里用于无返回值的应答。 */
    fun writeVoidResult(reply: Parcel?) {
        reply?.writeNoException()
        reply?.writeInt(1)
    }
}

/** 便于在 Binder 子类里判断调用线程。 */
fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

/** 空的 Binder 基类（占位，避免每个实现重复写 descriptor 样板）。 */
abstract class DescriptorBinder(private val descriptorName: String) : Binder() {
    override fun getInterfaceDescriptor(): String = descriptorName
}
