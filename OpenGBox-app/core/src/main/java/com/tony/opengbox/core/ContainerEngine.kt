package com.tony.opengbox.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.annotation.MainThread
import com.tony.opengbox.core.engine.gms.GmsEnvironment
import com.tony.opengbox.core.engine.gms.proxy.IntegrityManager
import com.tony.opengbox.core.installer.ApkInspector
import com.tony.opengbox.core.installer.AppInstaller
import com.tony.opengbox.core.engine.model.GmsStatus
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.proxy.ContainerRuntime
import com.tony.opengbox.core.storage.AppRegistry
import com.tony.opengbox.core.storage.AppSettings
import com.tony.opengbox.core.storage.ContainerPaths
import com.tony.opengbox.core.engine.servicehook.*
import com.tony.opengbox.core.engine.systemservice.*
import com.tony.opengbox.core.engine.server.virtualservice.*
import com.tony.opengbox.core.engine.proxy.*
/**
 * 容器引擎门面：UI 层只跟它打交道。
 *
 * 所有路径都在应用私有目录下（`files/container/users/<id>/…`），不需要任何存储权限。
 */
class ContainerEngine private constructor(context: Context) {

    private val appContext = context.applicationContext

    val paths = ContainerPaths(appContext)
    val guestLocales = com.tony.opengbox.core.storage.GuestLocaleStore(paths.root)
    /**
     * 日志落盘（幂等）。放在引擎初始化里而不是只在 boot provider：
     * 槽位进程（:gN）不跑 ContentProvider，只有走 get() 才能保证它们的日志也能落盘。
     */
    init {
        com.tony.opengbox.core.installer.IsolatedPackageInstaller.initialize(appContext)
        installFileLogging()
    }

    @Volatile
    private var fileLoggingReady = false

    fun installFileLogging() {
        if (fileLoggingReady) return
        synchronized(this) {
            if (fileLoggingReady) return
            runCatching {
                val dir = java.io.File(appContext.filesDir, "diag").apply { mkdirs() }
                val file = java.io.File(dir, "engine.log")
                if (file.exists() && file.length() > 512 * 1024) {
                    file.renameTo(java.io.File(dir, "engine.log.1"))
                }
                val pid = android.os.Process.myPid()
                com.tony.opengbox.core.engine.logger.Logger.sink = { level, message, throwable ->
                    val line = buildString {
                        append(System.currentTimeMillis()).append(' ')
                        append('p').append(pid).append(' ')
                        append(level.name.first()).append(' ')
                        append(message)
                        if (throwable != null) {
                            append(" | ").append(throwable.javaClass.simpleName).append(": ").append(throwable.message)
                        }
                        append('\n')
                    }
                    runCatching { synchronized(this) { file.appendText(line) } }
                }
                fileLoggingReady = true
            }
        }
    }
    val settings = AppSettings(appContext)
    private val registryUser = settings.currentUserId
    val registry = AppRegistry(paths.registryFile(registryUser))
    val inspector = ApkInspector(appContext)
    val installer = AppInstaller(appContext, paths, registry, inspector, registryUser)
    val runtime = ContainerRuntime(appContext)

    /** 容器内的 Service 宿主：Activity 与 Service 共享应用实例。 */
    val services by lazy {
        com.tony.opengbox.core.engine.server.virtualservice.GuestServiceHost(
            hostContext = appContext,
            engine = this,
            log = { com.tony.opengbox.core.engine.logger.Logger.i("service: $it") },
        )
    }
    val gms = GmsEnvironment(appContext)
    val integrity = IntegrityManager(appContext)
    val presets by lazy {
        com.tony.opengbox.core.preset.PresetManager(appContext, installer, registry)
    }

    /** 内置组件（microG）的"首装即就绪"逻辑。 */
    val provisioner by lazy {
        com.tony.opengbox.core.preset.PresetProvisioner(appContext, presets, registry)
    }

