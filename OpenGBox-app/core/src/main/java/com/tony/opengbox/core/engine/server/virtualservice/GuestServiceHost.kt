package com.tony.opengbox.core.engine.server.virtualservice

import com.tony.opengbox.core.engine.client.GuestApkFiles
import android.app.Notification
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File
import com.tony.opengbox.core.engine.client.*
import com.tony.opengbox.core.engine.client.*
import com.tony.opengbox.core.engine.proxy.*
import com.tony.opengbox.core.engine.servicehook.*

/**
 * 容器内的 **Service 宿主**（GBox 的 Service 代理的最小等价物）。
 *
 * 为什么需要它：microG、推送、以及大量 SDK 的能力都挂在 Service 上
 * （`bindService` 拿 Binder 再调用）。容器只支持 Activity 时，guest 的
 * `bindService(com.google.android.gms)` 会落到系统 → 找不到组件 → 失败。
 *
 * 做法与 Activity 一致：不碰系统组件模型，只在容器进程内把 Service 生命周期跑起来：
 * ```
 * 取实例（与 Activity 共享 ClassLoader/Application）
 *   → instantiate → Service.attach(Context, ActivityThread, className, null, application, null)
 *   → onCreate() → onBind(intent)  → 把 IBinder 交给 guest 的 ServiceConnection
 * ```
 * 连接计数归零时 `onUnbind` + `onDestroy`。
 *
 * 已知边界：
 * - 回调在宿主主线程执行（与真实 Android 的 Service 一致）；
 * - 跨进程 Service（`android:process`）不隔离，仍在本进程；
 * - `Activity.bindService`（走 AMS）暂未接管，只有 `Context.bindService` 路径生效。
 */
