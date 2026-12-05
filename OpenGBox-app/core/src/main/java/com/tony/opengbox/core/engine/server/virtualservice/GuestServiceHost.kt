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
        runCatching { r.service.onUnbind(Intent()) }
        runCatching {
            r.service.onDestroy()
        }.onFailure { log("service onDestroy 异常 ${it.javaClass.simpleName}: ${it.message}") }
        log("service 停止：${r.component.flattenToShortString()}")
    }

    private fun ensureRunning(component: ComponentName, intent: Intent = Intent()): Running? {
        running[key(component)]?.let { return it }
        // 真机上 Service 一定是在**主线程**创建的（ActivityThread.handleCreateService 会
        // post 到主 looper）。我们之前是同步在"调用方所在的线程"里 new + onCreate，
        // 于是 Play Store 的 BackgroundProcessEndpointService 在 `LightweightExecutor #1`
        // 上构造 Handler 时直接抛：
        //   RuntimeException: Can't create handler inside thread ... that has not called Looper.prepare()
        // 服务建不起来 → Cronet 的网络端点永远就绪不了 → 首页一直转圈。
        return if (Looper.myLooper() === Looper.getMainLooper()) {
            ensureRunningOnMain(component, intent)
        } else {
            var result: Running? = null
            var error: Throwable? = null
            val latch = java.util.concurrent.CountDownLatch(1)
            android.os.Handler(Looper.getMainLooper()).post {
                try {
                    result = ensureRunningOnMain(component, intent)
                } catch (t: Throwable) {
                    error = t
                } finally {
                    latch.countDown()
                }
            }
            // 主线程忙时最多等 10 秒（真机上是同步 IPC，这里等价的等待语义）
            val done = runCatching { latch.await(10, java.util.concurrent.TimeUnit.SECONDS) }
                .getOrDefault(false)
            error?.let { log("service 主线程创建异常：${it.javaClass.simpleName}: ${it.message}") }
            if (!done) log("service 主线程创建超时：${component.flattenToShortString()}")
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
        return runCatching {
            val instance = GuestAppRuntime.get(app, hostContext, log)
            val clazz = instance.loader.loadClass(component.className)
            val service = clazz.getDeclaredConstructor().newInstance() as Service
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
            service.onCreate()
            val binder = runCatching { service.onBind(intent) }.getOrNull()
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
        intent.component?.let { cn ->
            if (engine.registry.find(cn.packageName) != null) return cn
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

        val action = intent.action
        if (action.isNullOrBlank()) return null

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

    /** action → Service 类名（来自 APK 清单的 intent-filter）。 */
    private fun archiveServiceFilters(app: InstalledApp): Map<String, String>? = runCatching {
        val pi = hostContext.packageManager
            .getPackageArchiveInfo(app.apkPath, PackageManager.GET_SERVICES) ?: return null
        val map = HashMap<String, String>()
        pi.services?.forEach { info ->
            val name = info.name ?: return@forEach
            intentFiltersOf(info).forEach { filter ->
                runCatching {
                    val it2 = filter.actionsIterator() ?: return@runCatching
                    while (it2.hasNext()) {
                        it2.next()?.let { a -> map.putIfAbsent(a, name) }
                    }
                }
            }
        }
        map
    }.getOrNull()

    /**
     * 读 `ServiceInfo` 上的 intent-filter。
     *
     * `PackageItemInfo.intentFilter`（单 filter）与 `IntentFilter` 的迭代器都是 @hide，
     * 但它们是公开可反射的字段/方法，用来做"清单里这条 action 属于哪个 Service"最准确。
     */
    private fun intentFiltersOf(info: ServiceInfo): List<android.content.IntentFilter> {
        val out = ArrayList<android.content.IntentFilter>(2)
        runCatching {
            var cls: Class<*>? = info.javaClass
            while (cls != null) {
                val f = runCatching { cls.getDeclaredField("intentFilter") }.getOrNull()
                if (f != null) {
                    f.isAccessible = true
                    (f.get(info) as? android.content.IntentFilter)?.let { out.add(it) }
                    break
                }
                cls = cls.superclass
            }
        }
        runCatching {
            val f = info.javaClass.getField("intentFilters")
            @Suppress("UNCHECKED_CAST")
            val arr = f.get(info) as? Array<android.content.IntentFilter>
            arr?.forEach { out.add(it) }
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