    /** 容器内的 microG（内置预置包装进容器后的登记记录）。 */
    fun containerMicroG(): InstalledApp? = runCatching {
        registry.find(com.tony.opengbox.core.preset.PresetCatalog.MICROG_SERVICES.packageName)
    }.getOrNull()

    /**
     * 预置组件不应出现在"应用网格"里（它们不是用户装的 App）：
     * 这里给出需要隐藏的包名集合。
     */
    /** 诊断：经过 AM 代理的方法直方图（top 15）。 */
    fun amHookTopMethods(): String = runCatching { amHookInstance?.topMethods() ?: "" }.getOrDefault("")

    fun presetPackages(): Set<String> = buildSet {
        com.tony.opengbox.core.preset.PresetCatalog.ALL.forEach { add(it.packageName) }
        runCatching { presets.bundledPresets().forEach { add(it.packageName) } }
    }

    /** 真正由内置资产装进来的包（用来在列表里打「内置」标记，**不要**拿来过滤列表）。 */
    fun provisionedPackages(): Set<String> = buildSet {
        addAll(provisioner.provisionedPackages())
        // 兼容旧安装：老版本只记了 tag、没记包名。这时只认"容器里装的正是内置资产那个版本"，
        // 用户自己导入了同包名的其它版本不算内置。
        if (isEmpty()) {
            runCatching {
                presets.bundledPresets().forEach { preset ->
                    val installed = registry.find(preset.packageName) ?: return@forEach
                    if (installed.versionCode == preset.versionCode) add(preset.packageName)
                }
            }
        }
    }
    val accounts by lazy { com.tony.opengbox.core.account.AccountBridge(appContext) }

    /** 容器自己的账号存储：登录成功后 guest 写进来，读路径也由它应答。 */
    val containerAccounts by lazy { com.tony.opengbox.core.account.ContainerAccounts(appContext) }

    @Volatile
    private var accountTapInstalled = false

    /**
     * 账号服务中继，**幂等**，而且必须在 guest 的 Application 创建之前装好。
     *
     * 顺序问题是踩出来的：`AccountManager` 会把 `ServiceManager.getService("account")`
     * 的结果缓存到静态字段里。如果 Play Store 的 `ClassicApplication.onCreate` 先跑、
     * 先取了 AccountManager，我们再把 `ServiceManager.sCache["account"]` 换成 tap，
     * 已经来不及了 —— 之后所有 `getAccountsByType` / `getAuthToken` 都绕过我们，
     * 打到真系统 AccountManager（设备未登录 → 0 个账号 → Play Store 判定未登录）。
     *
     * 所以这条同时挂在 [installObserveTaps]（进程启动、任何 guest 代码之前）和
     * [installFrameworkHooks]（兜底）两处。
     */
    fun installAccountTapOnce(): com.tony.opengbox.core.account.AccountServiceInjector.Result {
        if (accountTapInstalled) {
            return com.tony.opengbox.core.account.AccountServiceInjector.Result(true, "已安装（跳过）")
        }
        val result = runCatching {
            com.tony.opengbox.core.account.AccountServiceInjector(
                accountsProvider = {
                    accounts.accounts().map { android.accounts.Account(it.name, it.type) }
                },
                store = containerAccounts,
                context = appContext,
                // 没有这条日志，账号中继就是黑盒：Play Store 到底问了哪个方法、
                // token 类型是什么、有没有回调，全都看不见（之前就是默认 no-op）。
                log = { com.tony.opengbox.core.engine.logger.Logger.i("account: $it") },
            ).install()
        }.getOrElse {
            com.tony.opengbox.core.account.AccountServiceInjector.Result(
                installed = false,
                note = "${it.javaClass.simpleName}: ${it.message}",
            )
        }
        if (result.installed) accountTapInstalled = true
        return result
    }

