package com.tony.opengbox.core.engine.client

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Resources
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.utils.antidetect.AntiDetectApplier
import com.tony.opengbox.core.engine.utils.antidetect.AntiDetectStore
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import com.tony.opengbox.core.engine.gms.proxy.IntegrityBindInterceptor
import com.tony.opengbox.core.engine.trace.TraceSettings
import com.tony.opengbox.core.engine.trace.TraceSink
import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File
import com.tony.opengbox.core.engine.client.*
import com.tony.opengbox.core.engine.context.*
import com.tony.opengbox.core.engine.server.virtualservice.*
import com.tony.opengbox.core.engine.jni.*
import com.tony.opengbox.core.engine.trace.*

/**
 * 一个 guest 应用的**运行期实例**（每个包名一份，Activity 与 Service 共享）。
 *
 * 为什么必须共享：同一个应用里的 Activity 与 Service 必须用**同一个 ClassLoader**，
 * 否则静态字段、单例、`Binder` 回调都会出现"两个世界"（microG 尤其如此：
 * Activity 里拿到的管理器与 Service 里注册的不是同一份）。
 *
 * 这里把原来只给 Activity 用的准备工作（存储隔离、native 库、类加载器、Resources、
 * PackageManager 应答层、完整性拦截、抓包）收敛成一处。
 */
class GuestAppInstance(
    val app: InstalledApp,
    val apk: File,
    val storage: GuestStorage,
    val nativeLibs: GuestNativeLibs.Result,
    val loader: ClassLoader,
    val resources: Resources,
    val packageManager: PackageManager,
    val integrity: IntegrityBindInterceptor,
    val traceSink: TraceSink?,
    val context: GuestContext,
    /** guest 的 Application（Activity 与 Service 共享同一份）。 */
    val application: android.app.Application,
    val componentFactory: GuestComponentFactory,
) {
    /** Reload when a new screen or service enters an already running slot. */
    fun refreshLocales(engine: ContainerEngine) {
        val override = engine.guestLocales.get(app)
        context.applyLanguage(override, engine.deviceProfile().locale)
    }

    /** 供 `ActivityInfo/ServiceInfo.applicationInfo` 填的公共字段。 */
    fun fillApplicationInfo(info: ApplicationInfo) {
        info.sourceDir = apk.absolutePath
        info.publicSourceDir = apk.absolutePath
        nativeLibs.libDir?.let { info.nativeLibraryDir = it.absolutePath }
        // 让 guest 自己看 PackageManager 时也知道 split 的存在
        val splitFiles = GuestApkFiles.requireComplete(app).drop(1)
        if (splitFiles.isNotEmpty()) {
            info.splitSourceDirs = splitFiles.map { it.absolutePath }.toTypedArray()
            info.splitPublicSourceDirs = info.splitSourceDirs
            info.splitNames = GuestApkFiles.splitNames(app).toTypedArray()
        }
    }
}

/** 实例缓存 + 构建入口。 */
object GuestAppRuntime {
    @Volatile
    var requestedProcessName: String? = null

    @Volatile
    var processApp: InstalledApp? = null
        private set

    val processOwner: String? get() = processApp?.packageName

    // Include the virtual user even if an instance number is reused.
    private val instances = InstanceInitialization<GuestAppInstance>()

    @Synchronized
    fun get(app: InstalledApp, hostContext: Context, log: (String) -> Unit = {}): GuestAppInstance {
        return instances.get(app.processKey) { publish ->
            val first = processApp == null
            if (first) processApp = app
            try {
                build(app, hostContext, log, publish)
            } catch (failure: Throwable) {
                if (first) processApp = null
                throw failure
            }
        }
    }

    @Synchronized
    fun peek(instanceKey: String): GuestAppInstance? = instances.peek(instanceKey)

    @Synchronized
    fun evict(instanceKey: String) {
        instances.evict(instanceKey)
    }

