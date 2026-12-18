package com.tony.opengbox.core.engine.server.virtualservice

import com.tony.opengbox.core.engine.client.GuestApkFiles
import android.content.Context
import android.content.ComponentName
import android.content.pm.PackageManager
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import android.content.pm.ProviderInfo
import com.tony.opengbox.core.engine.client.GuestAppRuntime
import com.tony.opengbox.core.engine.client.GuestLoader
import com.tony.opengbox.core.engine.context.GuestContext
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.client.GuestStorage
import java.io.File

/**
 * **跨应用 ContentProvider 的按需引导**。
 *
 * 真机现场（Play Store 40.0.13 在容器里）：
 * ```
 * cause: SecurityException: Failed to find provider com.google.android.gsf.gservices
 *        for user 0; expected to find a valid ContentProvider for this authority
 * ```
 * Play Store 的 `Application.onCreate` 要读 GServices 配置，而这个 authority 是
 * **microG**（`org.microg.gms.gservices.GServicesProvider`）声明的 —— microG 装在另一个
 * slot 进程里，容器现有的 [GuestProviderRegistry] 只登记"本进程已创建"的 provider，
 * 于是请求方（Play Store 的进程）永远查不到。
 *
 * 做法：请求方进程里按需把**属主应用的 provider** 建起来：
 * ```
 * authority → 查调用者可见的组件索引并核对访问范围 → 该包的 DexClassLoader（带缓存）
 *           → GuestContext（只有文件目录/包名是该应用的）
 *           → instantiate + attachInfo + onCreate → 注册进 GuestProviderRegistry
 * ```
 * 于是 `ContentResolver` 拿到的是本进程内的真实 provider，`query`/`call` 直接生效，
 * 不需要隐藏 AIDL 的 binder 转发。
 *
 * 刻意**不做**的事（避免把请求方进程搞坏）：
 * - 不跑属主应用的 `Application.onCreate`（那会触发它的 native IO / 伪造规则，
 *   把整个进程的 hook 归属切到别的应用）；
 * - 不应用 native IO 重定向（provider 只读配置时不需要）。
 */
object CrossAppProviderBootstrap {

    private val loaders = HashMap<String, Pair<InstalledApp, ClassLoader>>()
    private val storeAuthorities = setOf("com.google.android.gsf.gservices", "com.google.android.gms.phenotype",
        "com.google.android.gms.chimera")

    /** Active bootstrap calls only; failed lookups must be retryable after installation. */
    private val inFlight = HashSet<String>()
    private val attempted = HashSet<String>() // Diagnostic history, never a retry gate.

    /**
     * 商店只预热需要的三项基础服务，其余组件等实际请求时再解析。
     *
     * 必须**在 guest `Application.onCreate` 之前**做完：Play Store 在 onCreate 里就读
     * GServices 配置，而且是在后台 Executor 里读的 —— 等它发起到 AMS 再按需引导，
     * 那次 Future 已经因为"provider 不存在"失败了（实测：引导成功的同一时刻，
     * onCreate 仍然抛出先前那次失败）。
     */
    @Synchronized
    fun preBootstrap(hostContext: Context, log: (String) -> Unit = {}): Int {
        val booted = storeAuthorities.count { ensure(it, hostContext, log) }
        if (booted > 0) {
            // 立刻自证：注册进注册表 ≠ ContentResolver 能用（mProviderMap / AMS 应答两条路都要通）
            val probe = runCatching {
                hostContext.contentResolver.call(
                    android.net.Uri.parse("content://com.google.android.gsf.gservices"),
                    "getString",
                    "android_id",
                    null,
                )
            }
            log(
                "跨应用 provider：预热 $booted 个 authority（基础服务应用）；" +
                    "gservices 自证=" + (probe.getOrNull() ?: probe.exceptionOrNull()?.let {
                        "${it.javaClass.simpleName}: ${it.message?.take(80)}"
                    }),
            )
        }
        return booted
    }

    /** 基础设施类包名（GMS 家族）：它们的 provider 是别家启动时就要用的。 */
    private fun isInfrastructure(packageName: String): Boolean =
        packageName == "com.google.android.gms" ||
            packageName == "com.google.android.gsf"

    /**
     * 取（必要时现建）某个容器 authority 对应的 provider 实例，给宿主中继 provider 用。
     */
    fun ensureProvider(
        authority: String,
        hostContext: Context,
        log: (String) -> Unit = {},
    ): android.content.ContentProvider? {
        GuestProviderRegistry.instanceFor(authority)?.let { return it }
        ensure(authority, hostContext, log)
        return GuestProviderRegistry.instanceFor(authority)
    }

    fun ensure(authority: String, hostContext: Context, log: (String) -> Unit = {}): Boolean {
        prepare(authority, hostContext, log)
        return GuestProviderRegistry.instanceFor(authority) != null
    }