    /** 进程独占分配表（尽量让每个 guest 实例独占一个 `:gN`）。 */
    val processSlots by lazy { com.tony.opengbox.core.engine.proxy.ProcessSlotStore(appContext) }

    private val hostScanner = com.tony.opengbox.core.installer.HostAppScanner(appContext)
    private val profileStore by lazy {
        com.tony.opengbox.core.storage.DeviceProfileStore(
            java.io.File(paths.userDir(settings.currentUserId), "profile.json")
        )
    }
    private val gmsProfileStore by lazy {
        com.tony.opengbox.core.engine.gms.compat.GmsProfileStore(
            java.io.File(paths.userDir(settings.currentUserId), "gms-profile.json")
        )
    }

    /** GMS 应答策略（版本号 / FLAG_SYSTEM / 模块）。 */
    fun gmsProfile(): com.tony.opengbox.core.engine.model.GmsProfile = gmsProfileStore.load()

    fun saveGmsProfile(profile: com.tony.opengbox.core.engine.model.GmsProfile) = gmsProfileStore.save(profile)

    /** Guest package queries follow this user's atomic registry updates. */
    fun gmsPackageState(): com.tony.opengbox.core.engine.gms.compat.GmsPackageState =
        com.tony.opengbox.core.engine.gms.compat.GmsPackageState(
            containerApps = registry.list(),
            profile = gmsProfile(),
            registry = registry,
            guestLocales = guestLocales,
            displayResources = appContext.resources,
        )

    /** 当前容器的设备信息模板（默认 = 本机真实值）。 */
    fun deviceProfile(): com.tony.opengbox.core.engine.model.DeviceProfile = profileStore.load()

    /**
     * 位置 / 运营商伪造配置。
     *
     * 坐标与运营商暂不跟"设备模板"绑定（模板只覆盖 Build 字段），先用内置默认值；
     * 将来模板化时把 [com.tony.opengbox.core.engine.model.DeviceProfile] 扩成带 SIM 信息即可。
     */
    fun spoofConfig(): com.tony.opengbox.core.engine.spoof.SpoofConfig =
        com.tony.opengbox.core.engine.spoof.SpoofConfig(
            fakeLocation = settings.spoofLocation,
            fakeTelephony = settings.spoofTelephony,
            fakeWifi = settings.spoofWifi,
            fakeStorage = settings.spoofStorage,
            fakeConnectivity = settings.spoofConnectivity,
            fakeClipboard = settings.spoofClipboard,
            fakeBluetooth = settings.spoofBluetooth,
            fakeShortcut = settings.spoofShortcut,
            latitude = settings.spoofLatitude.toDouble(),
            longitude = settings.spoofLongitude.toDouble(),
        )

    fun saveDeviceProfile(profile: com.tony.opengbox.core.engine.model.DeviceProfile) = profileStore.save(profile)

    fun apps(): List<InstalledApp> =
        registry.list().sortedBy { it.label.lowercase() }

    /** 宿主已安装、但还没进容器库的应用（"可克隆"列表）。 */
    fun importableHostApps(): List<com.tony.opengbox.core.installer.HostApp> {
        val installed = registry.list().map { it.packageName }.toSet()
        return hostScanner.scan(excludePackages = installed)
    }

    /**
     * GMS 状态：**容器内的 microG 优先**。
     *
     * 容器里跑应用时，guest 看到的是容器自己应答的 GMS，而不是宿主系统上的那份；
     * 所以只要容器里装好了内置 microG，就应该报告"已就绪"。
     */
    fun gmsStatus(): GmsStatus {
        containerMicroG()?.let { app ->
            return GmsStatus(
                kind = GmsStatus.Kind.CONTAINER,
                versionName = app.versionName,
                versionCode = app.versionCode,
                label = "microG（容器内）",
            )
        }
        return gms.detect()
    }

    // ---------------------------------------------------------------- 框架 Hook

    @Volatile
    private var amHookResult: com.tony.opengbox.core.engine.systemservice.AmHook.Result? = null

