package com.tony.opengbox.core.engine.systemservice

import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.app.PictureInPictureParams
import com.tony.opengbox.core.engine.proxy.ProxyActivity
import java.lang.reflect.Method
import com.tony.opengbox.core.engine.reflect.*
import com.tony.opengbox.core.engine.systemservice.*
import com.tony.opengbox.core.engine.proxy.*
/**
 * AM/ATMS 服务代理（多 Activity 与"guest 组件不在 manifest"问题的解决点）。
 *
 * 安装位置：宿主进程里 `android.util.Singleton` 缓存的 `IActivityTaskManager`（API 29+）
 * 或 `IActivityManager`（API 26–28）实例。因为 guest 跑在本进程内，它调
 * `ActivityTaskManager.getService()` 拿到的就是被换掉的代理。
 *
 * 拦截规则见 [GuestIntentRouter]；命中后只改**参数数组**（Intent 与 callingPackage），
 * 剩余逻辑仍由真实服务执行——不重写整套 AMS 语义。
 */
class AmHook(
    private val hostPackage: String,
    private val containerPackages: () -> Set<String>,
    /** 包名 → 槽位（决定落在哪个 `:gN` 进程）；拿不到时退回 1。 */
    private val slotOf: (String) -> Int? = { null },
    /** 包名 → 默认实例号（多开时取 1 号实例）。 */
    private val instanceOf: (String) -> Int = { 1 },
    /** 包名 → 已分配的进程下标（进程独占分配表）。 */
    private val processIndexOf: (String) -> Int = { 1 },
    /**
     * 容器内 Service 宿主（前台服务 / 自停的回调目标）。
     *
     * 用 provider 而不是直接持有实例：AmHook 在引擎初始化阶段装，而 Service 宿主是 lazy 的。
     */
    private val servicesProvider: (() -> com.tony.opengbox.core.engine.server.virtualservice.GuestServiceHost?)? = null,
    /**
     * 跨应用 provider 的按需引导：authority → 是否已能在本进程应答。
     *
     * Play Store 读 GServices（`com.google.android.gsf.gservices`）时，provider 在
     * microG 的 slot 进程里，本进程的注册表查不到 —— 这个回调负责把它建到当前进程。
     */
    private val externalProvider: ((String) -> Boolean)? = null,
    /**
     * 系统 `settings` 的容器替身：返回 `ContentProviderHolder`，null 表示不接管。
     *
     * 不直接持有 Context —— 与 [externalProvider] 同样的懒注入风格，
     * 由 `ContainerEngine` 在装配时传入。
     */
    private val settingsHolder: (() -> Any?)? = null,
    /**
     * ActivityThread 托管是否开启（GBox 默认开）。
     *
     * 开了的时候，guest 的页面要改成**组件桩**（`ComponentProxyStubs$ActivityNN`）：
     * 由系统的 `Instrumentation.newActivity` 换成 guest 真实类，页面拿到真实窗口与任务；
     * 关着的时候才用 `SlotN` 页（容器内反射 attach 那条老路）。
     */
    private val hostingEnabled: () -> Boolean = { false },
    private val log: (String) -> Unit,
) {

    data class Result(val installed: Boolean, val target: String, val note: String)

    private var installed: Any? = null

    /** getContentProvider 调用计数（日志限流）。 */
    private var providerLookups = 0

    /** 系统 settings 接管次数（日志限流）。 */
    private var settingsProviderCalls = 0
    private var exitReasons = 0
    private var providerAccessChecks = 0

    /** 方法名 → 次数（诊断用）。 */
    private val methodHits = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** 诊断：最近经过代理的方法名 top N。 */
    fun topMethods(limit: Int = 15): String =
        methodHits.entries.sortedByDescending { it.value }.take(limit)
            .joinToString(" ") { "${it.key}=${it.value}" }

    /** 前台服务调用计数（日志限流）。 */
    private var foregroundCalls = 0

    /** 容器内 bindService 计数与失败计数（日志限流 + 诊断）。 */
    private var bindCalls = 0
    private var bindFailures = 0

    /** getRunningAppProcesses 改判次数（日志限流）。 */
    private var runningProcessCalls = 0

    /**
     * GMS 设备合规查询的桩 Binder。
     *
     * 这个 AIDL（`GmsDeviceComplianceService`）没有公开文档，microG 也没实现，
     * 所以这里走"万能应答"：每个 transaction 都回 `writeNoException()` + 一个 0 值。
     * 对返回 void / int / 空 Bundle 的方法来说就是"正常且无异常"，足以让 Play Store
     * 的合规检查通过（它判定的是"能不能拿到答案"，不是答案的具体取值）。
     */
    private val complianceStub: IBinder = object : android.os.Binder() {
        override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
            runCatching { reply?.writeNoException() }
            runCatching { reply?.writeInt(0) }
            return true
        }
    }

    /** PendingIntent 改写计数（日志限流）。 */
    private var pendingIntents = 0

    fun install(): Result {
        val status = HiddenApi.status
        if (!status.usable) {
            return Result(false, "-", "Unsafe 不可用：${status.note}")
        }
        log("hidden API：${status.note}")

        // API 29+ 的 startActivity 走 ATMS，但 **ContentProvider 解析走的是 AMS**
        // （IActivityManager.getContentProvider）。只装 ATMS 的话容器内 provider 永远
        // 解析不到（日志里是 ActivityThread 的
        // "Failed to find provider info for <authority>"）。所以两份都要装。
        var atms: Result? = null
        if (Build.VERSION.SDK_INT >= 29) {
            atms = installInto(
                holderName = "android.app.ActivityTaskManager",
                fieldName = "IActivityTaskManagerSingleton",
                ifaceName = "android.app.IActivityTaskManager",
                label = "ATMS",
            )
        }
        val ams = installInto(
            holderName = "android.app.ActivityManager",
            fieldName = "IActivityManagerSingleton",
            ifaceName = "android.app.IActivityManager",
            label = "AMS",
        )

        val installedTargets = listOfNotNull(atms?.takeIf { it.installed }, ams.takeIf { it.installed })
        if (installedTargets.isEmpty()) {
            return Result(
                false,
                "-",
                "未找到可代理的 AM 单例（ATMS=${atms?.note ?: "-"}；AMS=${ams.note}）",
            )
        }
        return Result(
            true,
            installedTargets.joinToString("+") { it.target },
            installedTargets.joinToString("；") { "${it.target}:${it.note}" },
        )
    }

    private fun installInto(
        holderName: String,
        fieldName: String,
        ifaceName: String,
        label: String,
    ): Result {
        val holder = HiddenApi.forName(holderName)
            ?: return Result(false, label, "找不到 $holderName")
        val singleton = HiddenApi.getStaticObject(holder, fieldName)
            ?: return Result(false, label, "找不到 $holderName.$fieldName")

        val real = HiddenApi.getInstanceObject(singleton, "mInstance") ?: runCatching {
            singleton.javaClass.getMethod("get").invoke(singleton)
        }.getOrNull() ?: return Result(false, label, "$fieldName.mInstance 为空")

        val proxy = FrameworkProxy.create(ifaceName, real, label, log) { method, args ->
            intercept(method, args, label)
        } ?: return Result(false, label, "代理创建失败：$ifaceName")

        val ok = HiddenApi.setInstanceObject(singleton, "mInstance", proxy)
        if (ok) {
            installed = proxy
            log("$label 已接管（${real.javaClass.name}）")
            return Result(true, label, "ok")
        }
        return Result(false, label, "写入 mInstance 失败")
    }

    private fun interceptPictureInPicture(method: Method, args: Array<Any?>, label: String): Any? {
        val name = method.name
        if (name != "enterPictureInPictureMode" &&
            name != "setPictureInPictureParams" &&
            name != "setPictureInPictureParamsAsync"
        ) {
            return FORWARD
        }
        // token 非 null = 宿主自己的容器页在调（ProxyActivity.enterPictureInPictureMode），
        // 那是合法请求，交给系统；只有 guest 的调用（token 为 null）才改投宿主页。
        val token = args.firstOrNull { it is IBinder } as? IBinder
        if (token != null) return FORWARD
        val params = args.firstOrNull { it is PictureInPictureParams } as? PictureInPictureParams

        return if (name == "enterPictureInPictureMode") {
            val ok = GuestPipBridge.enter(params)
            log("$label.$name 画中画接管：ok=$ok params=${params != null}")
            ok
        } else {
            GuestPipBridge.update(params)
            log("$label.$name 画中画参数转发：params=${params != null}")
            FrameworkProxy.HANDLED
        }
    }

    /**
     * `PendingIntent.getActivity/getBroadcast/getService` 都会走到
     * `IActivityManager.getIntentSenderWithFeature(...)`，把 **Intent[] 换成本容器页**。
     *
     * 为什么必须在这里做：guest 创建的 PendingIntent 由**系统**在点击时发送，
     * 那时不会经过我们进程里的 AM 代理；而它指向的 guest 组件在系统里并不存在，
     * 于是"点通知 / 点通知按钮"永远没有任何反应。
     *
     * 改写成容器页之后：
     * - PendingIntent 仍然由系统真实创建、真实发送；
     * - 发送时打开的是**我们的页面**（存在、可导出）；
     * - 原 Intent 通过 `EXTRA_ORIGINAL_URI` 带进容器，guest 在 `onCreate/onNewIntent` 里照常拿到。
     *
     * @return null 表示"已改写，按新参数继续转发"；FORWARD 表示与本次调用无关
     */
    private fun interceptPendingIntentCreation(method: Method, args: Array<Any?>, label: String): Any? {
        if (!method.name.startsWith("getIntentSender")) return FORWARD
        @Suppress("UNCHECKED_CAST")
        val intents = args.firstOrNull { it is Array<*> && (it as Array<*>).any { e -> e is Intent } }
            as? Array<Intent?> ?: return FORWARD

        val containers = containerPackages()
        var changed = 0
        for (i in intents.indices) {
            val original = intents[i] ?: continue
            val pkg = PendingIntentRoute.guestPackage(
                componentPackage = original.component?.packageName,
                intentPackage = original.`package`,
                containers = containers,
            ) ?: continue

            val encoded = runCatching { original.toUri(Intent.URI_INTENT_SCHEME) }.getOrNull()
            val index = processIndexOf(pkg)
            val extras = PendingIntentRoute.extras(
                guestPackage = pkg,
                componentClass = original.component?.className,
                originalUri = encoded,
                slot = index,
                instance = instanceOf(pkg),
            )
            intents[i] = PendingIntentIdentity.wrap(
                original,
                com.tony.opengbox.core.engine.proxy.SlotProcesses.componentForIndex(hostPackage, index),
                pkg, instanceOf(pkg),
            ).apply {
                // Keep structured payload for Activity senders. URI is only the
                // compatibility form and cannot carry arbitrary guest Parcelables.
                putExtra(com.tony.opengbox.core.engine.client.GuestIntentEnvelope.ORIGINAL, Intent(original))
                extras.forEach { (key, value) ->
                    when (value) {
                        is Int -> putExtra(key, value)
                        is Boolean -> putExtra(key, value)
                        else -> putExtra(key, value.toString())
                    }
                }
            }
            changed++
        }
        // guest 会以**自己的包名**创建 PendingIntent（例如 Play Store 的 "as package
        // com.android.vending"），系统按真实 uid 校验直接拒：
        //   SecurityException: Permission Denial: getIntentSender() from pid=…, uid=…
        //   is not allowed to send as package com.android.vending
        // 把 callingPackage 换成宿主包名。这一步与"有没有改写 Intent"无关 ——
        // 就算 Intent 不需要改写（changed=0），包名也必须换，否则照样被拒。
        // AOSP getIntentSender / getIntentSenderWithFeature begin with
        // (int type, String packageName, ...). Other Strings are not identities.
        val callerIndex = PendingIntentRoute.callerPackageIndex(method.parameterTypes.map { it.name })
        val pkgRewritten = callerIndex != null && args.getOrNull(callerIndex) in containers
        if (pkgRewritten) args[callerIndex!!] = hostPackage
        if (changed == 0) return if (pkgRewritten) null else FORWARD
        pendingIntents++
        if (pendingIntents <= 20) {
            log("$label.${method.name} PendingIntent 改写 → 容器页（$changed 条，callingPackage→$hostPackage）")
        }
        return null
    }

    /** 前台服务与自停。
     *
     * guest 的 Service 是我们反射 `attach` 出来的，系统里没有 ServiceRecord，
     * `mToken` 为 null；原样转发会得到 "Service not registered"/"Bad token"，
     * `startForegroundService` 起家的应用（音乐、下载、导航、推送）直接崩。
     */
    private fun interceptServiceCall(method: Method, args: Array<Any?>, label: String): Any? {
        val name = method.name
        // getRunningAppProcesses：guest 拿到的列表里 `pkgList` 是**宿主包名**。
        //
        // microG 的身份校验链（PackageUtils.getAndCheckPackage）第一步就是
        //   packageFromProcessId(ctx, callingPid) → ActivityManager.getRunningAppProcesses()
        // 命中 pid 后直接返回宿主包名（com.tony.opengbox），于是拿它去比
        // 请求里的 packageName，必然不等 → 抛
        //   SecurityException: UID [10051] is not related to packageName [com.android.vending]
        // 后果：Play Store 调任何 GMS 服务都失败，全部报 "API is not available"。
        //
        // 这里把本进程的条目改写成"容器里的目标包名"，让身份校验对得上。
        if (name == "getRunningAppProcesses") {
            // 不能返回真实列表（里面是宿主包名），也不能返回空列表
            // （Play Store 用它判断自己的子进程是否活着）。
            // 折中：只回"本进程"这一条，并且把包名改写成容器包名。
            return buildRunningProcesses(label)
        }
        if (name.startsWith("setServiceForeground")) {
            val cn = args.firstOrNull { it is ComponentName } as? ComponentName
            val id = args.firstOrNull { it is Int } as? Int ?: 0
            val notification = args.firstOrNull { it is android.app.Notification } as? android.app.Notification
            if (servicesProvider?.invoke()?.setForeground(cn, id, notification) == true) {
                foregroundCalls++
                if (foregroundCalls <= 30) {
                    log("$label.$name 前台服务：${cn?.flattenToShortString()} id=$id notify=${notification != null}")
                }
                return FrameworkProxy.HANDLED
            }
            return null
        }
        if (name == "stopServiceToken") {
            val token = args.firstOrNull { it is IBinder } as? IBinder
            if (token == null) {
                val cn = args.firstOrNull { it is ComponentName } as? ComponentName
                val startId = args.filterIsInstance<Int>().lastOrNull() ?: -1
                if (servicesProvider?.invoke()?.stopSelf(cn, startId) == true) {
                    log("$label.$name 服务自停：${cn?.flattenToShortString()} startId=$startId")
                    return true
                }
            }
            return null
        }
        // 容器内组件的 startService 同理：系统不认 guest 的 Service
        // （logcat: Unable to start service ... EmergencySelfUpdateService not found）。
        if (name.startsWith("startService") || name.startsWith("startForegroundService")) {
            val intent = args.firstOrNull { it is Intent } as? Intent ?: return FORWARD
            val cn = intent.component ?: return FORWARD
            if (cn.packageName !in containerPackages()) return FORWARD
            val started = servicesProvider?.invoke()?.start(intent, hostPackage)
            if (started != null) {
                if (bindCalls <= 20) {
                    log("$label.$name 容器内启动：${cn.flattenToShortString()} → $started")
                }
                return started
            }
        }
        // 容器内组件之间的 bindService 必须自己接：guest 的 Service 在系统看来"不存在"
        // （logcat: Unable to start service Intent { act=grpc.io.action.BIND
        //  cmp=com.android.vending/...BackgroundProcessEndpointService } not found），
        // 于是 Play Store 自己的 gRPC play 端点永远起不来 —— 表现为"界面在、不联网、一直转圈"。
        if (name.startsWith("bindService")) {
            val intent = args.firstOrNull { it is Intent } as? Intent ?: return FORWARD
            // 判据不能只看 action：gRPC 的 binder 通道有时用
            // `setComponent(...)` 而不设 action（Intent.setComponent 之后 action 仍是 null），
            // 只看 action 会漏掉。组件名同样可靠：FDL 端点就是这三个 EndpointService。
            val isFdl = intent.action == GRPC_BIND_ACTION ||
                intent.component?.className?.endsWith("ProcessEndpointService") == true
            if (isFdl) {
                // 实验开关：Play Store 的数据面走 FDL（grpc over binder）时，
                // 它的端点服务是我们用反射 new 出来的一个空壳 Service —— gRPC 服务端
                // 方法一个都没注册，每个请求都回 UNIMPLEMENTED，首页因此永远拿不到数据。
                // 让它 bind 失败，客户端就会退回直连 Cronet（实测有效：01:45 那轮
                // bind 抛 RuntimeException 的同时 fdfe/streamNode 请求成功）。
                if (BYPASS_FDL_ENDPOINT) {
                    // 关键区别：**抛异常** vs **返回 false**
                    //
                    // R15 试过"放行给系统"，得到的是
                    //   UNIMPLEMENTED: bindService(Intent{act=grpc.io.action.BIND}) returned false
                    // 客户端把它当成 gRPC 层的普通失败，**不会**回退 HTTP。
                    //
                    // 而 01:45 那次 fdfe/streamNode 真的发出来了，当时伴随的是
                    // `RuntimeException from bindService` —— 抛异常（而不是返回 false）
                    // 才会让 FDL 的 binder 通道**建不起来**，客户端于是退回直连 Cronet。
                    //
                    // 注意必须用 THROW 哨兵：直接 throw 会被 FrameworkProxy 的
                    // runCatching 吞掉然后照常 forward，结果还是 "returned false"。
                    if (bindCalls++ < 20) log("$label.$name FDL 端点强制失败（回退直连 Cronet）")
                    return FrameworkProxy.THROW
                }
            }
            // GMS 设备合规查询：microG 把它映射到 DummyService（未实现），Play Store 拿到
            // API_UNAVAILABLE 后拒绝进入非合规客户端流程，首页因此永远不初始化。
            // 这里直接给它一个"什么都能应答"的桩 Binder。
            if (intent.action == COMPLIANCE_ACTION) {
                // **不再回那个空桩。**
                //
                // 原来这里 deliverConnected 一个 `complianceStub`：它只写
                // `writeNoException()` + `writeInt(0)`，根本没实现 `IGmsServiceBroker`
                // 协议。Play Store 拿到后发不出有意义的 transact
                // （实测：合规 binder 零 transact 记录），随后
                //   GMS compliance query failed. TimeoutFutureException: Timed out
                // 每轮必现，把初始化链卡在最前面（docs/53）。
                //
                // 现在放行给容器内的真实 Service：microG 的
                // `GmsDeviceComplianceService.handleServiceRequest` 会调
                //   callback.onConnectionSuccess(0, 内层binder, ConnectionInfo{gmscompliance_api})
                // 这才是客户端期望的应答。继续走下面的容器内绑定逻辑。
                if (bindCalls++ < 20) {
                    log("$label.$name GMS 合规查询 → 容器内真实 Service（不再回空桩）")
                }
            }
            val cn = intent.component ?: return FORWARD
            val containers = containerPackages()
            if (bindCalls++ < 20) {
                log(
                    "$label.$name 目标=${cn.flattenToShortString()} " +
                        "容器内=${cn.packageName in containers} containers=$containers",
                )
            }
            if (cn.packageName !in containers) return FORWARD
            // 连接回调的实际类型是 android.app.LoadedApk$ServiceDispatcher$InnerConnection
            // （继承 IServiceConnection.Stub）。它已被 hidden-api 拉黑：
            // `getMethod("connected", …)` 直接抛 NoSuchMethodException，
            // `getDeclaredMethods()` 里连这个方法都不存在（被拦的成员在反射视角下"不存在"）。
            // 但它本身是个 Binder —— 走 AIDL 事务号反而全在 SDK 白名单里：
            //   IServiceConnection.Stub.TRANSACTION_connected = 1，
            //   载荷 = interfaceToken + ComponentName + IBinder + boolean。
            val conn = serviceConnectionArg(method, args)
            if (bindCalls <= 20) {
                log(
                    "$label.$name 参数类型=" +
                        args.joinToString(",") { it?.javaClass?.name ?: "null" },
                )
            }
            val binder = servicesProvider?.invoke()?.bindAndGet(intent, hostPackage)
            if (binder == null) {
                if (bindFailures++ < 10) log("$label.$name 容器内绑定失败（无 binder）：${cn.flattenToShortString()}")
                return FORWARD
            }
            if (conn != null) {
                deliverConnected(label, conn, cn, binder, false)
            }
            if (bindCalls <= 20) {
                log(
                    "$label.$name 容器内绑定：${cn.flattenToShortString()} " +
                        "binder=${binder != null} 回调=${conn != null}",
                )
            }
            // 返回 true（不是 HANDLED）：bindService 的返回值就是"绑定是否受理"，
            // 给 false 应用会认为绑定失败。
            return true
        }
        return FORWARD
    }

    /**
     * 从 `getContentProvider` 的参数里取出**真正的 authority**。
     *
     * 不能拿"第一个 String"：签名是 `(appThread, callingPackage, name, userId, flags)`，
     * 第一个 String 是调用方包名（容器里就是宿主包名），拿错会一直查自己。
     * 先按参数类型定位 `name`（第 2 个 String 参数），再退回启发式。
     */
    /**
     * 把"服务已连接"送到调用方的 `ServiceConnection`。
     *
     * 调用方传进 `bindServiceInstance` 的是 `IServiceConnection`（真类型是
     * `LoadedApk$ServiceDispatcher$InnerConnection`），它被 hidden-api 拉黑：
     * 反射 `getMethod("connected", ComponentName, IBinder)` 抛 NoSuchMethodException，
     * `getDeclaredMethods()` 里根本看不到它。
     *
     * 但它本身是 Binder，而 AIDL 的 onTransact 是 SDK 白名单里的公开方法 —— 于是直接
     * 按事务号发一条调用过去，让 Binder 自己分发到 `connected(...)`：
     *
     * ```
     * oneway interface IServiceConnection {
     *     void connected(in ComponentName name, in IBinder service, boolean dead); // = 1
     * }
     * ```
     *
     * 载荷（framework.jar 里 `IServiceConnection$Stub.onTransact` 实测）：
     * interfaceToken → ComponentName（typed object）→ IBinder → boolean。
     */
    /**
     * 从 `bindServiceInstance(...)` 的参数里取出那个 `IServiceConnection`。
     *
     * 不能拿"第一个 IInterface"：`bindServiceInstance` 的签名是
     * `(IApplicationThread caller, IBinder token, Intent service,
     *   String resolvedType, IServiceConnection connection, long flags,
     *   String callingPackage, String callingFeatureId, int userId)` ——
     * args[0] 的 `ApplicationThread` 也是 IInterface，投递事务会落到
     * `IApplicationThread` 上，报 `Binder invocation to an incorrect interface`。
     * 参数类型名（`android.app.IServiceConnection`）不受 hidden-api 影响，按位置对齐最稳。
     */
    private fun serviceConnectionArg(method: Method, args: Array<Any?>): Any? {
        val types = method.parameterTypes
        for (i in types.indices) {
            if (i >= args.size) break
            val n = types[i].name
            if (n == "android.app.IServiceConnection" || n.endsWith("$IServiceConnection")) {
                args[i]?.let { if (it is android.os.IInterface) return it }
            }
        }
        return args.firstOrNull { a ->
            a is android.os.IInterface &&
                a.asBinder().interfaceDescriptor != "android.app.IApplicationThread"
        }
    }

    private fun deliverConnected(tag: String, connection: Any, name: ComponentName?, service: IBinder?, dead: Boolean) {
        val target = (connection as? android.os.IInterface)?.asBinder() ?: return
        val data = android.os.Parcel.obtain()
        try {
            data.writeInterfaceToken("android.app.IServiceConnection")
            data.writeTypedObject(name, 0)
            data.writeStrongBinder(service)
            // **必须 writeBoolean，不能 writeInt。**
            //
            // 系统侧 `IServiceConnection$Stub.onTransact`（framework classes.dex 反编译）：
            //   readTypedObject(ComponentName.CREATOR)
            //   readStrongBinder()
            //   readBoolean()            ← 这里
            //   enforceNoDataAvail()     ← 多一个字节就抛
            //
            // 原来写的是 writeInt(0/1)（4 字节），readBoolean 会取第一个字节，
            // 值恰好对，但 `enforceNoDataAvail()` 发现还剩 3 字节 → 抛异常 →
            // **客户端永远收不到 connected 回调**。
            //
            // 这就是"服务建起来了、binder 也有，但 Play Store 侧仍然
            // `TimeoutFutureException: Timed out`"的真正原因（docs/53 §4）。
            data.writeBoolean(dead)
            target.transact(
                TRANSACTION_SERVICE_CONNECTED,
                data,
                null,
                android.os.IBinder.FLAG_ONEWAY,
            )
            if (bindCalls <= 20) {
                log("$tag 已投递 connected：${name?.flattenToShortString()} binder=${service != null} dead=$dead")
            }
        } catch (t: Throwable) {
            log("$tag 投递 connected 失败：${t.javaClass.simpleName}: ${t.message}")
        } finally {
            data.recycle()
        }
    }

    /**
     * 伪造 `ActivityManager.getRunningAppProcesses()`。
     *
     * 关键坑：这个方法的调用方往往**只关心自己那一条** ——
     * microG 的 `PackageUtils.packageFromProcessId(ctx, pid)` 遍历列表找 pid，
     * 命中后直接用 `pkgList[0]` 当"这个 pid 属于哪个包"。容器里那个 pkgList 是
     * 宿主包名（com.tony.opengbox），于是身份校验必然失败。
     *
     * 所以这里不回真实列表：只回本进程一条，`processName` / `pkgList` 全部改写成
     * 容器里的目标包名。
     */
    private fun buildRunningProcesses(label: String): Any? = runCatching {
        val cls = Class.forName("android.app.ActivityManager\$RunningAppProcessInfo")
        val info = cls.getDeclaredConstructor().newInstance()
        // 关键：`pkgList` 要放**全部容器包**，而不是某一个。
        //
        // microG 的 `PackageUtils.getAndCheckPackage` 拿 `pkgList[0]` 当"这个 pid 属于谁"，
        // 然后与请求里的 packageName 比对，不等就抛 SecurityException。
        // 容器里所有 guest 共享同一个 pid（宿主进程），"这个 pid 属于谁"本质上没有唯一答案，
        // 所以这里必须把整组都报上去 —— 真机的 RunningAppProcessInfo.pkgList 本来就允许多个
        // （共享 uid 的多个包）。
        //
        // 之前只报一个（还挑错过成 com.google.android.gms 或 vending.mgc），
        // 于是 Play Store 调 GMS 服务时随机失败。
        val targets = containerPackages().toList().sorted()
        val all = if (targets.isEmpty()) arrayOf(hostPackage) else targets.toTypedArray()
        cls.getField("pid").setInt(info, android.os.Process.myPid())
        cls.getField("uid").setInt(info, android.os.Process.myUid())
        cls.getField("processName").set(info, all.first())
        cls.getField("pkgList").set(info, all)
        cls.getField("importance").setInt(info, 100) // FOREGROUND
        if (runningProcessCalls++ < 10) {
            log("$label.getRunningAppProcesses 改判为本进程（pkgList=$all）")
        }
        arrayListOf(info)
    }.onFailure {
        log("$label.getRunningAppProcesses 伪造失败：${it.javaClass.simpleName}: ${it.message}")
    }.getOrNull()