    private fun build(
        app: InstalledApp, host: Context, log: (String) -> Unit, publish: (GuestAppInstance) -> Unit,
    ): GuestAppInstance {
        val engine = ContainerEngine.get(host)
        if (processApp?.processKey == app.processKey) {
            com.tony.opengbox.core.engine.proxy.LiveProcessSlot.observeUninstall(engine, app)
            // Must run before ContentProviders or Application can initialize WebView.
            if (android.os.Build.VERSION.SDK_INT >= 28 &&
                com.tony.opengbox.core.engine.proxy.LiveProcessSlot.isRunningSlot()) {
                GuestWebProfile.secondarySuffix(app.processKey, app.packageName, requestedProcessName)?.let { suffix ->
                    try {
                        android.webkit.WebView.setDataDirectorySuffix(suffix)
                    } catch (_: IllegalStateException) {
                        log("WebView 已初始化，无法为辅助进程切换目录")
                    }
                }
            }
        }

        // **最先**预热基础服务应用（microG）的 provider：Play Store 的
        // `ClassicApplication` 一被类加载/实例化就会去提交"读 GServices 配置"的后台任务，
        // 那个任务拿不到 provider 就会把失败的 Future 留给 onCreate —— 之后再补已经晚了。
        // Unrelated apps resolve providers on demand. Eagerly starting the
        // store companion in every slot can recursively start its own services.
        if (app.packageName == "com.android.vending") runCatching {
            CrossAppProviderBootstrap.preBootstrap(host, log)
        }.onFailure { log("跨应用 provider 预热失败：${it.javaClass.simpleName}") }
        val apk = File(app.apkPath)
        require(apk.isFile) { "APK 不存在：${app.apkPath}" }

        // 1) 存储隔离（native 库、odex 都要落在容器私有目录里）
        val storage = GuestStorage(engine.paths.root, app.packageName, app.instanceId, app.userId,
            app.legacyPreferences).ensure()

        // 2) native 库解包 + 类加载器（DexClassLoader 带 librarySearchPath）
        // split APK 与 base 一起参与 native 库解包、类加载与资源合并
        val apks = GuestApkFiles.requireComplete(app)
        if (apks.size > 1) log("配置 split：${apks.size - 1} 个")
        val nativeLibs = GuestNativeLibs(File(storage.base, "native")).extract(apks)
        when {
            nativeLibs.hasLibs -> log("guest native：${nativeLibs.files.size} 个 .so（${nativeLibs.abi}）")
            nativeLibs.abi != null -> log("guest native：有 ${nativeLibs.abi} 目录但没解出 .so")
            else -> log("guest native：该 APK 没有本机可用的 .so")
        }
        val loader = GuestLoader.create(
            apks = apks,
            optDir = File(storage.base, "odex"),
            libDir = nativeLibs.libDir,
            parent = ClassLoader.getSystemClassLoader().parent,
        )

        // 3) 独立 Resources + 设备环境（Locale / 机型）
        val resources = buildResources(apks, host, log)
        val profile = engine.deviceProfile()
        val override = engine.guestLocales.get(app)
        // 机型模板 → Build.*（只改本进程；SDK_INT/RELEASE 不动）
        runCatching {
            val build = DeviceEnvInjector.applyBuild(profile)
            log("设备环境：${build.note}")
        }.onFailure { log("设备环境：机型注入失败（${it.javaClass.simpleName}）") }
        com.tony.opengbox.core.diagnostics.CrashReporter.init(host)

        // 4) uid 伪造：数据面（ApplicationInfo.uid）先做，native 的 getuid hook 随后叠加
        val fakeUid = com.tony.opengbox.core.engine.jni.FakeUid.of(
            packageName = app.packageName,
            instanceId = app.instanceId,
            hostUid = android.os.Process.myUid(),
        )
        log("uid 数据面：$fakeUid（ApplicationInfo.uid 会返回它，宿主真实 uid=${android.os.Process.myUid()}）")

        // 5) native IO 规则 + 反检测
        val ioStatus = NativeIo.ensureLoaded()
        log("native IO 重定向：${ioStatus.name}")
        if (ioStatus == NativeIo.Status.LOADED) {
            val applied = NativeIo.applyRules(
                app = app,
                guestDataDir = "/data/data/${app.packageName}",
                guestExternalDir = "/storage/emulated/0/Android/data/${app.packageName}",
                hostDataDir = storage.base.absolutePath,
                hostExternalDir = storage.external.absolutePath,
            )
            log(
                if (applied > 0) {
                    "IO 规则下发：成功（$applied 条前缀：私有目录 /data/user/N + 外部存储 data|obb|media + sdcard 别名）"
                } else {
                    "IO 规则下发：失败"
                },
            )

            // 进程独占：hook 是进程级的，独占时它只属于本应用
            val exclusive = NativeIo.markProcessOwner(app.packageName)
            if (!exclusive) {
                log("进程已被 ${NativeIo.processOwner() ?: "?"} 占用：本应用与它共享 native hook")
            } else {
                log("进程独占：${NativeIo.processOwner()}")
            }

            // uid 伪造的 native 半边：让进程内 getuid()/geteuid() 也返回伪值
            val processUid = -1 // Binder/Looper require the real process UID; virtual identity stays in PackageManager.
            if (NativeIo.setFakeUid(processUid)) {
                log("uid 伪造：$fakeUid（真实 ${NativeIo.realUid()}）")
            } else {
                log("uid 伪造：native 不可用（当前 ABI 未提供 hook 后端）")
            }
        }

        val antiStore = AntiDetectStore(host)
        val antiConfig = antiStore.get(app.packageName)
        val antiProfile =
            com.tony.opengbox.core.engine.utils.antidetect.AntiDetectTargets
                .profileOf(app.packageName)
        log("反检测档位：$antiProfile（厂商伪装=${antiConfig.vendor.name}）")
        if (antiConfig.anyEnabled) {
            val ok = AntiDetectApplier { log(it) }.apply(app.packageName, antiConfig)
            log("反检测开关：${if (ok) "已下发" else "降级（native 未就绪）"}")
        }

        val traceSink = if (TraceSettings(host).enabled) {
            TraceSink(host, app.packageName).also { log("协议抓取已开启：${it.path()}") }
        } else null

        val integrity = IntegrityBindInterceptor(
            context = host,
            manager = engine.integrity,
            antiDetectStore = antiStore,
            sink = traceSink,
        ) { log(it) }

        // 5) Context（含 PackageManager 应答层）
        // 通用签名伪装协议：APK 若声明了 FAKE_PACKAGE_SIGNATURE 并在 meta-data 里带了
        // 证书，就把它登记为这个包的对外签名（优先于内置白名单）。
        runCatching {
            val declaration = com.tony.opengbox.core.installer.ManifestLauncher
                .resolve(apk).declaration
            val certificate = declaration?.certificate
            if (certificate != null) {
                com.tony.opengbox.core.engine.gms.spoof.SpoofSignatures
                    .register(app.packageName, certificate)
                log(
                    "签名伪装：APK 自带证书 ${certificate.size} 字节" +
                        "（meta-data=${declaration.metaKey}）",
                )
            } else if (declaration?.requestsFakeSignature == true) {
                log("签名伪装：APK 声明了 FAKE_PACKAGE_SIGNATURE，但 meta-data 里没有可用证书")
            }
        }.onFailure { log("签名伪装：解析 APK 声明失败（${it.javaClass.simpleName}）") }

        // 包管理视图：让 guest 的 PMS 能解析到容器里的 provider（Play Store 的 config 加载靠它）
        com.tony.opengbox.core.engine.server.virtualservice.ContainerProviderIndex.attach(host)

        val packageManager = GuestPackageManager(
            host.packageManager, engine.gmsPackageState().forCaller(app).copy(fallbackLanguage = profile.locale), fakeUid,
            engine.paths.componentStateDir(app.userId, app.instanceId),
        )
        // 位置 / 运营商伪造：先登记"这个进程现在跑哪个 guest"再建 Context，
        // 这样派生出来的 IMEI/IMSI 才是本包名的（多开才不撞车）。
        val spoofConfig = runCatching { engine.spoofConfig() }
            .getOrDefault(com.tony.opengbox.core.engine.spoof.SpoofConfig.DEFAULT)
        com.tony.opengbox.core.engine.spoof.SpoofRuntime.activate(
            app.packageName,
            spoofConfig,
            app.instanceId,
        )
        com.tony.opengbox.core.engine.spoof.SpoofRuntime.install(host.applicationContext ?: host, log)
        // 网络状态 / 剪贴板隔离：只在跑 guest 的进程里装（宿主主进程要保留真实实现）
        runCatching {
            val notes = com.tony.opengbox.core.engine.spoof.SpoofRuntime
                .installGuestServices(host.applicationContext ?: host, log)
            if (notes.isNotEmpty()) log("guest 服务隔离：" + notes.joinToString("；"))
        }.onFailure { log("guest 服务隔离安装失败：${it.javaClass.simpleName}") }
        val context = GuestContext(
            hostContext = host.applicationContext ?: host,
            alarmOwner = app,
            guestPackage = app.packageName,
            instanceId = app.instanceId,
            guestClassLoader = loader,
            guestResources = resources,
            storage = storage,
            integrityInterceptor = integrity,
            packageManagerOverride = packageManager,
            traceSink = traceSink,
            containerPackages = {
                runCatching { engine.registry.list().map { it.packageName }.toSet() }.getOrDefault(emptySet())
            },
            spoof = runCatching { engine.spoofConfig() }
                .getOrDefault(com.tony.opengbox.core.engine.spoof.SpoofConfig.DEFAULT),
            onLog = log,
        )
        context.applyLanguage(override, profile.locale)
        if (com.tony.opengbox.core.engine.proxy.LiveProcessSlot.isRunningSlot() && processApp == app) {
            runCatching {
                com.tony.opengbox.core.engine.server.virtualservice.GuestContentChanges.install(
                    host.applicationContext ?: host, app, packageManager,
                )
            }.onFailure { log("Content observer registration unavailable: ${it.javaClass.simpleName}") }
        }

        val componentFactory = GuestComponentFactory(loader,
            host.packageManager.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_META_DATA)?.applicationInfo)
        lateinit var instance: GuestAppInstance
        createApplication(apk, host, loader, context, componentFactory, log) { application ->
            instance = GuestAppInstance(
                app, apk, storage, nativeLibs, loader, resources, packageManager, integrity,
                traceSink, context, application, componentFactory,
            )
            publish(instance)
            runCatching {
                GuestProviderHost(host, log).install(
                    app = app, loader = loader, context = context, componentFactory = componentFactory,
                    fillApplicationInfo = instance::fillApplicationInfo,
                )
            }.onFailure { log("provider 初始化异常：${it.javaClass.simpleName}: ${it.message}") }
        }
        return instance
    }

    /**
     * 创建 guest 的 Application（`attachBaseContext` + `onCreate`）；初始化失败必须中止构建。
     *
     * 必须只有一个实例：Activity 与 Service 共享同一个 Application，
     * 否则应用内的单例会出现"两份"。
     */
    private fun createApplication(
        apk: File,
        host: Context,
        loader: ClassLoader,
        ctx: Context,
        componentFactory: GuestComponentFactory,
        log: (String) -> Unit,
        onBeforeOnCreate: (android.app.Application) -> Unit = {},
    ): android.app.Application {
        val declared = runCatching {
            host.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
                ?.applicationInfo?.className
        }.getOrNull()

        // Play selects its process-specific Dagger graph during construction and
        // attachBaseContext, before Application.onCreate.
        (requestedProcessName ?: ctx.packageName).let { ProcessNameSpoof.apply(it) }
        // GBox client/k.U0 sets this before guest code creates temporary files.
        // Use the actual instance cache until virtual-path IO is fully available.
        System.setProperty("java.io.tmpdir", ctx.cacheDir.absolutePath)
        GuestNetworkSecurity.install(ctx, log)
        val target = componentFactory.application(loader,
            declared?.takeIf { it.isNotBlank() } ?: android.app.Application::class.java.name)
        attachBaseContext(target, ctx)
        // guest 的 `getApplicationContext()` 必须拿到它自己的 Application，
        // 否则 Play Store 的 DispatchingAndroidInjector 会拿宿主 Application 去比对 interface。
        (ctx as? com.tony.opengbox.core.engine.context.GuestContext)?.guestApplication = target
        // `ActivityThread.currentApplication()` 也要指向 guest（看的是 ActivityThread 实例的 mInitialApplication）。
        // slot 进程里只跑一个 guest，替换是安全的；这也是 VirtualApp/GBox 的通行做法。
        runCatching {
            com.tony.opengbox.core.engine.reflect.HiddenApi.setInstanceObject(
                ActivityThreadCompat.current() ?: error("ActivityThread unavailable"),
                "mInitialApplication",
                target,
            )
        }.onFailure {
            log("mInitialApplication 指向 guest 失败：${it.javaClass.simpleName}")
        }
        // 进程名也要伪装成 guest 的包名：Play Store 会拿 `Application.getProcessName()`
        // 去比对自己 manifest 里的 <process>，容器里是 `com.tony.opengbox:gN`，
        // 于是直接抛 "This process name does not exist in manifest!"，
        // 后续配置加载失败、应用起不来。
        //
        // 三条路一起打：`Process.setArgV0`（OS 层 argv0 / cmdline）、
        // `ActivityThread.mBoundApplication.processName`（getProcessName 的真正来源）、
        // 静态 `mCurrentProcessName`（老版本兜底）。
        runCatching {
            val guestName = requestedProcessName ?: target.packageName?.takeIf { it.isNotBlank() }
            if (guestName != null) {
                log("进程名伪装：$guestName → ${ProcessNameSpoof.apply(guestName)}")
            }
        }.onFailure {
            log("进程名伪装失败：${it.javaClass.simpleName}: ${it.message}")
        }
        // 真实顺序：attachBaseContext → ContentProvider.onCreate → Application.onCreate
        // 先把 Service 宿主挂上：guest 的 Application.onCreate 里就会 bindService（Play Store
        // 在这里绑自己的 BackgroundProcessEndpointService，gRPC 的 play 端点全靠它）。
        // 晚于 onCreate 才设的话，这些绑定会落到系统 AMS → "Unable to start service ... not found"，
        // 于是数据层永远起不来、界面一直转圈。
        runCatching {
            (ctx as? com.tony.opengbox.core.engine.context.GuestContext)?.serviceHost =
                com.tony.opengbox.core.ContainerEngine.get(host).services
        }.onFailure { log("Service 宿主挂载失败：${it.javaClass.simpleName}") }
        // 先装容错网：后台线程的"资源找不到 / RemoteException"不该让整个容器进程陪葬
        // （Play Store 取图标失败 → SIGKILL → 首页永远转圈，就是这个坑）。
        runCatching { GuestCrashGuard.install(log) }
            .onFailure { log("容错网安装失败：${it.javaClass.simpleName}") }
        onBeforeOnCreate(target)
        // 关掉 Play Store 的 FDL（grpc over binder）数据面，逼它用 Cronet 走 HTTP。
        //
        // 逆向依据（docs/44 §6）：HttpStack 选择器 `Lmtp.a()` 的第一道判据是
        // `Lmtp.c()`，而 `c()` 读的是 `Lmqo.G` —— 一个名字叫 `finsky.enable_cronet`
        // 的实验标志（`Lmqo.<clinit>` 里 `Lapya.d("finsky.enable_cronet", default)`）。
        // `c()` 返回 false 时 `a()` 直接把 Cronet 栈（`Lbcyr`）返回；返回 true 才会
        // 继续判断 QUIC 并可能退到 FDL 栈（`Lbcyw`）。
        //
        // 容器里 FDL 走不通是被证明过的：端点 Service 的 onCreate 依赖 Dagger 注入，
        // 我们反射 newInstance() 的实例字段全 null，gRPC server 空着，
        // 每个请求 UNIMPLEMENTED。而 Cronet 是好的（probe.http 实测 190ms 连通）。
        //
        // `Lapya.override(Object)` 是公开方法，反射调一次即可，不需要改 Phenotype 协议。
        runCatching { forceCronetHttpStack(target, loader) }
            .onFailure { log("Cronet 强制开关跳过：${it.javaClass.simpleName}: ${it.message?.take(80)}") }
        if (target.packageName == "com.android.vending") {
            // Binder credentials are assigned by the kernel to the host UID.
            // Play's internal endpoint caches Process.myUid(), which native
            // guest identity hooks virtualize; compare against the real owner.
            runCatching {
                val policy = Class.forName("bawq", true, loader)
                val field = policy.getDeclaredField("a").apply { isAccessible = true }
                field.setInt(null, NativeIo.realUid() ?: android.os.Process.myUid())
                log("Play internal endpoint UID aligned to Binder owner")
            }.onFailure { log("Play endpoint UID alignment failed: ${it.javaClass.simpleName}") }
        }
        // 接管系统 Settings 的写入路径。
        //
        // guest 跑在宿主进程里，Play Store 写 Settings.Global/Secure 带的是宿主真实 uid，
        // 系统 SettingsProvider 按 WRITE_SECURE_SETTINGS 拒掉，抛 SecurityException。
        // 真机上它是特权应用、写一定成功。而这个失败**恰好是 Play Store 每轮启动约
        // 60 秒后的最后一次主动活动** —— 之后彻底静默、不再发任何网络请求
        // （cr_UrlRequest 全程 0，见 docs/46）。
        //
        // R21 试过在 AmHook.getContentProvider 里接管，不生效（Play Store 用的是
        // ContentResolver 里已缓存的 IContentProvider）。这里改从 NameValueCache 的
        // mProviderHolder.mContentProvider 下手，把那三个缓存里的 binder 换成包装。
        runCatching {
            com.tony.opengbox.core.engine.server.virtualservice.SettingsWriteGuard
                .install(target) { log(it) }
        }.onFailure {
            log("Settings 写入口接管失败：${it.javaClass.simpleName}: ${it.message?.take(100)}")
        }
        runCatching { target.onCreate() }
            .onFailure { e ->                log("guest Application.onCreate 异常：${e.javaClass.simpleName}: ${e.message}")
                // 前 8 帧足够区分"容器没应答"还是应用自己缺东西
                e.stackTrace.take(8).forEachIndexed { i, f -> log("  onCreate 栈[$i] $f") }
                if (e.cause != null) {
                    log("  cause: ${e.cause}")
                    e.cause?.stackTrace?.take(10)?.forEachIndexed { i, f ->
                        log("    cause 栈[$i] $f")
                    }
                }
            }
            .getOrThrow()
        // 应用可能在自己的 onCreate 里换了默认异常处理器（Play Store 有 CrashDetector），
        // 这里再包一层，确保容错网在最外层。
        runCatching { GuestCrashGuard.install(log) }
            .onFailure { log("容错网二次安装失败：${it.javaClass.simpleName}") }
        return target
    }

    private fun attachBaseContext(app: android.app.Application, ctx: Context) {
        var type: Class<*>? = app.javaClass
        var method: java.lang.reflect.Method? = null
        while (type != null && method == null) {
            method = runCatching {
                type!!.getDeclaredMethod("attachBaseContext", Context::class.java)
            }.getOrNull()
            type = type.superclass
        }
        checkNotNull(method) { "Application.attachBaseContext unavailable" }
        method.isAccessible = true
        try {
            method.invoke(app, ctx)
        } catch (failure: java.lang.reflect.InvocationTargetException) {
            throw failure.targetException
        }
    }

    /**
     * 多 APK 的资源合并：base + 每个 split 都要 addAssetPath。
     *
     * `addAssetPath` 返回的 cookie 是唯一能确认"这个 APK 的资源表真的被挂上了"的证据，
     * 返回 0 就是失败（随后 guest 里任何 `R.xxx` 都会变成
     * `Resources$NotFoundException`，栈里只会看到 AppCompat 之类的库代码）。
     */
    private fun buildResources(apks: List<File>, host: Context, log: (String) -> Unit): Resources {
        val am = AssetManager::class.java.getDeclaredConstructor().newInstance()
        val addAssetPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
        apks.forEach { f ->
            val cookie = runCatching { addAssetPath.invoke(am, f.absolutePath) as? Int }.getOrNull()
            log("资源路径：${f.name} cookie=$cookie${if (cookie == 0) "（失败）" else ""}")
        }
        return Resources(am, host.resources.displayMetrics, host.resources.configuration)
    }

    /**
     * 把 Play Store 的 `finsky.enable_cronet` 实验标志强制成 false，
     * 让 HttpStack 选择器 `Lmtp.a()` 直接返回 Cronet 栈（`Lbcyr`）而不是 FDL（`Lbcyw`）。
     *
     * 逆向依据（docs/44 §6）：
     * ```
     * Lmqo.<clinit>:
     *   const-string "finsky.enable_cronet"
     *   invoke-static {key, default}, Lapya;.d:(String, Boolean) -> Lapya   // 造标志对象
     *   sput-object → Lmqo;.G
     *
     * Lmtp.c():
     *   sget-object Lmqo;.G ; check-cast Lapxr ; a() → Boolean
     *   if (false) return false          // ← 用 Cronet
     *   ... 否则再读 NetworkOptimizationsAutogen
     * ```
     *
     * `Lapya.override(Object)` 是公开方法，反射调一次即可。
     * 必须在 `Application.onCreate` **之前**执行 —— 此时 Play Store 的
     * `mqo` 类还没被触摸，我们先加载它并覆写标志，之后它读到的就是 false。
     */
    private fun forceCronetHttpStack(target: android.app.Application, guestLoader: ClassLoader) {
        // 把 Play Store 的 `finsky.enable_cronet` 置 false，让 HttpStack 选择器
        // `mtp.a()` 直接返回 Cronet 栈（`bcyr`）而不是 FDL 栈（`bcyw`）。
        // 完整逆向见 docs/44 §5。
        //
        // **关键坑（R19 → R20 实测纠正）**：
        // dexdump 显示的类型描述符是 `Lmqo;`，但运行期 `loadClass("Lmqo")` 必然 CNFE ——
        // Java 类名不带你 `L...;` 这层包装，正确写法是 `mqo`。
        // 实测（同一个 DexClassLoader）：
        //   mqo=OK  mtp=OK  apya=OK   |   Lmqo=X Lmtp=X Lapya=X
        val holder = runCatching { guestLoader.loadClass("mqo") }.getOrNull()
        if (holder == null) {
            // 不是 Play Store（其它应用没有这个类），静默跳过
            return
        }
        // 必须先**触发类初始化**：只 loadClass 的话 `mqo.<clinit>` 还没跑，
        // 静态字段 G 仍是 null（实测第一次就卡在这里：a() 返回 null）。
        // Class.forName(name, true, loader) 的第二个参数就是要不要 initialize。
        runCatching { Class.forName(holder.name, true, guestLoader) }
            .onFailure {
                com.tony.opengbox.core.engine.logger.Logger.i(
                    "Cronet 强制开关：初始化 mqo 失败 ${it.javaClass.simpleName}: ${it.message?.take(80)}",
                )
            }
        val field = runCatching { holder.getDeclaredField("G") }.getOrNull()
        if (field == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("Cronet 强制开关：mqo 里没有字段 G，跳过")
            return
        }
        field.isAccessible = true
        val flag = runCatching { field.get(null) }.getOrNull()
        if (flag == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("Cronet 强制开关：mqo.G 尚未初始化，跳过")
            return
        }
        // a() 走的是「向配置源查询」，在 Application.onCreate 之前配置源还没建立，
        // 所以 before 一定是 null —— 不能拿它当"已经是 false"的判据，必须无条件 override。
        val before = runCatching { flag.javaClass.getMethod("a").invoke(flag) }.getOrNull()
        val override = runCatching {
            flag.javaClass.getMethod("override", Any::class.java)
        }.getOrNull()
        if (override == null) {
            com.tony.opengbox.core.engine.logger.Logger.i(
                "Cronet 强制开关：找不到 override(Object)（${flag.javaClass.name}）",
            )
            return
        }
        runCatching { override.invoke(flag, java.lang.Boolean.FALSE) }
        val after = runCatching { flag.javaClass.getMethod("a").invoke(flag) }.getOrNull()
        com.tony.opengbox.core.engine.logger.Logger.i(
            "Cronet 强制开关：finsky.enable_cronet $before → $after（mtp.a() 应选 Cronet 栈）",
        )
    }
}