    @Volatile
    private var amHookInstance: com.tony.opengbox.core.engine.systemservice.AmHook? = null
    private var jobSchedulerResult: com.tony.opengbox.core.engine.systemservice.JobSchedulerBridge.Result? = null

    @Volatile
    private var accountInjectResult: com.tony.opengbox.core.account.AccountServiceInjector.Result? = null

    @Volatile
    private var notificationResult: com.tony.opengbox.core.engine.systemservice.NotificationBridge.Result? = null

    /** 通知桥实例（前台服务通知也从这里重发）。 */
    @Volatile
    private var notificationBridge: com.tony.opengbox.core.engine.systemservice.NotificationBridge? = null

    @Volatile
    private var hostingResult: com.tony.opengbox.core.engine.application.ActivityThreadHook.Result? = null

    @Volatile
    private var serviceTapResult: com.tony.opengbox.core.engine.systemservice.SystemServiceTapInstaller.Result? = null

    internal fun guestDestination(
        pkg: String,
        owner: com.tony.opengbox.core.engine.model.InstalledApp?,
        caller: String? = null,
    ): com.tony.opengbox.core.engine.systemservice.PendingIntentRoute.Target? {
        val installed = if (owner?.packageName == pkg) registry.find(pkg, owner.instanceId) else registry.find(pkg)
        val app = installed?.takeIf { it.userId == registryUser && (owner == null || it.userId == owner.userId) }
            ?: return null
        val index = processSlots.assignExclusive(
            app.processKey, com.tony.opengbox.core.engine.proxy.SlotProcesses.indexForInstance(app.instanceId),
        ) ?: return null
        return com.tony.opengbox.core.engine.systemservice.PendingIntentRoute.Target(
            pkg, app.instanceId, app.userId, index, owner?.instanceKey ?: caller ?: appContext.packageName,
            installation = app.installationId, creatorInstallation = owner?.installationId,
        )
    }