    /** Do not hold the local bootstrap lock while calling a remote process. */
    internal fun acquire(authority: String, host: Context, log: (String) -> Unit): Any? {
        val remote = prepare(authority, host, log)
        if (remote == null) return GuestProviderRegistry.holderFor(authority)
        return try { GuestProviderPort.acquire(host, authority, remote.app, remote.provider) }
        catch (e: Exception) {
            log("Remote provider unavailable: ${e.javaClass.simpleName}")
            null
        }
    }

    @Synchronized
    private fun prepare(authority: String, host: Context, log: (String) -> Unit): Target? {
        if (GuestProviderRegistry.instanceFor(authority) != null) return null
        if (GuestProviderRegistry.infoOf(authority) != null) {
            GuestProviderRegistry.warmUp(authority)
            return null
        }
        attempted.add(authority)
        if (!inFlight.add(authority)) return null
        try {
            if (SyntheticHostProviders.ensure(authority, host, log)) return null
            val target = runCatching { resolve(authority, ContainerEngine.get(host), host) }.getOrNull() ?: return null
            val process = target.provider.processName
            if (!process.isNullOrBlank() && process != target.app.packageName) return target
            runCatching { install(target, host, log) }
                .onFailure { log("Provider initialization failed: ${it.javaClass.simpleName}") }
            return null
        } finally {
            inFlight.remove(authority)
        }
    }

    internal data class Target(val app: InstalledApp, val provider: ProviderInfo, val pm: GuestPackageManager)

    private fun shareable(info: ProviderInfo, app: InstalledApp): Boolean =
        info.packageName == app.packageName &&
            info.exported && info.readPermission.isNullOrEmpty() && info.writePermission.isNullOrEmpty() &&
            info.pathPermissions.isNullOrEmpty()

    internal fun resolve(authority: String, engine: ContainerEngine, host: Context,
                         caller: InstalledApp? = GuestAppRuntime.processApp): Target? {
        val state = engine.gmsPackageState().let { if (caller != null) it.forCaller(caller) else it }
        val info = ContainerProviderIndex.declared(host.packageManager, state.visibleApps, authority) ?: return null
        val app = state.installed(info.packageName) ?: return null
        if (authority in storeAuthorities && !isInfrastructure(app.packageName)) return null

        // This bridge loads an external provider in the caller's Android UID.
        // A restricted transport cannot be safely published this way. Check
        // before creating a class loader, storage or any provider dependency.
        if (!shareable(info, app)) return null
        val pm = GuestPackageManager(host.packageManager, state.forCaller(app), app.virtualUid,
            engine.paths.componentStateDir(app.userId, app.instanceId))
        val current = pm.getProviderInfo(ComponentName(app.packageName, info.name), PackageManager.GET_META_DATA)
        if (current.authority != info.authority || current.processName != info.processName ||
            current.name != info.name || !shareable(current, app) ||
            !current.enabled || !current.applicationInfo.enabled || state.installed(app.packageName) != app) return null
        return Target(app, current, pm)
    }

    private fun install(target: Target, hostContext: Context, log: (String) -> Unit): Int {
        val app = target.app
        val apk = File(app.apkPath)
        if (!apk.isFile) return 0
        val engine = com.tony.opengbox.core.ContainerEngine.get(hostContext)
        val storage = GuestStorage(engine.paths.root, app.packageName, app.instanceId, app.userId,
            app.legacyPreferences).ensure()
        val loader = loaderFor(app, storage)

        val providerContext = runCatching {
            GuestContext(
                hostContext = hostContext,
                alarmOwner = app,
                guestPackage = app.packageName,
                instanceId = app.instanceId,
                guestClassLoader = loader,
                guestResources = hostContext.resources,
                storage = storage,
                packageManagerOverride = target.pm,
                containerPackages = { engine.registry.list().map { it.packageName }.toSet() },
                onLog = log,
            )
        }.getOrNull() ?: return 0

        val before = GuestProviderRegistry.authorities().size
        // 复用同进程那套安装流程：它除了注册进我们的注册表，还会写
        // `ActivityThread.mProviderMap` —— 这一步很关键：只答 AMS 的话，
        // 首次解析仍可能拿到 null holder（实测 Play Store 就是这种情况）。
        runCatching { GuestProviderHost(hostContext, log).install(
            app, loader, providerContext, processName = app.packageName, requested = target.provider,
        ) }
            .onFailure { log("跨应用 provider：安装异常 ${it.javaClass.simpleName}: ${it.message}") }
        val after = GuestProviderRegistry.authorities().size
        return (after - before).coerceAtLeast(0)
    }

    private fun loaderFor(app: InstalledApp, storage: GuestStorage): ClassLoader {
        val cached = loaders[app.processKey]
        if (cached != null && cached.first == app) return cached.second
        val apks = GuestApkFiles.requireComplete(app)
        val loader = GuestLoader.create(
            apks = apks,
            optDir = File(storage.base, "odex"),
            libDir = null,
            parent = ClassLoader.getSystemClassLoader().parent,
        )
        loaders[app.processKey] = app to loader
        return loader
    }

    /** 诊断：已引导过哪些 authority。 */
    @Synchronized
    fun attemptedAuthorities(): List<String> = attempted.sorted()
}
