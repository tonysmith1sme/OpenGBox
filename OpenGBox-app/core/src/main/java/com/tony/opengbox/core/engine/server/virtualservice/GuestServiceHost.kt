package com.tony.opengbox.core.engine.server.virtualservice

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
        var connections: Int = 0,
        var binder: IBinder? = null,
        var started: Boolean = false,
    )

    private val main = Handler(Looper.getMainLooper())
    private val running = HashMap<String, Running>()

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
    private val connectionOf = HashMap<ServiceConnection, String>()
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
    @Synchronized
    fun bind(intent: Intent, conn: ServiceConnection?, callerPackage: String, callerInstanceId: Int = 1): Boolean {
        val resolved = resolve(intent, callerPackage, callerInstanceId) ?: return false
        val r = ensureRunning(resolved, intent) ?: return false
        r.connections++
        registry.onBind(r.instance.app.instanceKey, r.component.className)
        conn?.let { connectionOf[it] = key(r.component) }
        val binder = r.binder
        log("service bind: ${r.component.flattenToShortString()} binder=${binder != null}")
        if (conn != null) {
            main.post { runCatching { conn.onServiceConnected(r.component, binder) } }
        }
        return true
    }

    @Synchronized
    fun unbind(conn: ServiceConnection?): Boolean {
        if (conn == null) return false
        val k = connectionOf.remove(conn) ?: return false
        val r = running[k] ?: return false
        r.connections = (r.connections - 1).coerceAtLeast(0)
        if (r.connections == 0 && !r.started) {
            stopInstance(r)
        }
        return true
    }

    // ---------------------------------------------------------------- start/stop

    @Synchronized
    fun start(intent: Intent, callerPackage: String, callerInstanceId: Int = 1): ComponentName? {
        val resolved = resolve(intent, callerPackage, callerInstanceId) ?: return null
        val r = ensureRunning(resolved, intent) ?: return null
        r.started = true
        registry.onStart(r.instance.app.instanceKey, r.component.className)
        val startId = nextStartId++
        runCatching {
            r.service.onStartCommand(intent, 0, startId)
        }.onFailure { log("service onStartCommand 异常 ${it.javaClass.simpleName}: ${it.message}") }
        log("service start: ${r.component.flattenToShortString()} startId=$startId")
        return r.component
    }

    @Synchronized
    fun stop(intent: Intent): Boolean {
        val resolved = resolve(intent, null) ?: return false
        val r = running[key(resolved)] ?: return false
        r.started = false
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
        log("service stopSelf: ${cn.flattenToShortString()} startId=$startId")
        r.started = false
        if (r.connections == 0) stopInstance(r)
        return true
    }

    /** 启动方式（`startForegroundService` 必须比 `startService` 更早给出前台通知才不算违规）。 */
    @Synchronized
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
    @Synchronized
    fun bindAndGet(intent: Intent, callerPackage: String): IBinder? {
        val resolved = resolve(intent, callerPackage, callerInstanceId = 1) ?: run {
            log("crossproc: 无法解析目标（caller=$callerPackage action=${intent.action}）")
            return null
        }
        val r = ensureRunning(resolved, intent) ?: return null
        r.connections++
        log("crossproc: 已提供给 ${intent.`package` ?: callerPackage} → ${r.component.flattenToShortString()}")
        return r.binder
    }

    /** 跨进程解绑：按组件名减引用。 */
    @Synchronized
    fun unbindComponent(packageName: String, className: String?): Boolean {
        val component = className?.let { ComponentName(packageName, it) }
            ?: running.keys.firstOrNull { it.startsWith("$packageName/") }
                ?.let { key -> key.split('/').let { ComponentName(it[0], it[1]) } }
            ?: return false
        val r = running[key(component)] ?: return false
        r.connections = (r.connections - 1).coerceAtLeast(0)
        registry.onUnbind(r.instance.app.instanceKey, r.component.className)
        if (r.connections == 0 && !r.started) stopInstance(r)
        return true
    }

    /** 跨进程 startService：只起不回调。 */
    @Synchronized
    fun startAndForget(intent: Intent, callerPackage: String): Boolean {
        val resolved = resolve(intent, callerPackage, callerInstanceId = 1) ?: return false
        val r = ensureRunning(resolved, intent) ?: return false
        r.started = true
        registry.onStart(r.instance.app.instanceKey, r.component.className)
        val startId = nextStartId++
        runCatching { r.service.onStartCommand(intent, 0, startId) }
            .onFailure { log("service onStartCommand 异常 ${it.javaClass.simpleName}: ${it.message}") }
        return true
    }

    // ---------------------------------------------------------------- 内部

    private fun key(cn: ComponentName): String = "${cn.packageName}/${cn.className}"

    private fun stopInstance(r: Running) {
        running.remove(key(r.component))
        // 前台通知必须一起撤掉，否则服务已销毁、通知栏还常驻（"划不掉的通知"）
        foregroundIds.remove(key(r.component))?.let { id ->
            runCatching { foregroundNotifier?.invoke(r.component.packageName, id, null) }
        }
        runCatching { registry.onStop(r.instance.app.instanceKey, r.component.className) }
        // 非主线程创建的 Service，其 onDestroy 里的 Lifecycle 调用必须在主线程跑
        // （实测异常：Method handleLifecycleEvent must be called on the main thread）。
        val destroy = {
            runCatching { r.service.onUnbind(Intent()) }
            runCatching {
                r.service.onDestroy()
            }.onFailure { log("service onDestroy 异常 ${it.javaClass.simpleName}: ${it.message}") }
        }
        if (lifecycleAffinity.remove(key(r.component)) == true &&
            Looper.myLooper() !== Looper.getMainLooper()
        ) {
            // 同步排到主线程并等它跑完（停服务通常不需要立刻返回，但顺序要对）
            val latch = java.util.concurrent.CountDownLatch(1)
            android.os.Handler(Looper.getMainLooper()).post {
                try {
                    destroy()
                } finally {
                    latch.countDown()
                }
            }
            runCatching { latch.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        } else {
            destroy()
        }
        log("service 停止：${r.component.flattenToShortString()}")
    }

    private fun ensureRunning(component: ComponentName, intent: Intent = Intent()): Running? {
        running[key(component)]?.let { return it }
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
        return if (USE_DEDICATED_SERVICE_THREAD) {
            ensureRunningOnServiceThread(component, intent)
        } else if (Looper.myLooper() == null) {
            // **当前线程没有 Looper，就地 prepare 一个。**
            //
            // 这一条解掉了最硬的阻塞：端点服务的构造函数链路
            // `atju → hix → rlr` 里会 `new Handler()`，没有 Looper 直接抛
            //   RuntimeException: Can't create handler inside thread
            //   Thread[AsyncTask #2,5,main] that has not called Looper.prepare()
            // 而 `bindService` 恰好是 Play Store 在 `AsyncTask #2` 上调的
            // （它以为 AMS 会转到主线程创建）。
            //
            // `Looper.prepare()` 给当前线程装上消息队列，Handler 就能建了。
            // 装上之后**不进入 loop()** —— 我们不需要它分发消息，只要满足构造要求。
            // 注意：一个线程只能 prepare 一次，所以这里 try 一下即可；
            // 之后这个线程上的其他调用会复用同一个 Looper。
            runCatching {
                Looper.prepare()
                log("service 创建线程补 Looper：${Thread.currentThread().name}")
            }
            ensureRunningOnMain(component, intent)
        } else {
            ensureRunningOnMain(component, intent)
        }
    }

    /** 见 [ensureRunning] 里的说明。默认 false（主线程路径更稳）。 */
    private val USE_DEDICATED_SERVICE_THREAD = false

    /**
     * 一条专供 guest Service 创建/回调的 Looper 线程。
     *
     * 为什么不用主线程：主线程消息队列会被 guest 自己 `removeCallbacksAndMessages` 清掉，
     * 投进去的创建任务经常永远不跑（R23/R24 实测）。
     *
     * 为什么不能随便挑一个线程：Service 的构造函数与 `onCreate` 里会
     * `new Handler()`（要求有 Looper），也会碰 `Lifecycle`（要求"主线程"）。
     * 一个稳定的 Looper 线程同时满足这两点。
     */
    init {
        // 观测主线程消息队列是否被 guest 清空（docs/50 §6）。
        // 只观测、不改行为 —— 确认"是谁在清"之后再决定怎么豁免。
        runCatching {
            com.tony.opengbox.core.engine.systemservice.MessageQueueWatcher.start(log)
        }
    }

    private val serviceLooper: android.os.Handler by lazy {
        val latch = java.util.concurrent.CountDownLatch(1)
        var handler: android.os.Handler? = null
        val t = Thread({
            android.os.Looper.prepare()
            handler = android.os.Handler(android.os.Looper.myLooper()!!)
            latch.countDown()
            android.os.Looper.loop()
        }, "OpenGBoxSvc")
        t.isDaemon = true
        t.start()
        runCatching { latch.await(3, java.util.concurrent.TimeUnit.SECONDS) }
        handler ?: android.os.Handler(android.os.Looper.getMainLooper())
    }

    /**
     * 在专用服务线程上创建（等同真机 AMS 的同步语义：等它跑完再返回）。
     */
    private fun ensureRunningOnServiceThread(component: ComponentName, intent: Intent): Running? {
        val handler = serviceLooper
        // 已经在这个线程上（Service 内部再次 bind 同一个/别的服务）→ 直接建，别死等自己
        if (android.os.Looper.myLooper() === handler.looper) {
            return ensureRunningOnMain(component, intent)
        }
        var result: Running? = null
        var error: Throwable? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        val postedAt = android.os.SystemClock.uptimeMillis()
        val posted = handler.post {
            val ranAt = android.os.SystemClock.uptimeMillis()
            log(
                "service 开始创建：${component.className.substringAfterLast('.')} " +
                    "排队等待=${ranAt - postedAt}ms thread=OpenGBoxSvc",
            )
            try {
                result = ensureRunningOnMain(component, intent)
            } catch (t: Throwable) {
                error = t
            } finally {
                latch.countDown()
            }
        }
        if (!posted) {
            // 服务线程死了（不该发生）→ 退回当前线程直接建
            return runCatching { ensureRunningOnMain(component, intent) }.getOrNull()
        }
        // 线性等待：NodeListExecutor 里是同步语义，这里也一样。
        // 15 秒足够（实测这些服务建完都在 1 秒内）。
        val done = runCatching { latch.await(15, java.util.concurrent.TimeUnit.SECONDS) }
            .getOrDefault(false)
        if (!done) {
            log("service 创建超时（15s）：${component.flattenToShortString()}")
        }
        error?.let {
            log(
                "service 创建异常 ${component.className.substringAfterLast('.')}：" +
                    "${it.javaClass.simpleName}: ${it.message?.take(100)}",
            )
        }
        return result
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
    private fun ensureRunningOnMain(component: ComponentName, intent: Intent): Running? {
        running[key(component)]?.let { return it }
        val app = engine.registry.find(component.packageName) ?: run {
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
            mark("runtime")
            val clazz = instance.loader.loadClass(component.className)
            mark("loadClass")
            val service = clazz.getDeclaredConstructor().newInstance() as Service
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
            // Play Store 的 Service 大量使用 Dagger 字段注入（`@Inject` 字段）。
            // 我们用反射 newInstance() 拿到的实例，这些字段全是 null，
            // 于是 onCreate 里的注册逻辑静默失效 —— 典型表现是
            // BackgroundProcessEndpointService 的 onBind 返回了一个
            // "没有任何 gRPC 服务" 的 binder，客户端每个请求都 UNIMPLEMENTED：
            //   UNIMPLEMENTED: Method not found: .../DownloadService/GetDownloads
            //   InstallQueue/Init 永久 PENDING
            // 这里尝试从 guest 的 Application 里把可用的依赖填进去。
            runCatching { injectServiceDeps(service, instance) }
                .onFailure { log("service 依赖注入：${it.javaClass.simpleName}: ${it.message?.take(80)}") }
            service.onCreate()
            mark("onCreate")
            val binder = runCatching { service.onBind(intent) }.getOrNull()
            mark("onBind")
            Running(instance, service, component, binder = binder).also { r ->
                running[key(component)] = r
                log("service 已创建：${component.flattenToShortString()} binder=${binder != null}")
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
        hostContext.packageManager
            .getPackageArchiveInfo(app.apkPath, PackageManager.GET_SERVICES)
            ?.services?.toList()
    }.getOrNull()

    private fun findServiceInfo(app: InstalledApp, className: String): ServiceInfo? = runCatching {
        val pi = hostContext.packageManager.getPackageArchiveInfo(app.apkPath, PackageManager.GET_SERVICES)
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