    /**
     * 安装框架 Hook（幂等）。
     *
     * 1. **AM/ATMS 代理**：guest `Activity.startActivity()` 能被接管的**唯一**挂点
     *    （那条路径走 `Instrumentation.execStartActivity`，隐藏 API，不可覆写）；
     * 2. **账号服务注入**：把 `account` 服务换成 [com.tony.opengbox.core.engine.servicehook.BinderTap]，
     *    让 guest 的 `AccountManager.getAccountsByType("com.google")` 能看到账号。
     */
    @Synchronized
    fun installFrameworkHooks(): com.tony.opengbox.core.engine.systemservice.AmHook.Result {
        amHookResult?.let { return it }

        // 组件桩接线（幂等）：桩被系统拉起后能落到容器里的 guest 组件
        if (com.tony.opengbox.core.engine.proxy.StubDispatch.handler == null) {
            com.tony.opengbox.core.engine.proxy.StubDispatch.handler =
                com.tony.opengbox.core.engine.proxy.StubHandler(this, appContext)
            com.tony.opengbox.core.engine.logger.Logger.i("stub dispatch: 已接线（Service 桩 → 容器 Service 宿主）")
        }
        val hook = com.tony.opengbox.core.engine.systemservice.AmHook(
            hostPackage = appContext.packageName,
            containerPackages = { runCatching { registry.list().map { it.packageName }.toSet() }.getOrDefault(emptySet()) },
            pendingTarget = { pkg, caller ->
                guestDestination(pkg, com.tony.opengbox.core.engine.client.GuestAppRuntime.processApp, caller)
            },
            shareContext = appContext,
            activityPackages = {
                val runtime = com.tony.opengbox.core.engine.client.GuestAppRuntime
                val owner = runtime.processApp
                owner?.let { runtime.peek(it.processKey)?.packageManager }
                    ?: com.tony.opengbox.core.engine.gms.compat.GuestPackageManager(
                        appContext.packageManager,
                        gmsPackageState().let { if (owner == null) it else it.forCaller(owner) },
                    )
            },
            hostingEnabled = { runCatching { settings.activityThreadHosting }.getOrDefault(false) },
            log = { com.tony.opengbox.core.engine.logger.Logger.i("hook: $it") },
            // 前台服务 / stopSelf：guest 的 Service 没有系统 token，AM/ATMS 代理由此改投容器
            servicesProvider = { services },
            // Resolve the exact provider, including a separately declared process.
            externalProvider = { authority ->
                com.tony.opengbox.core.engine.server.virtualservice.CrossAppProviderBootstrap
                    .acquire(authority, appContext) {
                        com.tony.opengbox.core.engine.logger.Logger.i("provider: $it")
                    }
            },
            // 系统 settings 的容器替身：guest 写 Settings.Global/Secure 时如果走系统的
            // SettingsProvider，会带宿主真实 uid 被 WRITE_SECURE_SETTINGS 拒掉
            // （Play Store 每轮启动约 60 秒后撞上，然后彻底静默不再发请求）。
            // 这里返回我们自己合成的 holder，让写入在容器内成功。
            settingsHolder = {
                com.tony.opengbox.core.engine.server.virtualservice.ContainerSettingsProvider
                    .holder(appContext)
            },
        )
        val result = hook.install()
        com.tony.opengbox.core.engine.logger.Logger.i("framework hook installed=${result.installed} target=${result.target} note=${result.note}",
        )
        amHookResult = result
        amHookInstance = hook

        accountInjectResult = installAccountTapOnce()
        com.tony.opengbox.core.engine.logger.Logger.i("account inject: $accountInjectResult")

        notificationResult = runCatching {
            val bridge = com.tony.opengbox.core.engine.systemservice.NotificationBridge(
                context = appContext,
                log = { com.tony.opengbox.core.engine.logger.Logger.i("notify: $it") },
            )
            notificationBridge = bridge
            bridge.install()
        }.getOrElse {
            com.tony.opengbox.core.engine.systemservice.NotificationBridge.Result(false, "${it.javaClass.simpleName}: ${it.message}")
        }
        com.tony.opengbox.core.engine.logger.Logger.i("notification bridge: $notificationResult")

        // 前台服务通知：`Service.startForeground` 走 AMS（没 token 会崩），
        // AmHook 把 Notification 对象递过来，这里换成宿主的渠道重发。
        services.foregroundNotifier = { pkg, id, notification ->
            val bridge = notificationBridge
            if (bridge != null) {
                if (notification != null) bridge.postForeground(pkg, id, notification)
                else bridge.cancelForeground(pkg, id)
            }
        }

        // Submit real host jobs through the component proxy; never acknowledge
        // guest jobs without executing them.
        jobSchedulerResult = runCatching {
            com.tony.opengbox.core.engine.systemservice.VirtualJobScheduler.install(appContext)
            com.tony.opengbox.core.engine.systemservice.JobSchedulerBridge.Result(true, "真实任务组件代理已安装")
        }.getOrElse {
            com.tony.opengbox.core.engine.systemservice.JobSchedulerBridge.Result(
                false, "${it.javaClass.simpleName}: ${it.message}",
            )
        }
        com.tony.opengbox.core.engine.logger.Logger.i("job scheduler bridge: $jobSchedulerResult")

        // 系统服务观察层（GBox p000 的服务名清单里，尚未语义化的部分先挂观察）
        installObserveTaps()

        // ActivityThread 托管（默认关闭，见 AppSettings.activityThreadHosting）
        if (settings.activityThreadHosting) {
            hostingResult = com.tony.opengbox.core.engine.application.ActivityThreadHook.install(appContext)
            com.tony.opengbox.core.engine.logger.Logger.i("activityThreadHosting: ${hostingResult?.note}")
        }

        return result
    }