private fun contentProviderAuthority(method: Method, args: Array<Any?>): String? {
        val strings = args.withIndex().filter { it.value is String }
        // 签名里第 3 个参数（下标 2）是 name；两个 String 相邻时取后一个
        val params = method.parameterTypes
        if (params.size >= 3 && params[1] == String::class.java && params[2] == String::class.java) {
            (args[2] as? String)?.let { return it }
        }
        // 启发式：跳过宿主包名，取最后一个 String（userId/flags 是 int，不会混进来）
        return strings.map { it.value as String }
            .lastOrNull { it != hostPackage }
            ?: strings.lastOrNull()?.value as? String
    }

    /** @return 非 null 表示由我们直接给出返回值；null 表示按改后的参数继续转发。 */
    private fun intercept(method: Method, args: Array<Any?>, label: String): Any? {

        // 诊断：统计经过代理的 AMS/ATMS 方法（自检里打印 top，定位 guest 到底走了哪条）
        methodHits.merge(method.name, 1, Int::plus)

        // ---- checkContentProviderAccess：容器 provider 的"准入校验" ----
        // 这句 SecurityException（"Failed to find provider … expected to find a valid
        // ContentProvider for this authority"）其实是 **services.jar** 里
        // `ActivityManagerService.checkContentProviderAccess` 抛的 —— 也就是说框架在真正
        // getContentProvider 之前先问了一次系统，系统不认识容器里的 authority 就直接拒。
        // 这就是为什么我们前面把 provider 建好、ContentResolver 自检都通，Play Store 仍然报错。
        if (method.name.startsWith("checkContentProviderAccess")) {
            val authority = args.filterIsInstance<String>().firstOrNull()
            val known = authority != null &&
                (com.tony.opengbox.core.engine.server.virtualservice.GuestProviderRegistry
                    .authorities().contains(authority) ||
                    com.tony.opengbox.core.engine.server.virtualservice.ContainerProviderIndex
                        .resolve(authority) != null)
            if (known) {
                providerAccessChecks++
                if (providerAccessChecks <= 5) {
                    log("$label.checkContentProviderAccess 容器放行：$authority")
                }
                return null
            }
        }

        // ---- 需要系统权限的"诊断类"查询：容器里一律答复空 ----
        // Play Store 在 Application.onCreate 里就调 getHistoricalProcessExitReasons，
        // 这个接口要求 android.permission.DUMP，而 guest 用的是宿主 uid，
        // 于是 SecurityException 直接把应用打死（真机日志第 24 步）。
        if (method.name.startsWith("getHistoricalProcessExitReasons") ||
            method.name.startsWith("getProcessesInErrorState")
        ) {
            exitReasons++
            if (exitReasons <= 3) {
                log("$label.${method.name} 容器应答：空列表（该查询需要 DUMP 权限）")
            }
            return emptyList<Any>()
        }

        // 容器内 ContentProvider 的首次解析：系统没有安装 guest 包，AMS 只会回答
        // "Failed to find provider info"，guest 拿到 null cursor。
        // 这里直接把容器里已经 onCreate 的 provider 作为 holder 返回。
        if (method.name.startsWith("getContentProvider")) {
            // 系统 Settings：容器要**接管**，否则 Play Store 的写入会被系统权限检查拒掉。
            //
            // guest 跑在宿主进程里，写 Settings.Global/Secure 带的是宿主真实 uid，
            // 系统 SettingsProvider 按 WRITE_SECURE_SETTINGS 检查就抛：
            //   SecurityException: Permission denial, must have one of:
            //     [android.permission.WRITE_SECURE_SETTINGS]
            // 实测 Play Store 每轮启动约 60 秒后撞上它（VerifyApps 更新 consent），
            // 而那恰好是它**最后一次主动活动** —— 之后彻底静默、不再发任何网络请求。
            //
            // 真机上 Play Store 有这个权限，写一定成功；容器里让它写成功才符合真机语义，
            // 值存在容器自己的存储里，不污染宿主。
            val settingsAuthority = contentProviderAuthority(method, args)
            if (settingsAuthority == "settings") {
                val overlay = settingsHolder?.invoke()
                if (overlay != null) {
                    if (settingsProviderCalls++ < 5) {
                        log("getContentProvider 接管系统 settings（容器隔离存储）")
                    }
                    return overlay
                }
            }
            // 参数顺序：getContentProvider(appThread, callingPackage, name, userId, flags)
            // —— 第一个 String 是**调用方包名**，authority 在它后面。之前拿第一个 String
            // 当 authority，结果一直在查 "com.tony.opengbox"，真正的 authority 被转发给系统，
            // 于是 Play Store 读 GServices 永远 "Unknown authority"。
            val authority = contentProviderAuthority(method, args)
            var holder = authority?.let {
                com.tony.opengbox.core.engine.server.virtualservice
                    .GuestProviderRegistry.holderFor(it)
            }
            // 本进程没有 → 可能属于另一个容器应用（例如 Play Store 要读 microG 的
            // com.google.android.gsf.gservices）。按需把属主应用的 provider 建到本进程。
            if (holder == null && authority != null) {
                val booted = externalProvider?.invoke(authority) == true
                if (booted) {
                    holder = com.tony.opengbox.core.engine.server.virtualservice
                        .GuestProviderRegistry.holderFor(authority)
                }
            }
            providerLookups++
            if (authority?.contains("gservices") == true) {
                log("$label.${method.name} gservices 解析：holder=${holder != null} 参数=${args.filterIsInstance<String>()}")
            }
            if (holder != null) {
                log("$label.${method.name} 容器应答：$authority")
                return holder
            }
            if (providerLookups <= 40) {
                log("$label.${method.name} 未命中：$authority（转发给系统）")
            }
            return null
        }

        // ---- PendingIntent 创建（通知的点击/按钮都靠它落到容器页）----
        val pendingResult = interceptPendingIntentCreation(method, args, label)
        if (pendingResult !== FORWARD) return pendingResult

        // ---- 前台服务 / 自停（guest 的 Service 没有系统 token，转发必然失败）----
        val serviceResult = interceptServiceCall(method, args, label)
        if (serviceResult !== FORWARD) return serviceResult

        // ---- 画中画（guest 的 token 为 null，同理必须改投宿主页）----
        val pipResult = interceptPictureInPicture(method, args, label)
        if (pipResult !== FORWARD) return pipResult

        if (!method.name.startsWith("startActivity")) return null
        val intentIdx = args.indexOfFirst { it is Intent }
        if (intentIdx < 0) return null
        val original = args[intentIdx] as? Intent ?: return null

        val containers = containerPackages()
        val callingIdx = args.indexOfFirst { it is String && it in containers }
        val spec = IntentSpec(
            componentPackage = original.component?.packageName,
            componentClass = original.component?.className,
            action = original.action,
            callingPackage = callingIdx.takeIf { it >= 0 }?.let { args[it] as? String },
            packageName = original.`package`,
        )

        when (val route = GuestIntentRouter.route(spec, containers, hostPackage)) {
            IntentRoute.PassThrough -> {
                log(". 放行: comp= " +
                    "action= pkg= caller=")
                // 仍需把"guest 自称的 callingPackage"改成宿主包名，否则 AMS 会拒绝
                if (callingIdx >= 0) args[callingIdx] = hostPackage
                return null
            }

            is IntentRoute.Guest -> {
                val proxyIntent = buildProxyIntent(route, original)
                if (proxyIntent == null) {
                    log("$label.${method.name} 改写失败（无法序列化原始 Intent），放行")
                    return null
                }
                args[intentIdx] = proxyIntent
                if (callingIdx >= 0) args[callingIdx] = hostPackage
                com.tony.opengbox.core.engine.proxy.ContainerLaunchSignal.bump()
                log(
                    "$label.${method.name} 容器跳转：${route.guestPackage}/${route.componentClass ?: "(默认)"} " +
                        "→ ProxyActivity",
                )
                return null
            }
        }
    }

    private fun buildProxyIntent(route: IntentRoute.Guest, original: Intent): Intent? {        val encoded = runCatching {
            original.toUri(Intent.URI_INTENT_SCHEME)
        }.getOrNull()

        // 目标应用所在实例 → 对应的独立进程入口页（进程独占分配表优先）
        val instance = instanceOf(route.guestPackage)
        val index = processIndexOf(route.guestPackage)
        val hosting = runCatching { hostingEnabled() }.getOrDefault(false)
        val page = if (hosting) {
            // 托管：交给组件桩，系统 newActivity 时换成 guest 真实类（GBox 的做法）
            android.content.ComponentName(
                hostPackage,
                com.tony.opengbox.core.engine.proxy.StubRegistry.activityClass(index),
            )
        } else {
            com.tony.opengbox.core.engine.proxy.SlotProcesses.componentForIndex(hostPackage, index)
        }

        return Intent().apply {
            component = page
            putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_PACKAGE, route.guestPackage)
            putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_COMPONENT, route.componentClass)
            putExtra("opengbox.extra.original_intent", Intent(original))
            putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_ORIGINAL_URI, encoded)
            putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_SLOT, index)
            putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_INSTANCE, instance)
            // 保持调用方期望的任务/清除行为，但不要 NEW_TASK：同任务才有正确的返回栈
            addFlags(original.flags and (Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }

    private companion object {
        /**
         * 子拦截器的"继续往下判定"哨兵。
         *
         * 不能复用 null：在 [intercept] 的契约里 null 表示"按原参数转发给系统"，
         * 两者混用会让 startActivity 的改写被服务/画中画分支提前吃掉。
         */
        val FORWARD = Any()

        /** GMS 设备合规查询的服务 action（Play Store 用它判断"设备是否合规"）。 */
        const val COMPLIANCE_ACTION = "com.google.android.gms.gmscompliance.service.START"

        /**
         * `android.app.IServiceConnection.Stub.TRANSACTION_connected`。
         *
         * 常量本身在 hidden-api 里（MAX-TARGET-O），但数值由 AIDL 固定在 framework 里，
         * 从 framework.jar 的 `IServiceConnection$Stub` 静态字段读出：值为 1。
         */
        const val TRANSACTION_SERVICE_CONNECTED = 1

        /** Play Store 的 FDL（grpc over binder）端点绑定 action。 */
        const val GRPC_BIND_ACTION = "grpc.io.action.BIND"

        /**
         * 是否让 FDL 端点 bind **抛异常**（= 强制 Play Store 回退直连 Cronet）。
         *
         * 三条路都试过，结论：
         * 1) 保 bind（false）：端点能连上，但它是反射 new 出来的空壳，gRPC 方法一个没注册
         *    → 每个数据面请求 `UNIMPLEMENTED: Method not found: .../DownloadService/GetDownloads`
         * 2) 放行给系统（return FORWARD）：
         *    → `UNIMPLEMENTED: bindService(...) returned false`，客户端不回退
         * 3) **抛异常**（当前）：
         *    01:45 那轮 fdfe/streamNode 真的发出来了，当时正是
         *    `RuntimeException from bindService` 把 FDL 通道打断的状态。
         */
        const val BYPASS_FDL_ENDPOINT = false

        /** 连接回调的接口简单名（`android.app.IServiceConnection` 的末段）。 */
        const val IServiceConnection = "IServiceConnection"
    }
}