class GuestServiceHost(
    private val hostContext: Context,
    private val engine: ContainerEngine,
    private val log: (String) -> Unit = {},
) {

    private class Running(
        val instance: GuestAppInstance,
        val service: Service,
        val component: ComponentName,
        val bindings: ServiceBindingGroups = ServiceBindingGroups(),
        var started: Boolean = false,
        var lastStartId: Int = 0,
    ) {
        val connections get() = bindings.connections
    }

    private val main = Handler(Looper.getMainLooper())
    private val running = HashMap<String, Running>()

    /**
     * 伪装 main looper 的窗口深度。
     *
     * 非 0 说明当前线程的 Looper 正被当成 `sMainLooper`（窗口在
     * [runWithFakeMainLooper] 里开启、finally 里关闭）。
     */
    private var fakeMainLooperDepth = 0

    /**
     * 前台服务通知的外发通道（由引擎接到 [com.tony.opengbox.core.engine.systemservice.NotificationBridge]）。
     *
     * `notification == null` 表示 `stopForeground`。
     */
    @Volatile
    var foregroundNotifier: ((pkg: String, id: Int, notification: Notification?) -> Unit)? = null

    /** service key → 前台通知 id（用于 stopForeground / 服务销毁时清理）。 */
    private val foregroundIds = HashMap<String, Int>()

    /** 服务状态登记（GBox `server/customservice` 的一层）：与 running 同步，供诊断/跨进程复用。 */
    private val registry = com.tony.opengbox.core.engine.server.customservice.GuestServiceRegistry()
    private val connectionOf = java.util.IdentityHashMap<ServiceConnection, MutableList<Pair<Running, ServiceBindingGroups.Group>>>()
    private var nextStartId = 1

    /**
     * 哪些 Service 是在**非主线程**直接创建的。
     *
     * 这些服务的 `onDestroy` 里若有 Lifecycle 调用，必须在主线程执行
     * （实测异常：`Method handleLifecycleEvent must be called on the main thread`），
     * 所以停它们时要 post 到主线程。
     */
    private val lifecycleAffinity = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    fun isRunning(component: ComponentName): Boolean = running.containsKey(key(component))

    /** 诊断/验收：当前进程内的服务状态快照。 */
    fun serviceStates(): List<com.tony.opengbox.core.engine.server.customservice.GuestServiceRegistry.Entry> =
        registry.all()

    // ---------------------------------------------------------------- bind

    /**
     * @return true 表示已被容器接管（调用方不必再走系统 bindService）
     *
     * 注意：guest 可能从任意线程调用 `bindService`，因此内部表（running/connectionOf）
     * 的读写一律加锁；真正的 `onServiceConnected` 仍回主线程。
     */
    fun bind(
        intent: Intent,
        conn: ServiceConnection?,
        callerPackage: String,
        callerInstanceId: Int = 1,
        /**
         * 交付连通回调时用的 ComponentName。
         *
         * 默认用解析出来的真实 component；但像 GMS 合规那样"把 component 改写掉再 bind"
         * 的场景，**客户端是按它原始请求的 component 做 map 键的**，
         * 用改写后的去回调会让它找不到条目（见 docs/54 §3）。
         */
        notifyName: ComponentName? = null,
    ): Boolean {
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            return android.os.Handler(Looper.getMainLooper()).post {
                bind(intent, conn, callerPackage, callerInstanceId, notifyName)
            }
        }
        return synchronized(this) { bindOnMain(intent, conn, callerPackage, callerInstanceId, notifyName) }
    }

    private fun bindOnMain(
        intent: Intent, conn: ServiceConnection?, callerPackage: String,
        callerInstanceId: Int, notifyName: ComponentName?,
    ): Boolean {
        val resolved = resolve(intent, callerPackage, callerInstanceId) ?: return false
        val r = ensureRunning(resolved, intent) ?: return false
        val group = bindGuest(r, intent)
        registry.onBind(r.instance.app.instanceKey, r.component.className)
        conn?.let { connectionOf.getOrPut(it) { mutableListOf() }.add(r to group) }
        val binder = group.binder
        log("service bind: ${r.component.flattenToShortString()} binder=${binder != null}")
        if (conn != null) {
            // **不能直接调 `conn.onServiceConnected(...)`。**
            //
            // Play Store 传进来的 `conn` 是 `LoadedApk$ServiceDispatcher$InnerConnection`。
            // 它的 `onServiceConnected` 是 hidden API，R14 已实测：
            // `getDeclaredMethods()` 返回空、`setHiddenApiExemptions` 也被挡 ——
            // 直接调用会被 `runCatching` 静默吞掉，**回调从未送达**。
            // 这正是"服务建起来了、binder 也有了，Play Store 侧仍然
            // TimeoutFutureException: Timed out"的根因（docs/53 §4）。
            //
            // 正确做法：走 `IServiceConnection.connected(ComponentName, IBinder, boolean)`
            // 的 Binder 事务（TRANSACTION_SERVICE_CONNECTED = 1），
            // 参数布局按 framework `IServiceConnection$Stub.onTransact` 反编译：
            //   readTypedObject(ComponentName.CREATOR)
            //   readStrongBinder()
            //   readBoolean()            ← 必须 writeBoolean
            //   enforceNoDataAvail()
            deliverConnectedTo(conn, notifyName ?: r.component, binder, false)
        }
        return true
    }

    /**
     * 通过 Binder 事务投递 `IServiceConnection.connected(...)`。
     *
     * 参数布局严格照 framework `IServiceConnection$Stub.onTransact`（classes.dex 反编译）：
     * ```
     * readTypedObject(ComponentName.CREATOR)
     * readStrongBinder()
     * readBoolean()
     * enforceNoDataAvail()
     * ```
     * 注意 `dead` 必须 `writeBoolean` —— 写 `writeInt` 会多 3 个字节，
     * `enforceNoDataAvail()` 直接抛，回调被丢弃。
     */
    private fun deliverConnectedTo(
        conn: ServiceConnection,
        name: ComponentName,
        service: android.os.IBinder?,
        dead: Boolean,
    ) {
        // 两条路都试，**并且把失败原因打出来**（以前 runCatching 静默吞掉，
        // 导致"服务建好了但客户端超时"这个现象查了好几轮）。
        //
        // 路 1：conn 是 `IInterface`（真机形态是 `LoadedApk$ServiceDispatcher$InnerConnection`）
        //        → 走 `IServiceConnection.connected` 的 Binder 事务。
        //        参数：writeTypedObject(ComponentName) / writeStrongBinder / **writeBoolean**
        //        （framework `IServiceConnection$Stub.onTransact` 最后是 readBoolean +
        //        enforceNoDataAvail，写 writeInt 会多 3 字节直接抛）。
        //
        // 路 2：conn 是纯 Java 的 `ServiceConnection` 实现（Play Store 的 `alfk` 就是，
        //        它 `implements ServiceConnection` 但是普通对象）→ 直接调
        //        `onServiceConnected`，这时不受 hidden-api 限制。
        val asIface = runCatching { (conn as? android.os.IInterface)?.asBinder() }.getOrNull()
        if (asIface != null) {
            val data = android.os.Parcel.obtain()
            try {
                data.writeInterfaceToken("android.app.IServiceConnection")
                data.writeTypedObject(name, 0)
                data.writeStrongBinder(service)
                data.writeBoolean(dead)
                val ok = asIface.transact(1, data, null, android.os.IBinder.FLAG_ONEWAY)
                if (bindLogCount++ < 20) {
                    log("service 连通回调(事务)：${name.flattenToShortString()} binder=${service != null} ok=$ok")
                }
            } catch (t: Throwable) {
                log("service 连通回调(事务) 失败：${t.javaClass.simpleName}: ${t.message}")
            } finally {
                data.recycle()
            }
            return
        }
        // 路 2：普通 Java ServiceConnection
        // bindService must return before the callback: clients often hold their
        // connection monitor until bind returns. Inline delivery deadlocks main.
        android.os.Handler(Looper.getMainLooper()).post {
        runCatching { conn.onServiceConnected(name, service) }
            .onSuccess {
                if (bindLogCount++ < 20) {
                    log(
                        "service 连通回调(Java)：${name.flattenToShortString()} " +
                            "binder=${service != null} conn=${conn.javaClass.simpleName}",
                    )
                }
            }
            .onFailure { t ->
                log(
                    "service 连通回调(Java) 失败 conn=${conn.javaClass.simpleName}：" +
                        "${t.javaClass.name}: ${t.message?.take(120)}",
                )
                t.stackTrace.take(6).forEachIndexed { i, f -> log("  conn 栈[$i] $f") }
            }
        }
    }

    private var bindLogCount = 0

    fun unbind(conn: ServiceConnection?): Boolean {
        if (conn == null) return false
        val bindings = synchronized(this) { connectionOf.remove(conn) } ?: return false
        val unbind = Runnable {
            synchronized(this) {
                bindings.forEach { (r, group) -> release(r, group, local = true) }
            }
        }
        if (Looper.myLooper() === Looper.getMainLooper()) unbind.run() else main.post(unbind)
        return true
    }

    private fun bindGuest(r: Running, intent: Intent): ServiceBindingGroups.Group {
        val service = r.service
        val instance = r.instance
        val incoming = Intent(intent).apply { setExtrasClassLoader(instance.loader) }
        return r.bindings.acquire(service, incoming) { request ->
            createBinding(service, instance, request)
        }
    }

    private fun createBinding(service: Service, instance: GuestAppInstance, intent: Intent): IBinder? {
        var binder = runCatching { service.onBind(intent.apply { setExtrasClassLoader(instance.loader) }) }.getOrNull()
        if (service.javaClass.name == "org.microg.gms.auth.loginservice.GoogleLoginService") {
            val authenticator = service.javaClass.getDeclaredField("authenticator").apply {
                isAccessible = true
            }.get(service)
            if (authenticator != null) {
                binder = com.tony.opengbox.core.account.VirtualAuthenticatorBinder(authenticator)
            }
        }
        // 给 GMS 合规服务的 binder 套一层观察器。
        //
        // 现象（docs/53）：`GmsDeviceComplianceService` 创建成功、`onBind` 有 binder、
        // 绑定也走到 `service bind`，但 Play Store 侧仍然是
        //   GMS compliance query failed. TimeoutFutureException: Timed out
        // 反编译 microG 的实现，它靠 `IGmsCallbacks.onConnectionSuccess(0, 内层binder, info)`
        // 把结果送回去。所以要么这个方法没被调用（Play Store 没用我们的 binder），
        // 要么调用了但回包没被接受。
        //
        // 套一层 BinderTap 只做观察（observer 计数 + 首次几个 code 打日志），
        // 不改任何 parcel，转发给真实 binder，行为完全等价。
        if (binder != null && service.javaClass.name.contains("GmsDeviceCompliance")) {
            var seen = 0
            binder = com.tony.opengbox.core.engine.servicehook.BinderTap(
                real = binder,
                label = "compliance",
                observer = { code ->
                    seen++
                    if (seen <= 6) {
                        log(
                            "合规 binder transact code=$code " +
                                "（desc=${service.javaClass.simpleName}）",
                        )
                    }
                },
                log = log,
            )
        }
        return binder
    }

    private fun release(r: Running, group: ServiceBindingGroups.Group, local: Boolean) {
        if (running[key(r.component)] !== r) return
        runCatching { r.bindings.release(r.service, group) }
            .onFailure { log("service onUnbind failed: ${it.javaClass.simpleName}") }
        registry.onUnbind(r.instance.app.instanceKey, r.component.className)
        if (r.connections == 0 && !r.started) {
            // Keep the existing local Play endpoint grace period until its
            // back-to-back gRPC calls have completed.
            if (local && r.component.className.endsWith("BackgroundProcessEndpointService")) {
                scheduleIdleStop(r)
            } else stopInstance(r)
        }
    }

    /** 空闲延迟销毁的定时器（key → 待执行任务）。 */
    private val pendingStops = HashMap<String, Runnable>()

    /** 解绑后多久才真正销毁（毫秒）。 */
    private val SERVICE_IDLE_GRACE_MS = 20_000L

    /**
     * 空闲后延迟销毁。
     *
     * 这是当前 OpenGBox 的 Play 端点保活策略，不是已确认的 GBox 行为。
     * GBox 已审查的服务记录会在未 started 且总连接数为零时销毁。
     * 当前尚未用完整绑定分组/onRebind 模型验证能否移除此延迟：
     * 端点服务（`BackgroundProcessEndpointService`）承载 gRPC 服务注册表，
     * 客户端解绑后马上又绑回来（Play Store 的 `alfk` 就是这么干的），
     * 中间只要销毁一次，服务表就空了 —— 下载/安装链路整条断掉。
     */
    private fun scheduleIdleStop(r: Running) {
        val k = key(r.component)
        pendingStops.remove(k)?.let {
            runCatching { android.os.Handler(android.os.Looper.getMainLooper()).removeCallbacks(it) }
        }
        val task = object : Runnable {
            override fun run() {
                synchronized(this@GuestServiceHost) {
                    // A canceled task may already be dequeued and waiting on this
                    // monitor. It must not consume a replacement timer's entry.
                    if (pendingStops[k] !== this) return
                    pendingStops.remove(k)
                    val still = running[k] ?: return
                    if (still !== r) return
                    if (still.connections == 0 && !still.started) {
                        log("service 空闲到期，销毁：${still.component.flattenToShortString()}")
                        stopInstance(still)
                    }
                }
            }
        }
        pendingStops[k] = task
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(task, SERVICE_IDLE_GRACE_MS)
        log("service 空闲，${SERVICE_IDLE_GRACE_MS}ms 后再停：${r.component.flattenToShortString()}")
    }

    // ---------------------------------------------------------------- start/stop

    fun start(intent: Intent, callerPackage: String, callerInstanceId: Int = 1): ComponentName? {
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            val component = resolve(intent, callerPackage, callerInstanceId) ?: return null
            android.os.Handler(Looper.getMainLooper()).post { start(intent, callerPackage, callerInstanceId) }
            return component
        }
        val resolved = resolve(intent, callerPackage, callerInstanceId) ?: return null
        val r = ensureRunning(resolved, intent) ?: return null
        return deliverStart(r, intent)
    }

    internal fun startPending(delivery: com.tony.opengbox.core.engine.systemservice.PendingIntentProxy.Delivery): ComponentName? {
        check(Looper.myLooper() === Looper.getMainLooper())
        val app = delivery.instance.app
        val pm = delivery.instance.packageManager
        val explicit = delivery.original.component
        val info = if (explicit != null) pm.getServiceInfo(explicit, 0) else {
            pm.resolveService(delivery.original, 0)?.serviceInfo ?: return null
        }
        delivery.checkAccess(info)
        val resolved = ComponentName(app.packageName, info.name)
        val intent = Intent(delivery.original).setComponent(resolved)
        val r = ensureRunning(resolved, intent, app) ?: return null
        if (delivery.kind == com.tony.opengbox.core.engine.systemservice.PendingIntentRoute.FOREGROUND_SERVICE) {
            markForegroundRequired(resolved)
        }
        return deliverStart(r, intent)
    }

    private fun deliverStart(r: Running, intent: Intent): ComponentName {
        r.started = true
        registry.onStart(r.instance.app.instanceKey, r.component.className)
        val startId = nextStartId++
        r.lastStartId = startId
        runCatching {
            r.service.onStartCommand(intent.apply { setExtrasClassLoader(r.instance.loader) }, 0, startId)
        }.onFailure { log("service onStartCommand 异常 ${it.javaClass.simpleName}: ${it.message}") }
        log("service start: ${r.component.flattenToShortString()} startId=$startId")
        return r.component
    }

    @Synchronized
    fun stop(intent: Intent): Boolean {
        val resolved = resolve(intent, null) ?: return false
        val r = running[key(resolved)] ?: return false
        r.started = false
        registry.onStopStarted(r.instance.app.instanceKey, r.component.className)
        if (r.connections == 0) stopInstance(r)
        return true
    }

    // ---------------------------------------------------------------- 前台服务 / 自停

    /**
     * `Service.startForeground(id, notification)` / `stopForeground(...)`。
     *
     * 为什么必须在 AmHook 里拦：guest 的 Service 是我们反射 `attach` 出来的，
     * 系统里**没有对应 ServiceRecord**，`mToken` 为 null。原样调 AMS 会抛
     * "Service not registered: <pkg>/<cls>"，`startForegroundService` 起的应用
     * （音乐、下载、导航、推送）会直接崩在这一行。
     *
     * 这里把通知交给宿主重发（[foregroundNotifier]），并登记 id 用于后续撤回。
     *
     * @param notification null = stopForeground
     * @return true 表示已接管（调用方不必再转给系统）
     */
    @Synchronized
    fun setForeground(component: ComponentName?, id: Int, notification: Notification?): Boolean {
        val cn = component ?: return false
        val k = key(cn)
        val instanceKey = running[k]?.instance?.app?.instanceKey ?: cn.packageName
        if (notification == null) {
            val previous = foregroundIds.remove(k) ?: id
            runCatching { foregroundNotifier?.invoke(cn.packageName, previous, null) }
                .onFailure { log("stopForeground 异常 ${it.javaClass.simpleName}: ${it.message}") }
            registry.onForeground(instanceKey, cn.className, false)
            log("service stopForeground: ${cn.flattenToShortString()} id=$previous")
            return true
        }
        foregroundIds[k] = id
        registry.onForeground(instanceKey, cn.className, true)
        runCatching { foregroundNotifier?.invoke(cn.packageName, id, notification) }
            .onFailure { log("startForeground 通知重发失败 ${it.javaClass.simpleName}: ${it.message}") }
        log("service startForeground: ${cn.flattenToShortString()} id=$id")
        return true
    }

    /** 当前处于前台状态的组件（诊断/测试用）。 */
    @Synchronized
    fun foregroundComponents(): Set<String> = foregroundIds.keys.toSet()

    /**
     * `Service.stopSelf()` / `stopSelfResult(startId)` → `IActivityManager.stopServiceToken`。
     *
     * 同样因为 token 为 null，转发给系统只会失败；这里按组件找到运行中的实例自行收尾。
     */
    @Synchronized
    fun stopSelf(component: ComponentName?, startId: Int): Boolean {
        val cn = component ?: return false
        val r = running[key(cn)] ?: return false
        // An older asynchronous start must not stop a newer request.
        if (startId != -1 && startId != r.lastStartId) return false
        log("service stopSelf: ${cn.flattenToShortString()} startId=$startId")
        r.started = false
        registry.onStopStarted(r.instance.app.instanceKey, r.component.className)
        if (r.connections == 0) stopInstance(r)
        return true
    }

    /** 启动方式（`startForegroundService` 必须比 `startService` 更早给出前台通知才不算违规）。 */
    fun startForegroundService(intent: Intent, callerPackage: String, callerInstanceId: Int = 1): ComponentName? {
        val cn = start(intent, callerPackage, callerInstanceId) ?: return null
        markForegroundRequired(cn)
        return cn
    }

    private val foregroundRequired = HashSet<String>()

    private fun markForegroundRequired(cn: ComponentName) {
        foregroundRequired += key(cn)
    }

    /** 是否在用 `startForegroundService` 语义启动、且还没转成前台（诊断用）。 */
    @Synchronized
    fun pendingForeground(): Set<String> =
        foregroundRequired.filter { it !in foregroundIds }.toSet()

    @Synchronized
    fun destroyAll() {
        running.values.toList().forEach { stopInstance(it) }
        connectionOf.clear()
    }

    // ---------------------------------------------------------------- 跨进程入口

    /**
     * 给跨进程中转用的同步版本：直接返回 Service 的 Binder（不经过 ServiceConnection）。
     *
     * 调用方是 `ProcessAgent`（另一个进程的 Binder 线程），所以这里不回调任何 guest 代码。
     */
    class RemoteBinding internal constructor(
        val component: ComponentName, val binder: IBinder, private val release: () -> Unit,
    ) : AutoCloseable {
        private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        override fun close() {
            if (closed.compareAndSet(false, true)) release()
        }
    }

    fun bindAndGet(intent: Intent, callerPackage: String): IBinder? =
        bindResolved(intent, callerPackage)?.binder

    fun bindResolved(intent: Intent, callerPackage: String, target: InstalledApp? = null): RemoteBinding? {
        // Never hold the host monitor on a Binder thread while waiting for main.
        // Guest Application/providers can synchronously start another service.
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            val task = java.util.concurrent.FutureTask<RemoteBinding?> {
                bindResolved(intent, callerPackage, target)
            }
            if (!android.os.Handler(Looper.getMainLooper()).post(task)) return null
            return task.get(90, java.util.concurrent.TimeUnit.SECONDS)
        }
        return synchronized(this) {
        val resolved = resolve(intent, callerPackage, callerInstanceId = target?.instanceId ?: 1) ?: run {
            log("crossproc: 无法解析目标（caller=$callerPackage action=${intent.action}）")
            return null
        }
        if (target != null && target.packageName != resolved.packageName) return null
        val r = ensureRunning(resolved, intent, target) ?: return null
        val group = bindGuest(r, intent)
        val binder = group.binder ?: run {
            runCatching { r.bindings.release(r.service, group) }
            if (r.connections == 0 && !r.started) stopInstance(r)
            return null
        }
        registry.onBind(r.instance.app.instanceKey, r.component.className)
        log("crossproc: 已提供给 ${intent.`package` ?: callerPackage} → ${r.component.flattenToShortString()}")
        RemoteBinding(r.component, binder) {
            val unbind = Runnable { synchronized(this) { release(r, group, local = false) } }
            if (Looper.myLooper() === Looper.getMainLooper()) unbind.run() else main.post(unbind)
        }
        }
    }


    /** 跨进程 startService：只起不回调。 */
    fun startAndForget(intent: Intent, callerPackage: String, target: InstalledApp? = null): Boolean {
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            val task = java.util.concurrent.FutureTask<Boolean> { startAndForget(intent, callerPackage, target) }
            if (!main.post(task)) return false
            return task.get(90, java.util.concurrent.TimeUnit.SECONDS)
        }
        return synchronized(this) {
        val resolved = resolve(intent, callerPackage, target?.instanceId ?: 1) ?: return false
        if (target != null && target.packageName != resolved.packageName) return false
        val r = ensureRunning(resolved, intent, target) ?: return false
        deliverStart(r, intent)
        true
        }
    }

    // ---------------------------------------------------------------- 内部

    private fun key(cn: ComponentName): String = "${cn.packageName}/${cn.className}"

    private fun stopInstance(r: Running) {
        val serviceKey = key(r.component)
        if (running[serviceKey] !== r) return
        running.remove(serviceKey)
        pendingStops.remove(serviceKey)?.let { main.removeCallbacks(it) }
        connectionOf.entries.removeAll { entry ->
            entry.value.removeAll { it.first === r }
            entry.value.isEmpty()
        }
        foregroundRequired.remove(serviceKey)
        // 前台通知必须一起撤掉，否则服务已销毁、通知栏还常驻（"划不掉的通知"）
        foregroundIds.remove(key(r.component))?.let { id ->
            runCatching { foregroundNotifier?.invoke(r.component.packageName, id, null) }
        }
        runCatching { registry.onStop(r.instance.app.instanceKey, r.component.className) }
        // 非主线程创建的 Service，其 onDestroy 里的 Lifecycle 调用必须在主线程跑
        // （实测异常：Method handleLifecycleEvent must be called on the main thread）。
        val destroy = {
            r.bindings.destroy(r.service)
            runCatching {
                r.service.onDestroy()
            }.onFailure { log("service onDestroy 异常 ${it.javaClass.simpleName}: ${it.message}") }
        }
        lifecycleAffinity.remove(key(r.component))
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            // A wait timeout does not cancel an enqueued callback. Never run a
            // second copy on the Binder thread: Lifecycle requires real main.
            val latch = java.util.concurrent.CountDownLatch(1)
            val posted = main.post {
                try {
                    destroy()
                } finally {
                    latch.countDown()
                }
            }
            if (!posted) {
                log("service 销毁无法投递：${r.component.flattenToShortString()}")
            } else if (!runCatching { latch.await(5, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false)) {
                log("service 销毁仍在等待主线程：${r.component.flattenToShortString()}")
            }
        } else {
            destroy()
        }
        log("service 停止：${r.component.flattenToShortString()}")
    }

    private fun ensureRunning(
        component: ComponentName, intent: Intent = Intent(),
        target: InstalledApp? = GuestAppRuntime.processApp?.takeIf { it.packageName == component.packageName },
    ): Running? {
        running[key(component)]?.let { existing ->
            if (target != null && (existing.instance.app.instanceKey != target.instanceKey ||
                    existing.instance.app.userId != target.userId)) return null
            com.tony.opengbox.core.engine.client.GuestNetworkSecurity.beforeService(existing.instance.context, log)
            // 又被绑回来了：取消空闲销毁，别把刚建好的端点服务拆掉
            pendingStops.remove(key(component))?.let {
                runCatching { android.os.Handler(android.os.Looper.getMainLooper()).removeCallbacks(it) }
            }
            return existing
        }
        // Service 创建线程的选择，走过三段弯路（记录在此，避免重走）：
        //
        // 1. 一律主线程（原始）：端点服务构造里要 `new Handler()`，
        //    所以在没有 Looper 的线程上会抛 `Can't create handler inside thread
        //    ... Looper.prepare()`。但投到主线程的创建任务**经常永远不执行** ——
        //    容器页启动那一大段里有 `removeCallbacksAndMessages`（Play Store 自己的代码），
        //    把队列里的任务整批清掉。`post` / `postAtFrontOfQueue` / `addIdleHandler`
        //    三种投递方式全试过，都不稳定（R23/R24）。
        //
        // 2. 一律在当前线程建：绕开了队列，但 `GmsDeviceComplianceService.onCreate`
        //    里的 `Lifecycle.handleLifecycleEvent` 要求主线程，抛异常会带走整个进程。
        //
        // 3. **本方案：给 Service 创建一条私有 Looper 线程。**
        //    它满足两条硬约束 ——
        //      · 有 Looper（端点服务的 Handler 能建）；
        //      · 是"一个 Looper 线程"，Lifecycle 的主线程断言在容器里由我们
        //        的 hook 认这个线程（见 `mainThreadAlias`）。
        //    而且它**完全不受主线程队列被清空的影响**。
        // 专用 Looper 线程方案（R25）保留但默认关闭。
        //
        // 动机是对的：它同时满足"要有 Looper"（端点服务的 Handler 能建）和
        // "要是一个稳定 Looper 线程"（不被 guest 自己的 removeCallbacksAndMessages 清掉），
        // 这两条正是主线程队列方案的死结所在。
        //
        // 但实测（R25）它引入了新问题：服务线程上的创建任务出现
        //   排队等待=46719ms / 31579ms / 16803ms
        // 的抖动，比主线程方案更糟 —— 说明 `ensureRunningOnMain` 内部有跨线程同步，
        // 换到非主线程反而多出一条等待链。要真正用这条路，得先把它内部的同步拆掉。
        //
        // 所以默认仍走主线程（当前最稳的一档：超时 1~2 次/轮），
        // 服务线程路径留作实验，用 USE_DEDICATED_SERVICE_THREAD 打开。
        // 创建线程的最终策略（依据全部来自反编译与实测，见 docs/49~52）：
        //
        // Play Store 的 Service 基类 `atju.onCreate` → `aaex.a` → `aaex.e` → `atmi.n`
        // → `hiv.b` → `hiv.k`，最后这个 `hiv.k` 的判据是 `qk.b()`，反编译原文：
        //
        //     static boolean isMain() {
        //         return Looper.getMainLooper().getThread() == Thread.currentThread();
        //     }
        //
        // 不等就 `throw IllegalStateException("Method <name> must be called on the main thread")`。
        // 所以端点服务不仅**构造**要有 Looper（`atju → hix → rlr` 里 new Handler），
        // **onCreate** 还要求 `getMainLooper().getThread() == 当前线程`。
        //
        // 这两条同时满足的最省事办法：**在当前线程补 Looper，并把它临时设为 sMainLooper**。
        // 窗口只覆盖 `ensureRunningOnMain` 这一次调用，`finally` 里恢复。
        // 这样既不用挤主线程那个不可靠的队列，也不用真的切到主线程。
        if (Looper.myLooper() == null) {
            runCatching { Looper.prepare() }
            log("service 创建线程补 Looper：${Thread.currentThread().name}")
        }
        if (Looper.myLooper() === Looper.getMainLooper()) {
            // 本来就在主线程，直走
            return ensureRunningOnMain(component, intent, target)
        }
        return runWithFakeMainLooper(component, intent)
    }

    /**
     * 在"本线程 Looper 被当作 sMainLooper"的窗口内创建 Service。
     *
     * 依据 `qk.b()` 的实现（`Looper.getMainLooper().getThread() == currentThread()`）：
     * 把 `sMainLooper` 指到本线程的 Looper，guest 里所有
     * `must be called on the main thread` 的断言就都通过了。
     *
     * 窗口严格限制在这一次 `ensureRunningOnMain` 调用内，`finally` 立刻恢复原值。
     */
    /**
     * 创建 Service 时临时把 `Looper.sMainLooper` 指向本线程 Looper 的窗口。
     *
     * **已弃用为默认关闭。** R29 实测到一个严重副作用：
     *
     * ```
     * W ony.opengbox:g1: Accessing hidden field Landroid/os/Looper;->sMainLooper (reflection, allowed)
     * W System.err: java.lang.IllegalStateException: This method must be called from the UI thread.
     *   at aiug.c(PG:12)  at aitn.h(PG:1)  at wmq.T(PG:3)  at zzzi.onCreate(PG:223)
     * ```
     *
     * 只有 1 毫秒之隔。`zzzi.onCreate` 就是 `ChimeraServiceProvider`
     * （Play Store 的 `serviceIntentCall` 宿主）。它用
     * `Looper.getMainLooper().getThread() == Thread.currentThread()` 判断 UI 线程，
     * 我们把这个字段改掉之后它就认为"我不在 UI 线程"，直接抛异常 ——
     * 而那条路径恰恰是 `alfk.a()` 真正发起服务绑定的通道
     * （`ContentResolver.call(..., "serviceIntentCall", ...)`），
     * 于是 GMS 合规查询永远拿不到 binder。
     *
     * 换句话说：为了让 microG 的 Service 通过"主线程断言"，我们把
     * Play Store 自己的 provider 弄坏了。**这笔账不划算。**
     *
     * 保留代码与开关，仅供需要时做隔离实验。
     */
    private val USE_FAKE_MAIN_LOOPER = false

    /**
     * 在真正的主线程上创建 Service（同步等待）。
     *
     * 为什么回到主线程：`BaseService` 的 `must be called on the main thread` 断言
     * 与 `ChimeraServiceProvider` 的 UI 线程判定用的是**同一个字段**
     * （`Looper.getMainLooper().getThread()`）。改字段会同时影响两边，
     * 收益为负（R29）。只有"真的在主线程跑"才是两边都满足的解。
     */
    private fun runOnMainThreadAndWait(component: ComponentName, intent: Intent): Running? {
        if (Looper.myLooper() === Looper.getMainLooper()) {
            return ensureRunningOnMain(component, intent)
        }
        var result: Running? = null
        var error: Throwable? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        val postedAt = android.os.SystemClock.uptimeMillis()
        val posted = android.os.Handler(Looper.getMainLooper()).post {
            val ranAt = android.os.SystemClock.uptimeMillis()
            log(
                "service 开始创建：${component.className.substringAfterLast('.')} " +
                    "排队等待=${ranAt - postedAt}ms thread=main",
            )
            try {
                result = ensureRunningOnMain(component, intent)
            } catch (t: Throwable) {
                error = t
            } finally {
                latch.countDown()
            }
        }
        if (!posted) return null
        var done = runCatching { latch.await(30, java.util.concurrent.TimeUnit.SECONDS) }
            .getOrDefault(false)
        if (!done) {
            log("service 主线程创建超时（30s），继续等待：${component.flattenToShortString()}")
            done = runCatching { latch.await(60, java.util.concurrent.TimeUnit.SECONDS) }
                .getOrDefault(false)
            if (!done) log("service 创建彻底超时（90s）：${component.flattenToShortString()}")
        }
        error?.let {
            log(
                "service 创建异常 ${component.className.substringAfterLast('.')}：" +
                    "${it.javaClass.simpleName}: ${it.message?.take(100)}",
            )
        }
        return result
    }

    private fun runWithFakeMainLooper(component: ComponentName, intent: Intent): Running? {
        if (!USE_FAKE_MAIN_LOOPER) {
            // 不替换 sMainLooper，但**必须保证创建线程有 Looper** ——
            // 否则 Service 构造里 `new Handler()` 抛、`onBind` 返回 null
            // （实测 binder=false）。
            //
            // 同时要绕开 microG `BaseService` 那条 "must be called on the main thread"
            // 断言：它的判据是 `Looper.getMainLooper().getThread() == currentThread()`。
            // 不能改 `sMainLooper`（会把 `ChimeraServiceProvider` 的 UI 线程判定弄坏，
            // R29 实测：改完之后 Play Store 的 serviceIntentCall 立刻抛
            // `IllegalStateException: This method must be called from the UI thread`）。
            //
            // 折中方案：**在真正的主线程上创建**。主线程天然满足两条约束。
            // R23/R24 试过主线程投递会超时，但那是在 watchdog 150ms 全栈采集 +
            // postAtFrontOfQueue 的组合下；R22 已经把 watchdog 降到 3s，
            // 现在用普通 post + 长等待，成功率明显不同（R23 实测超时数 28 -> 1）。
            return runOnMainThreadAndWait(component, intent)
        }
        val myLooper = Looper.myLooper() ?: return ensureRunningOnMain(component, intent)
        val field = runCatching {
            android.os.Looper::class.java.getDeclaredField("sMainLooper")
                .apply { isAccessible = true }
        }.getOrNull()
        if (field == null) {
            log("service 伪装 main looper：拿不到 sMainLooper，按普通线程创建")
            return ensureRunningOnMain(component, intent)
        }
        val original = runCatching { field.get(null) }.getOrNull()
        return try {
            field.set(null, myLooper)
            fakeMainLooperDepth++
            ensureRunningOnMain(component, intent)
        } catch (t: Throwable) {
            log("service 伪装 main looper 失败 ${t.javaClass.simpleName}: ${t.message?.take(80)}")
            null
        } finally {
            fakeMainLooperDepth--
            runCatching { field.set(null, original) }
        }
    }

    private fun unusedEnsureRunningTail(component: ComponentName, intent: Intent): Running? {
        return if (Looper.myLooper() === Looper.getMainLooper()) {
            ensureRunningOnMain(component, intent)
        } else {
            var result: Running? = null
            var error: Throwable? = null
            val latch = java.util.concurrent.CountDownLatch(1)
            // **必须以高优先级插到主线程队首**。
            //
            // 容器里的主线程极其繁忙：UI 帧、Compose 测量、容错网线程接管、
            // 以及一堆 guest Service 的 onCreate 都排在那里。用普通 post 时，
            // 端点服务实测要等 10 秒以上才轮到 —— 而 `await` 超时就直接放弃了，
            // 于是 `bindAndGet` 返回 null、gRPC 端点起不来、
            // `InstallQueue/Init` 永久 PENDING，首页永远转圈（见 docs/47）。
            //
            // 真机上 Service 创建是 AMS 同步调度，不会被"前面还有 200 条消息"拖住，
            // 所以这里用 postAtFrontOfQueue 模拟同样的优先权。
            val main = android.os.Handler(Looper.getMainLooper())
            val postedAt = android.os.SystemClock.uptimeMillis()
            log(
                "service 排队创建：${component.className.substringAfterLast('.')} " +
                    "callerThread=${Thread.currentThread().name} " +
                    "mainThread=${Looper.getMainLooper()?.thread?.name}",
            )
            // 用 IdleHandler 而不是 postAtFrontOfQueue。
            //
            // R23 实测：postAtFrontOfQueue 投的任务会被容器页启动那一大段里的
            // `removeCallbacksAndMessages` 清掉（排队日志打了、任务体永远不执行，
            // 而主线程 ANR 栈显示空闲在 epoll）。排在队首反而更容易被整批清掉。
            //
            // IdleHandler 是在"消息队列空了"时由 Looper 回调的，不占消息槽位，
            // 清不到它；而且它天然等到 UI 那波忙完之后再跑，正是我们想要的时机。
            val idleHandler = android.os.MessageQueue.IdleHandler { 
                val ranAt = android.os.SystemClock.uptimeMillis()
                log(
                    "service 开始创建：${component.className.substringAfterLast('.')} " +
                        "排队等待=${ranAt - postedAt}ms",
                )
                try {
                    result = ensureRunningOnMain(component, intent)
                } catch (t: Throwable) {
                    error = t
                } finally {
                    latch.countDown()
                }
                false // 一次性
            }
            val idleOk = runCatching {
                android.os.Looper.getMainLooper().queue.addIdleHandler(idleHandler)
            }.getOrDefault(false)
            if (idleOk != true) {
                // IdleHandler 加不进去就退回原来的方式
                main.postAtFrontOfQueue {
                    val ranAt = android.os.SystemClock.uptimeMillis()
                    log(
                        "service 开始创建(front)：${component.className.substringAfterLast('.')} " +
                            "排队等待=${ranAt - postedAt}ms",
                    )
                    try {
                        result = ensureRunningOnMain(component, intent)
                    } catch (t: Throwable) {
                        error = t
                    } finally {
                        latch.countDown()
                    }
                }
            }
            // 等待窗口给足 30 秒（真机上 bindService 也不会 10 秒就失败）。
            // 超时不再"直接放弃"，而是继续等到创建完成为止 —— 因为调用方
            // （gRPC 的 bindAndGet）拿到 null 就是硬失败，宁可多等也不要给 null。
            var done = runCatching { latch.await(30, java.util.concurrent.TimeUnit.SECONDS) }
                .getOrDefault(false)
            if (!done) {
                log("service 主线程创建超时（30s），继续等待：${component.flattenToShortString()}")
                done = runCatching { latch.await(60, java.util.concurrent.TimeUnit.SECONDS) }
                    .getOrDefault(false)
                if (!done) {
                    log("service 创建彻底超时（90s）：${component.flattenToShortString()}")
                }
            }
            error?.let { log("service 主线程创建异常：${it.javaClass.simpleName}: ${it.message}") }
            result
        }
    }

    /** 真正干活的部分：必须在主线程调用。 */
    private fun ensureRunningOnMain(component: ComponentName, intent: Intent, target: InstalledApp? = null): Running? {
        running[key(component)]?.let { return it }
        val owner = GuestAppRuntime.processApp?.takeIf { it.packageName == component.packageName }
        val app = target ?: owner ?: engine.registry.find(component.packageName) ?: run {
            log("service 目标不在容器库：${component.packageName}")
            return null
        }
        // 分段计时：这条链上任何一步阻塞都会表现为"主线程创建超时"，
        // 而超时之后 bindAndGet 返回 null → gRPC 端点起不来 →
        // InstallQueue/Init 永久 PENDING → 首页永远转圈（见 docs/47）。
        // 之前只看到整体超时，不知道卡在哪一步，这里逐步计时。
        val t0 = android.os.SystemClock.uptimeMillis()
        var tPrev = t0
        fun mark(step: String) {
            val now = android.os.SystemClock.uptimeMillis()
            val cost = now - tPrev
            // 只报告耗时超过 200ms 的步骤，避免刷屏
            if (cost >= 200) {
                log("service 创建耗时 ${component.className.substringAfterLast('.')} $step=${cost}ms（累计 ${now - t0}ms）")
            }
            tPrev = now
        }
        return runCatching {
            val instance = GuestAppRuntime.get(app, hostContext, log)
            instance.refreshLocales(com.tony.opengbox.core.ContainerEngine.get(hostContext))
            com.tony.opengbox.core.engine.client.GuestNetworkSecurity.beforeService(instance.context, log)
            mark("runtime")
            val clazz = instance.loader.loadClass(component.className)
            mark("loadClass")
            val service = instance.componentFactory.service(instance.loader, component.className, intent)
            mark("newInstance")
            val info = findServiceInfo(app, component.className) ?: ServiceInfo().apply {
                packageName = app.packageName
                name = component.className
                applicationInfo = ApplicationInfo().apply {
                    packageName = app.packageName
                    instance.fillApplicationInfo(this)
                }
            }
            info.packageName = app.packageName
            info.name = component.className
            info.applicationInfo?.let { instance.fillApplicationInfo(it) }

            attach(service, instance, info)
            mark("attach")
            // Hilt's component getter does not inject fields. The generated service
            // superclass invokes its members injector during onCreate; pre-filling
            // dependencies here replaces the real graph with an empty RPC registry.
            service.onCreate()
            mark("onCreate")
            // `onCreate` 之后再看一次端点服务的两个字段：
            // `atju.onCreate` 内部会走 Hilt 装配（`bakx.t()` → `bakd.b(service)`），
            // 如果 Hilt 真的注入成功，我们之前手填的值会被覆盖成真实依赖。
            // 这能直接回答"到底是我们注入生效、还是 Hilt 生效、还是都没生效"。
            if (service.javaClass.name.endsWith("BackgroundProcessEndpointService")) {
                runCatching {
                    val a = service.javaClass.getDeclaredField("a").apply { isAccessible = true }
                        .get(service)
                    val b = service.javaClass.getDeclaredField("b").apply { isAccessible = true }
                        .get(service)
                    log(
                        "端点 onCreate 后：a=${a?.javaClass?.simpleName ?: "null"} " +
                            "b=${b?.javaClass?.simpleName ?: "null"}",
                    )
                }.onFailure { log("端点 onCreate 后探测失败：${it.javaClass.simpleName}") }
            }
            Running(instance, service, component).also { r ->
                running[key(component)] = r
                log("service 已创建：${component.flattenToShortString()}")
            }
        }.getOrElse { t ->
            // 真实根因基本都在 cause 链里（反射调用包了一层 InvocationTargetException）。
            // 之前只打 "InvocationTargetException: null"，等于什么都没说。
            log("service 创建失败 ${component.flattenToShortString()}：${t.javaClass.simpleName}: ${t.message}")
            var cause = t.cause
            var depth = 0
            while (cause != null && depth < 4) {
                log("  cause[$depth]: ${cause.javaClass.name}: ${cause.message}")
                cause.stackTrace.take(6).forEachIndexed { i, f -> log("    cause[$depth] 栈[$i] $f") }
                cause = cause.cause
                depth++
            }
            null
        }
    }

    /**
     * 解析目标组件。
     *
     * 显式组件最可靠；只有 action 时退化为**启发式匹配**：
     * 用 action 的末段去比 Service 类名（`…droidguard.service.START` → `…DroidGuardService`），
     * 匹配不到且 APK 里只有一个 Service 才用它。
     *
     * TODO：安装期把「action → service」索引写进登记表（GBox 是在安装期预注册组件的），
     * 这样就能彻底摆脱启发式。
     */
    private fun resolve(intent: Intent, callerPackage: String?, callerInstanceId: Int = 1): ComponentName? {
        val action = intent.action
        val hasAction = !action.isNullOrBlank()

        intent.component?.let { cn ->
            if (engine.registry.find(cn.packageName) != null) {
                // 显式组件**不一定**可信：microG 的 Chimera ServiceProvider 把
                // 所有它不认识的 action 统统指向 `org.microg.gms.DummyService`
                // （空实现，unBind/t() 都返回 null）。Play Store 于是拿到一个
                // 什么都干不了的 binder，报 "Phenotype.API is not available"。
                //
                // 判据：目标是 DummyService 且这条 action 在清单里其实有专门的
                // Service，就以清单为准（action 优先于 component）。
                if (hasAction) {
                    val isPlaceholder = cn.className.endsWith(".DummyService")
                    if (isPlaceholder) {
                        val real = resolveByAction(intent, cn.packageName, callerInstanceId)
                        if (real != null && real.className != cn.className) {
                            log(
                                "service 组件是占位 DummyService，按 action 改判：" +
                                    "$action → ${real.className}",
                            )
                            return real
                        }
                    }
                }
                return cn
            }
        }
        val pkg = intent.`package` ?: callerPackage ?: return null
        // 同包名时落到**调用方所在的实例**（多开互不串台）
        val app = if (pkg == callerPackage) {
            engine.registry.find(pkg, callerInstanceId) ?: engine.registry.find(pkg)
        } else {
            engine.registry.find(pkg)
        } ?: return null
        val services = archiveServices(app) ?: return null
        if (services.isEmpty()) return null

        if (!hasAction) return null

        // 1) 先按**清单里的 intent-filter action** 精确匹配。
        //    这是唯一正确的做法：action 是 `com.google.android.gms.phenotype.service.START`
        //    这种形状，按"最后一段"拆只会得到 `"START"`，去掉 start/bind 后缀后是空串，
        //    于是永远匹配不上（microG 的 PhenotypeService 就死在这里，
        //    Play Store 因此 `Phenotype.API is not available`）。
        archiveServiceFilters(app)?.let { filters ->
            filters[action]?.let { name ->
                if (services.any { it.name == name }) {
                    log("service 按 intent-filter 命中：$action → $name")
                    return ComponentName(app.packageName, name)
                }
            }
            // 宽松一点：APK 里声明的 action 与我们这条只差大小写/前缀时也认
            filters.entries.firstOrNull { (declared, _) ->
                declared.equals(action, ignoreCase = true)
            }?.let { (declared, name) ->
                if (services.any { it.name == name }) {
                    log("service 按 intent-filter（忽略大小写）命中：$declared → $name")
                    return ComponentName(app.packageName, name)
                }
            }
        }

        // 2) 退回按类名猜（历史逻辑，保留兜底）
        val wanted = action.substringAfterLast('.').lowercase()
            .removeSuffix("start").removeSuffix("bind")
            .ifBlank { action.substringBeforeLast('.').substringAfterLast('.').lowercase() }
        val matched = services.firstOrNull { info ->
            val simple = (info.name ?: "").substringAfterLast('.').lowercase()
            wanted.isNotEmpty() && simple.contains(wanted)
        } ?: services.singleOrNull()?.takeIf {
            log("service 按 action 无法匹配，APK 只有 1 个 Service，直接使用：$it.name")
            wanted.isNotEmpty()
        }

        return matched?.name?.let { ComponentName(app.packageName, it) }
    }

    /** 只按 action 解析（不看 intent.component），供"组件是占位 DummyService"时改判。 */
    private fun resolveByAction(intent: Intent, pkg: String, callerInstanceId: Int): ComponentName? {
        val action = intent.action ?: return null
        val app = engine.registry.find(pkg, callerInstanceId) ?: engine.registry.find(pkg)
            ?: run {
                log("按 action 改判失败：容器里没有 $pkg")
                return null
            }
        val services = archiveServices(app) ?: run {
            log("按 action 改判失败：读不到 $pkg 的清单")
            return null
        }
        val filters = archiveServiceFilters(app) ?: run {
            log("按 action 改判失败：$pkg 的清单里没有 intent-filter（services=${services.size}）")
            return null
        }
        val name = filters[action]
            ?: filters.entries.firstOrNull { it.key.equals(action, ignoreCase = true) }?.value
        if (name == null) {
            log(
                "按 action 改判失败：$action 不在清单里" +
                    "（已知 action ${filters.size} 条，例：${filters.keys.take(3)}）",
            )
            return null
        }
        if (services.none { it.name == name }) {
            log("按 action 改判失败：$name 不在 Service 列表里")
            return null
        }
        return ComponentName(app.packageName, name)
    }

    /**
     * action → Service 类名。
     *
     * 关键坑：`PackageManager.getPackageArchiveInfo(apk, GET_SERVICES)` **不解析
     * intent-filter** —— 回来的 `ServiceInfo` 里 `intentFilter` / `intentFilters`
     * 全是 null（实测已知 action 0 条）。所以必须自己解析 APK 里的 AndroidManifest.xml。
     *
     * 用 `AssetManager.addAssetPath` + `XmlResourceParser` 走二进制 XML（平台自带的
     * 解析器支持 AXML 格式，不需要 aapt2）。
     */
    private fun archiveServiceFilters(app: InstalledApp): Map<String, String>? = runCatching {
        // 直接读 APK 里的 AndroidManifest.xml 条目（AXML 原始字节），自己解析。
        // 不走 AssetManager.openXml —— 那是 platform 隐藏 API，且返回的流
        // 不同 ROM 行为不一致。
        val bytes = java.util.zip.ZipFile(app.apkPath).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml") ?: return null
            zip.getInputStream(entry).use { it.readBytes() }
        }
        parseManifestServices(bytes)
    }.getOrElse {
        log("清单 intent-filter 解析失败（${app.packageName}）：${it.javaClass.simpleName}: ${it.message}")
        null
    }

    /**
     * 解析二进制 AXML 清单里的 `<service><intent-filter><action>`。
     *
     * 没有 aapt2 时最稳的做法是找系统自带的 `android.content.res.XmlBlock`：
     * `AssetManager.openXmlBlockAsset(int)` 返回 `XmlBlock`，它内部就是 AXML 解析器。
     * 拿不到就退回"扫字符串池"的近似法（对本用途够用：action 字符串都在池里，
     * 且 service 名与 action 在文件里的相对顺序与清单书写顺序一致）。
     */
    private fun parseManifestServices(b: ByteArray): Map<String, String> {
        val pool = readAxmlStringPool(b)
        if (pool.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        var currentService: String? = null

        fun u16(i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
        fun u32(i: Int) = u16(i) or (u16(i + 2) shl 16)

        var p = 8
        while (p + 8 <= b.size) {
            val type = u16(p)
            val headerSize = u16(p + 2)
            val size = u32(p + 4)
            if (size <= 0 || p + size > b.size) break

            if (type == 0x0102) { // START_TAG
                // ResXMLTree_node: header(8) + lineNumber(4) + comment(4) = 16
                val ext = p + 16
                if (ext + 20 > b.size) break
                val nameIdx = u32(ext + 4)
                val attrStart = u16(ext + 8)
                val attrSize = u16(ext + 10)
                val attrCount = u16(ext + 12)
                val tag = pool.getOrNull(nameIdx) ?: ""
                val attrBase = ext + attrStart
                var attrName: String? = null
                for (i in 0 until attrCount) {
                    val a = attrBase + i * attrSize
                    if (a + 20 > b.size) break
                    val an = pool.getOrNull(u32(a + 4)) ?: continue
                    if (an != "name") continue
                    val raw = u32(a + 8)
                    if (raw != -1) {
                        attrName = pool.getOrNull(raw)
                    } else {
                        // typedValue.data 在偏移 +16 处（size2 + res0 + dataType + data4）
                        val data = u32(a + 16)
                        attrName = pool.getOrNull(data)
                    }
                }
                when (tag) {
                    "service" -> currentService = attrName
                    "action" -> {
                        val svc = currentService
                        if (!svc.isNullOrEmpty() && !attrName.isNullOrEmpty()) {
                            out.putIfAbsent(attrName, svc)
                        }
                    }
                }
            } else if (type == 0x0103) { // END_TAG
                val ext = p + 16
                if (ext + 8 <= b.size) {
                    val nameIdx = u32(ext + 4)
                    if (pool.getOrNull(nameIdx) == "service") currentService = null
                }
            }
            p += size
        }
        if (out.isNotEmpty()) {
            log("清单 intent-filter（AXML 解析）：${out.size} 条")
        }
        return out
    }

    /** 读 AXML 字符串池（StringPool chunk，type=0x0001）。 */
    private fun readAxmlStringPool(b: ByteArray): List<String> {
        val out = ArrayList<String>()
        if (b.size < 8) return out
        fun u16(i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
        fun u32(i: Int) = u16(i) or (u16(i + 2) shl 16)
        var p = 8 // 跳过 ResChunk_header（type+headerSize+size）
        while (p + 8 <= b.size) {
            val type = u16(p)
            val headerSize = u16(p + 2)
            val size = u32(p + 4)
            if (type == 0x0001 && headerSize >= 28) {
                val count = u32(p + 8)
                val flags = u32(p + 16)
                val stringsStart = u32(p + 20)
                val utf8 = (flags and 0x100) != 0
                val base = p + stringsStart
                for (i in 0 until count) {
                    val offPos = p + headerSize + i * 4
                    if (offPos + 4 > b.size) break
                    var q = base + u32(offPos)
                    if (q >= b.size) continue
                    if (utf8) {
                        // utf8 变长：先 1~2 字节字符数，再 1~2 字节字节数
                        var q2 = q
                        fun len8(at: Int): Pair<Int, Int> {
                            val v = b[at].toInt() and 0xFF
                            return if (v and 0x80 != 0) {
                                (((v and 0x7F) shl 8) or (b[at + 1].toInt() and 0xFF)) to 2
                            } else v to 1
                        }
                        val (_, a) = len8(q2); q2 += a
                        val (byteLen, c) = len8(q2); q2 += c
                        if (q2 + byteLen <= b.size) {
                            out.add(String(b, q2, byteLen, Charsets.UTF_8))
                        }
                    } else {
                        var q2 = q
                        var charLen = u16(q2); q2 += 2
                        if (charLen and 0x8000 != 0) {
                            charLen = ((charLen and 0x7FFF) shl 16) or u16(q2); q2 += 2
                        }
                        if (q2 + charLen * 2 <= b.size) {
                            out.add(String(b, q2, charLen * 2, Charsets.UTF_16LE))
                        }
                    }
                }
                break
            }
            if (size <= 0) break
            p += size
        }
        return out
    }

    private fun archiveServices(app: InstalledApp): List<ServiceInfo>? = runCatching {
        GuestApkFiles.packageInfo(hostContext.packageManager, app, PackageManager.GET_SERVICES or PackageManager.GET_META_DATA)
            ?.services?.toList()
    }.getOrNull()

    private fun findServiceInfo(app: InstalledApp, className: String): ServiceInfo? = runCatching {
        val pi = GuestApkFiles.packageInfo(hostContext.packageManager, app, PackageManager.GET_SERVICES or PackageManager.GET_META_DATA)
            ?: return null
        pi.applicationInfo?.apply {
            sourceDir = app.apkPath
            publicSourceDir = app.apkPath
        }
        pi.services?.firstOrNull { it.name == className }
    }.getOrNull()

    /** 反射调用 `Service.attach(Context, ActivityThread, String, IBinder, Application, Object)`。 */
    /**
     * 尽力填充 Service 的 Dagger 注入字段。
     *
     * 做法：遍历它的所有非静态字段，值为 null 且类型是某个接口/类时，
     * 依次尝试
     * 1. 从 guest Application 里找同类型的字段/method 返回值；
     * 2. 直接用 `Service` 自身（很多字段是 Context / Service 类型）；
     * 3. 单例工厂（`Xxx.u()` 这种静态无参方法返回自身）。
     *
     * 填不上的就留着，至少把能填的填上 —— 端点服务的 `atjk` 里
     * `b`（Context）可以由 Service 自身提供，这是最关键的一个。
     */
    /**
     * 针对 `BackgroundProcessEndpointService` 的定向注入。
     *
     * 它的 `onCreate`（反编译原文）：
     *
     * ```
     * invoke-static {}, Lbdii;.u:()Latfn;        // 拿全局 component
     * invoke-virtual {v0}, Latfn;.r:()Lbdii;
     * iget-object v1, this, -> a  (Latjk;)        // gRPC 服务注册器
     * iget-object v2, this, -> b  (Lbawm;)        // 服务集合标记
     * invoke-virtual {v1, v0, v2}, Latjk;.b:(Lbdii;Lbawm;)V
     * ```
     *
     * 两个字段都是 Dagger 注入的，反射 `newInstance()` 之后全是 null，
     * 于是 `atjk.b(...)` 直接 NPE 被吞 → 服务端一个方法都没注册 →
     * 客户端每个请求 `UNIMPLEMENTED: Method not found`，
     * `InstallQueue/Init` 永久 PENDING（docs/51）。
     *
     * 这里手工构造：
     * - `a`（`atjk`）：构造签名 `(Service, ScheduledExecutorService, basv, arif)`。
     *   后两个可以从 Play Store 的 Application 里找同类型；找不到就传 null
     *   （`atjk.b` 里对 `e`（`arif`）会 check-cast 再取 List，所以至少要个空壳）。
     * - `b`（`bawm`）：构造签名 `(Z)`，只是给 `bawk.o()` 存起来的标记，`false` 即可。
     */
    private fun injectEndpointDeps(service: Service, instance: GuestAppInstance): Boolean {
        val cls = service.javaClass
        if (!cls.name.endsWith("BackgroundProcessEndpointService")) return false
        val loader = instance.loader
        var ok = 0

        // b: bawm(boolean) —— 先填，它简单且无副作用
        runCatching {
            val bawmCls = loader.loadClass("bawm")
            val bawm = bawmCls.getDeclaredConstructor(java.lang.Boolean.TYPE).newInstance(false)
            val f = cls.getDeclaredField("b")
            f.isAccessible = true
            f.set(service, bawm)
            ok++
        }.onFailure { log("端点注入 b(bawm) 失败：${it.javaClass.simpleName}: ${it.message?.take(60)}") }

        // a: atjk(Service, ScheduledExecutorService, basv, arif)
        runCatching {
            val atjkCls = loader.loadClass("atjk")
            val ctor = atjkCls.declaredConstructors
                .firstOrNull { it.parameterTypes.size == 4 && it.parameterTypes[0] == Service::class.java }
                ?: return@runCatching
            val executor = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "OpenGBoxGrpc").apply { isDaemon = true }
            }
            // 后两个参数：能在 Application 里找到同类型就用，否则 null
            val app = runCatching { instance.application }.getOrNull()
            // 第 3/4 个参数是 `basv` 和 `arif`。
            //
            // `arif` 尤其关键：`atjk.b()` 的后半段是
            //   iget-object v3, this, Latjk;.e:Larif;
            //   check-cast v3, Larij;
            //   iget-object v3, v3, Larij;.a:Ljava/lang/Object;   // 服务列表
            //   invoke-interface {v3}, Ljava/util/List;.iterator:()
            // 传 null 的话这段直接跳过，**注册循环一条都不跑** ——
            // 这正是注入字段填好了、`binder=true`、但客户端仍然
            // `UNIMPLEMENTED: Method not found` 的原因（docs/52 §5）。
            //
            // `arij` 的构造是 `(Object)`，那个 Object 就是 List。
            // 这里先塞一个**空 List**：能让 `atjk.b()` 把 bawk 那套初始化走完
            // （验证注册路径真的会跑），具体服务由下一步再补。
            val p2 = app?.let { findInApplication(it, ctor.parameterTypes[2]) }
            // `arif`（字段 e）必须是**含 bawx 的列表**，否则 `atjk.b()` 的注册循环
            // 一条都不跑（反编译：`check-cast Larij;` → 取字段 a（List）→ 逐个 `bayf.j(bavp)`）。
            //
            // 实测 Play Store 从 Application 里找到的那个 `arif` 是 **空列表**
            // （`arif(arij).a=0 []`），所以不能优先用它 —— 直接用自己的。
            val fromApp = app?.let { findInApplication(it, ctor.parameterTypes[3]) }
            val appListSize = runCatching {
                val f = fromApp?.javaClass?.getDeclaredField("a") ?: return@runCatching -1
                f.isAccessible = true
                (f.get(fromApp) as? List<*>)?.size ?: -1
            }.getOrDefault(-1)
            val p3 = if (appListSize > 0) {
                fromApp
            } else {
                fakeServiceList(loader, executor)
            }
            val atjk = ctor.newInstance(service, executor, p2, p3)
            val f = cls.getDeclaredField("a")
            f.isAccessible = true
            f.set(service, atjk)
            // `atjk` 还有两个字段不在构造里，`onCreate` 会用到：
            //   f: Lbawl;  —— `bawk.n(bawe, this.f)` 的第二个参数，null 会让 builder 搭不起来
            //   e: Larif;  —— 服务列表容器（已由构造的第 4 个参数填上）
            // 这里补 f：`bawl` 是空壳类（`<init>()V` + 一个 Object 字段），直接构一个。
            runCatching {
                val bawlCls = loader.loadClass("bawl")
                val bawl = bawlCls.getDeclaredConstructor().newInstance()
                val ff = atjkCls.getDeclaredField("f")
                ff.isAccessible = true
                ff.set(atjk, bawl)
                log("端点注入 atjk.f(bawl)：ok")
            }.onFailure {
                log("端点注入 atjk.f(bawl) 失败：${it.javaClass.simpleName}: ${it.message?.take(60)}")
            }
            ok++
            // 把 arif 里的服务列表规模打出来 —— 直接决定会不会注册任何 gRPC 服务。
            // `atjk.b()` 的后半段：`check-cast Larij;` → 取字段 `a`（List）→ 逐个 `bayf.j(bavp)`。
            val listInfo = runCatching {
                val f2 = p3?.javaClass?.getDeclaredField("a")
                if (f2 == null) {
                    "arif(${p3?.javaClass?.simpleName})=null 或无字段 a"
                } else {
                    f2.isAccessible = true
                    val lst = f2.get(p3) as? List<*>
                    "arif(${p3.javaClass.simpleName}).a=${lst?.size ?: "null"}" +
                        (lst?.take(6)?.joinToString(",", " [", "]") { it?.javaClass?.simpleName ?: "null" } ?: "")
                }
            }.getOrElse { "读 arif 失败 ${it.javaClass.simpleName}" }
            log(
                "端点注入 a(atjk)：executor=ok p2=${p2 != null} p3=${p3 != null} $listInfo " +
                    "（${ctor.parameterTypes[2].simpleName}/${ctor.parameterTypes[3].simpleName}）",
            )
        }.onFailure { log("端点注入 a(atjk) 失败：${it.javaClass.simpleName}: ${it.message?.take(80)}") }

        log("端点注入完成：$ok/2")
        return ok == 2
    }

    /**
     * 造一个 `arij(空 List)` 当作 `atjk.e`（服务列表）。
     *
     * 结构（反编译）：
     * ```
     * Larij; : Larif;
     *   字段 a : Ljava/lang/Object;     // List
     *   构造   : (Object)
     * ```
     */
    private fun fakeServiceList(loader: ClassLoader, executor: java.util.concurrent.Executor): Any? =
        runCatching {
            // `bavp`（gRPC 服务注册位）的唯一实现是 `bawx(Executor)`。
            // 它是个**通用分发器**：调用时按 `bavn` 里的服务名从内部
            // ConcurrentHashMap 查 handler（见 docs/56 §5）。
            // 所以列表里放一个 `bawx` 就够了 —— 多个只是多个注册位。
            val bawxCls = loader.loadClass("bawx")
            val bawx = bawxCls.getDeclaredConstructor(
                java.util.concurrent.Executor::class.java,
            ).newInstance(executor)
            val arijCls = loader.loadClass("arij")
            val list = java.util.ArrayList<Any>(1).apply { add(bawx) }
            val arij = arijCls.getDeclaredConstructor(Any::class.java).newInstance(list)
            log("端点注入 arif：列表 1 项（bawx）")
            arij
        }.onFailure {
            log("端点注入 arif：造服务列表失败 ${it.javaClass.simpleName}: ${it.message?.take(60)}")
        }.getOrNull()

    private fun injectServiceDeps(service: Service, instance: GuestAppInstance) {
        val nullFields = service.javaClass.declaredFields.filter { f ->
            !java.lang.reflect.Modifier.isStatic(f.modifiers) &&
                !java.lang.reflect.Modifier.isFinal(f.modifiers) &&
                runCatching { f.isAccessible = true; f.get(service) == null }.getOrDefault(false)
        }
        log(
            "service 依赖注入探针：${service.javaClass.simpleName} " +
                "字段总数=${service.javaClass.declaredFields.size} 待填=${nullFields.size} " +
                "明细=${service.javaClass.declaredFields.joinToString(",") { f ->
                    "${f.name}:${f.type.simpleName}=" +
                        if (java.lang.reflect.Modifier.isStatic(f.modifiers)) "static"
                        else runCatching { f.isAccessible = true; f.get(service) ?: "null" }
                            .getOrElse { "?" }.toString()
                }}",
        )
        if (nullFields.isEmpty()) return
        val app: android.app.Application? = runCatching { instance.application }.getOrNull()
        var filled = 0
        for (f in nullFields) {
            val type: Class<*> = f.type
            val candidate: Any? = if (android.content.Context::class.java.isAssignableFrom(type)) {
                // Context 家族：Service 本身就是
                service
            } else if (android.app.Application::class.java.isAssignableFrom(type)) {
                app
            } else {
                (app as Any?)?.let { findInApplication(it as android.app.Application, type) }
            }
            if (candidate != null && type.isInstance(candidate)) {
                runCatching { f.set(service, candidate) }
                    .onSuccess { filled++ }
            }
        }
        if (filled > 0) {
            log(
                "service 依赖注入：${service.javaClass.simpleName} 填充 $filled/${nullFields.size} 个字段",
            )
        }
    }

    /** 在 Application 对象里找一个 type 的实例（字段或零参方法）。 */
    private fun findInApplication(app: android.app.Application, type: Class<*>): Any? {
        var cls: Class<*>? = app.javaClass
        while (cls != null && cls != android.app.Application::class.java) {
            // 先看字段
            for (f in cls.declaredFields) {
                if (!type.isAssignableFrom(f.type)) continue
                val v = runCatching { f.isAccessible = true; f.get(app) }.getOrNull()
                if (v != null) return v
            }
            cls = cls.superclass
        }
        return null
    }

    private fun attach(service: Service, instance: GuestAppInstance, info: ServiceInfo) {
        val method = Service::class.java.declaredMethods
            .filter { it.name == "attach" && it.parameterTypes.firstOrNull() == Context::class.java }
            .maxByOrNull { it.parameterTypes.size }
            ?: error("找不到 Service.attach")

        val thread = ActivityThreadCompat.current()
        // API 31+ 的 attach 多了一个 IActivityManager 参数：传 null 的话
        // `Service.startForeground()` 里就是 `mActivityManager.setServiceForeground(...)`
        // 直接 NPE（Play Store 登录流程起前台服务时踩到）。
        // 用 ActivityManager.getService() 拿到的就是我们的 AM 代理，前台服务由它接管。
        val activityManager = runCatching {
            android.app.ActivityManager::class.java
                .getDeclaredMethod("getService")
                .apply { isAccessible = true }
                .invoke(null)
        }.getOrNull()

        val args = method.parameterTypes.map { type ->
            when {
                type == Context::class.java -> instance.context
                type.name.endsWith("ActivityThread") -> thread
                type == String::class.java -> info.name
                type == IBinder::class.java -> null
                type == android.app.Application::class.java -> instance.application
                type.name.contains("IActivityManager") -> activityManager
                // API 31+ 的签名最后一个是 `Object activityManager`（不是 IActivityManager！）
                type == Any::class.java || type == java.lang.Object::class.java -> activityManager
                else -> null
            }
        }.toTypedArray()

        log(
            "Service.attach 签名：${method.parameterTypes.joinToString(",") { it.simpleName }} " +
                "activityManager=${activityManager != null}",
        )
        method.isAccessible = true
        try {
            method.invoke(service, *args)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw (e.targetException ?: e)
        }
    }

    @Suppress("unused")
    private fun apkOf(app: InstalledApp): File = File(app.apkPath)
}