    /**
     * 只安装系统服务观察层（零语义风险）。进程启动时由 [com.tony.opengbox.core.engine.proxy.ContainerBootProvider]
     * 调用，对应 GBox 由 SDK Provider 自动初始化的方式。
     */
    fun installObserveTaps(): com.tony.opengbox.core.engine.systemservice.SystemServiceTapInstaller.Result {
        // 账号中继要抢在 guest 的 Application.onCreate 之前（见 installAccountTapOnce 的注释）
        runCatching { installAccountTapOnce() }
            .onFailure { com.tony.opengbox.core.engine.logger.Logger.w("account inject(early) 失败：${it.javaClass.simpleName}") }

        // 位置 / 运营商伪造必须赶在任何 guest 代码取系统服务之前：
        // 管理器在**构造时**就抓住服务 Binder，晚一步就会出现"接管了但仍是真实值"。
        runCatching {
            val notes = com.tony.opengbox.core.engine.spoof.SpoofRuntime.install(appContext) {
                com.tony.opengbox.core.engine.logger.Logger.i("spoof: $it")
            }
            if (notes.isNotEmpty()) {
                com.tony.opengbox.core.engine.logger.Logger.i("位置/运营商伪造：" + notes.joinToString("；"))
            }
        }.onFailure {
            com.tony.opengbox.core.engine.logger.Logger.w("位置/运营商伪造安装失败：${it.javaClass.simpleName}: ${it.message}")
        }

        val result = runCatching {
            com.tony.opengbox.core.engine.systemservice.SystemServiceTapInstaller(
                appContext,
                log = { com.tony.opengbox.core.engine.logger.Logger.i("tap: $it") },
            ).install()
        }.getOrElse {
            com.tony.opengbox.core.engine.systemservice.SystemServiceTapInstaller.Result(
                note = "安装失败：${it.javaClass.simpleName}: ${it.message}",
            )
        }
        serviceTapResult = result
        com.tony.opengbox.core.engine.logger.Logger.i("system taps: ${result.note}")
        return result
    }
    fun frameworkHookStatus(): com.tony.opengbox.core.engine.systemservice.AmHook.Result? = amHookResult

    fun accountHookStatus(): com.tony.opengbox.core.account.AccountServiceInjector.Result? = accountInjectResult

    fun serviceTapStatus(): com.tony.opengbox.core.engine.systemservice.SystemServiceTapInstaller.Result? =
        serviceTapResult

    fun notificationHookStatus(): com.tony.opengbox.core.engine.systemservice.NotificationBridge.Result? =
        notificationResult

    fun jobSchedulerStatus(): com.tony.opengbox.core.engine.systemservice.JobSchedulerBridge.Result? =
        jobSchedulerResult

    /** 调试用：按 guest 渠道发一条通知（验证渠道映射/重建）。 */
    fun debugPostNotification(pkg: String, channelId: String, title: String): Boolean =
        runCatching {
            notificationBridge?.debugPost(pkg, channelId, title)
            true
        }.getOrDefault(false)

    /** PendingIntent → 组件类型分流（Service / Receiver 走后台，Activity 交回调用方）。 */
    private val intentDispatcher by lazy {
        com.tony.opengbox.core.engine.systemservice.ContainerIntentDispatcher(
            hostContext = appContext,
            services = { services },
            log = { com.tony.opengbox.core.engine.logger.Logger.i("intent: $it") },
        )
    }

    /**
     * 处理"已改写成容器页"的 PendingIntent：能后台执行就不打开界面。
     *
     * @return true 表示已在容器内处理完（调用方直接结束，不用开页面）
     */
    fun dispatchPendingIntent(
        pkg: String,
        originalIntentUri: String?,
        componentHint: String?,
        host: Context,
    ): Boolean {
        val app = runCatching { registry.find(pkg) }.getOrNull() ?: return false
        val intent = runCatching {
            originalIntentUri?.let {
                Intent.parseUri(it, Intent.URI_INTENT_SCHEME)
            }
        }.getOrNull() ?: runCatching {
            componentHint?.let { Intent().setComponent(ComponentName(pkg, it)) }
        }.getOrNull() ?: return false

        val instance = runCatching {
            com.tony.opengbox.core.engine.client.GuestAppRuntime.get(app, host) {
                com.tony.opengbox.core.engine.logger.Logger.i("intent: $it")
            }
        }.getOrNull() ?: return false

        val result = runCatching {
            intentDispatcher.dispatch(app, intent, instance.context.receivers)
        }.getOrNull() ?: return false

        com.tony.opengbox.core.engine.logger.Logger.i(
            "PendingIntent 分流：${result.kind} handled=${result.handled}（${result.detail}）",
        )
        return result.handled
    }

    /**
     * 推送通道可用性（GBox 的 `:pushservice` = 华为推送/保活）。
     *
     * 这里只做"能不能接"的判定，不假装能推：缺 HMS Core 或 AGC 配置都会如实说明。
     */
    fun pushStatus(): com.tony.opengbox.core.engine.extension.push.HmsAvailability.Status =
        com.tony.opengbox.core.engine.extension.push.HmsAvailability.check(
            packageInstalled = { pkg ->
                runCatching {
                    appContext.packageManager.getPackageInfo(pkg, 0)
                    true
                }.getOrDefault(false)
            },
            assetExists = {
                runCatching {
                    appContext.assets.open(com.tony.opengbox.core.engine.extension.push.HmsAvailability.AGC_ASSET).close()
                    true
                }.getOrDefault(false)
            },
        )

    /** 容器占用空间（APK + 图标）。 */
    fun usedBytes(): Long = runCatching {
        paths.appsDir(settings.currentUserId).walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }.getOrDefault(0L)

    /** 容器异常被容忍后调用，用于让当前容器页重新绘制（否则宿主首帧可能永远不提交）。 */
    @get:Synchronized
    @set:Synchronized
    var recoveryHook: (() -> Unit)? = null

    companion object {
        @Volatile
        private var instance: ContainerEngine? = null

        fun get(context: Context): ContainerEngine =
            instance ?: synchronized(this) {
                instance ?: ContainerEngine(context).also { instance = it }
            }
    }

    // ---- 诊断快照（R20）：把散在各处的状态拼成一段可复制文本 ----

    fun diagnosticsSnapshot(): String {
        val tap = serviceTapStatus()
        val states = runCatching {
            services.serviceStates().map { "${it.key} ${it.state} conn=${it.connections} started=${it.started}" }
        }.getOrDefault(emptyList())
        return com.tony.opengbox.core.engine.utils.EngineDiagnostics.snapshot(
            com.tony.opengbox.core.engine.utils.EngineDiagnostics.Sections(
                hookCoverage = com.tony.opengbox.core.engine.systemservice.SystemServiceHooks.summary(),
                observeTargets = com.tony.opengbox.core.engine.systemservice.SystemServiceHooks.observeTargets(),
                installedTargets = tap?.installed ?: emptyList(),
                failedTargets = tap?.failed ?: emptyList(),
                serviceStates = states,
                activityThreadHosting =
                    com.tony.opengbox.core.engine.application.ActivityThreadHook.isInstalled(),
            ),
        )
    }

    fun diagnosticsBrief(): String = com.tony.opengbox.core.engine.utils.EngineDiagnostics.brief(
        com.tony.opengbox.core.engine.utils.EngineDiagnostics.Sections(
            hookCoverage = com.tony.opengbox.core.engine.systemservice.SystemServiceHooks.summary(),
            observeTargets = com.tony.opengbox.core.engine.systemservice.SystemServiceHooks.observeTargets(),
            installedTargets = serviceTapStatus()?.installed ?: emptyList(),
            activityThreadHosting =
                com.tony.opengbox.core.engine.application.ActivityThreadHook.isInstalled(),
        ),
    )
}
