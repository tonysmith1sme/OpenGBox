package com.tony.opengbox.core.engine.systemservice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import com.tony.opengbox.core.engine.servicehook.BinderTap
import com.tony.opengbox.core.engine.reflect.HiddenApi
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.client.GuestAppRuntime
import com.tony.opengbox.core.engine.reflect.*
import com.tony.opengbox.core.engine.servicehook.*
import com.tony.opengbox.core.engine.proxy.*

/**
 * 容器内应用的通知 → 宿主通知栏。
 *
 * 为什么需要接管：guest 在自己进程里调 `NotificationManager.notify()` 时，
 * 系统收到的调用方是**容器进程**，而通知里声明的包名是 guest 包名 —— 系统会以
 * "包名与调用方不符 / 图标资源不属于调用方"拒绝或崩溃。所以必须换成我们自己重发。
 *
 * 与 GBox 的对应关系：GBox 用 `XAppNotificationInterceptor`（宿主侧扩展点）+ 容器统一
 * 管理通知（`NotificationServiceStub`）。这里是同一件事的等价实现：
 * 用 [BinderTap] 拦 `INotificationManager`，读 guest 的 `Notification`，
 * 提炼标题/正文后用**宿主自己的**渠道重发，点击时打开容器页。
 */
class NotificationBridge(
    private val context: Context,
    private val log: (String) -> Unit = {},
) {

    data class Result(val installed: Boolean, val note: String, val methods: Int = 0)

    private val manager: NotificationManager?
        get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    /** Toast 拦截计数（日志限流用）。 */
    private var toastIntercepts = 0

    /**
     * 抓到的 guest 通知渠道（`pkg|channelId` → 定义）。
     *
     * guest 的 `createNotificationChannel` 会被我们**按内容识别**后吞掉
     * （转发给系统只会得到"包名与调用方不符"），定义留在这里，
     * 发通知时在宿主侧重建一个同参数的渠道。
     */
    private val guestChannels = java.util.concurrent.ConcurrentHashMap<String, GuestChannel>()

    /** 已经在宿主侧创建过的渠道 id（避免重复 createNotificationChannel）。 */
    private val hostChannels = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()


    /** 角标：把 guest 通知里的 number 透传 + 厂商启动器广播（best-effort）。 */
    private val badges by lazy { BadgePusher(context) }

    /**
     * 从设备 framework.jar 反解出来的真实 transaction code（Android 15 / API 35）。
     *
     * 为什么需要硬编码：Android 14+ 的 AIDL 把 `TRANSACTION_*` 常量**内联**进
     * onTransact/Proxy 并删掉静态字段，反射读不到；Android 15 上连
     * `getTransactionName()` 也一并不可用，反查同样落空（实测）。
     *
     * 数据来源：`framework.jar` → `classes.dex` →
     * `INotificationManager$Stub.getDefaultTransactionName()` 的
     * packed-switch 键与 const-string 顺序。注意 dex 里这串字符串是**逆序**存的，
     * 反转后与 AOSP `INotificationManager.aidl` 的声明顺序完全一致：
     *
     * ```
     * 1 cancelAllNotifications   2 clearData        3 enqueueTextToast
     * 4 enqueueToast             5 cancelToast      6 finishToken
     * 7 enqueueNotificationWithTag                   8 cancelNotificationWithTag
     * ```
     *
     * 版本不匹配时最多是"没接管"，不会应答错包 —— 只拦表里列出的 code。
     */
    private val knownCodes = mapOf(
        1 to "cancelAllNotifications",
        3 to "enqueueTextToast",
        4 to "enqueueToast",
        5 to "cancelToast",
        7 to "enqueueNotificationWithTag",
        8 to "cancelNotificationWithTag",
    )

    /** notification 服务上需要接管的方法（code 在运行期从 Stub 常量读取）。 */
    private val handled = listOf(
        "cancelAllNotifications",
        "enqueueNotificationWithTag",
        "cancelNotificationWithTag",
        // Toast 窗口在容器里会被系统拒绝（doesAddToastWindowRequireToken），
        // 未捕获会打断宿主 UI 线程 → 接管后直接应答，不转发。
        "enqueueToast",
        "enqueueTextToast",
        "cancelToast",
    )

    fun install(): Result {
        val accessMode = HiddenApi.status
        if (!accessMode.usable) return Result(false, "字段访问不可用：${accessMode.note}")

        // 新版 AIDL（Android 13+）把 TRANSACTION_* 放在接口上，旧版放在 $Stub 里。
        // Android 15（API 35）上两者都已经被移除，只能反过来用 AIDL 生成的
        // `getTransactionName(int)` 反查 code → name。
        val stub = HiddenApi.forName("android.app.INotificationManager")
            ?: HiddenApi.forName("android.app.INotificationManager\$Stub")
            ?: return Result(false, "找不到 INotificationManager 接口")
        val codes = LinkedHashMap<Int, String>()
        handled.forEach { name ->
            HiddenApi.getStaticIntUpward(stub, "TRANSACTION_$name")?.let { codes[it] = name }
        }

        if (codes.isEmpty()) {
            // 常量不存在时走反查：遍历 transaction code，读回方法名
            val stubs = listOfNotNull(
                HiddenApi.forName("android.app.INotificationManager\$Stub"),
                HiddenApi.forName("android.app.INotificationManager"),
            )
            val nameOf = stubs.firstNotNullOfOrNull { c ->
                HiddenApi.method(c, "getTransactionName", Integer.TYPE)
            }
            if (nameOf != null) {
                for (code in 1..MAX_TRANSACTION_CODE) {
                    val name = runCatching { nameOf.invoke(null, code) as? String }.getOrNull()
                        ?: continue
                    if (name in handled) codes[code] = name
                }
                log("transaction 反查：命中 ${codes.size} 个（getTransactionName）")
            }
        }

        // 诊断：列出该 API 版本上真实存在的 transaction 名（Toast 的方法名各版本不同）
        runCatching {
            val names = ArrayList<String>()
            var c: Class<*>? = stub
            while (c != null) {
                c.declaredFields.forEach { f ->
                    if (f.name.startsWith("TRANSACTION_")) names += f.name.removePrefix("TRANSACTION_")
                }
                c = c.superclass
            }
            names.sort()
            log("可用 transaction 常量(" + names.size + "): " + names.joinToString(","))
        }
        if (codes.isEmpty()) {
            // 常量没了、getTransactionName 也没了：退回反解出来的 code 表
            knownCodes.forEach { (code, name) ->
                if (name in handled) codes[code] = name
            }
            if (codes.isNotEmpty()) {
                log("notify: TRANSACTION 常量已内联，改用 code 表（${codes.size} 项）")
            }
        }
        if (codes.isEmpty()) return Result(false, "未读到 TRANSACTION_* 常量，反查与 code 表均未命中")

        val serviceManager = HiddenApi.forName("android.os.ServiceManager")
            ?: return Result(false, "找不到 ServiceManager")
        @Suppress("UNCHECKED_CAST")
        val cache = HiddenApi.getStaticObject(serviceManager, "sCache") as? MutableMap<String, Any>
            ?: return Result(false, "sCache 不可用")
        val real = runCatching {
            HiddenApi.method(serviceManager, "getService", String::class.java)
                ?.invoke(null, SERVICE) as? IBinder
        }.getOrNull() ?: return Result(false, "拿不到真实通知服务")

        val handlers = codes.mapValues { (_, name) ->
            { data: Parcel, reply: Parcel? -> handle(name, data, reply) }
        }
        val tap = BinderTap(
            real = real,
            descriptor = DESCRIPTOR,
            handlers = handlers,
            label = "notification",
            // 未知 code 的兜底：按内容识别"创建通知渠道"
            sniffer = { _, data, reply -> handleChannelCreation(data, reply) },
            log = log,
        )
        cache[SERVICE] = tap
        // Toast/NotificationManager cache INotificationManager independently of
        // ServiceManager. Replace an earlier reference as well as future lookups.
        runCatching {
            val iface = Class.forName("android.app.INotificationManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, tap)
            val manager = Class.forName("android.app.NotificationManager")
            check(HiddenApi.setStaticObject(manager, "sService", iface))
        }.onFailure { log("notify: cached service replacement failed: ${it.javaClass.simpleName}") }
        ensureChannel()
        log("通知服务已接管：${codes.values.joinToString(",")}")
        return Result(true, "已接管 ${codes.size} 个通知方法", codes.size)
    }

    private fun handleChannelCreation(data: Parcel, reply: Parcel?): Boolean {
        val owner = GuestAppRuntime.processApp ?: return false
        val channels = GuestNotificationParcel.channels(data, owner.packageName) ?: return false
        val scope = GuestNotificationScope(owner.packageName, owner.userId, owner.instanceId)
        channels.forEach { guestChannels[scope.channel(it.id)] = it }
        reply?.writeNoException()
        return true
    }

    private fun scope(pkg: String): GuestNotificationScope? {
        val owner = GuestAppRuntime.processApp ?: return GuestNotificationScope(pkg)
        if (owner.packageName != pkg) return null
        return GuestNotificationScope(pkg, owner.userId, owner.instanceId, owner.installationId)
    }

    /** 调试用：按 guest 渠道发一条通知（走完整的渠道映射 + 重建路径）。 */
    fun debugPost(pkg: String, channelId: String, title: String) {
        if (Build.VERSION.SDK_INT < 26) return
        // 用 Builder(channelId) 构造：Notification.setChannelId 是隐藏 API，
        // 但 Builder 会在 build() 时把渠道 id 写进通知 —— 与 guest 通知的形态一致。
        val notification = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText("channel=$channelId")
            .build()
        post(NotificationRequest(pkg = pkg, tag = null, id = 1), notification)
    }

    /**
     * 在宿主侧重建（或复用）guest 渠道。
     *
     * @return 宿主渠道 id（发通知时用它）；没抓到定义时用默认参数建一个，
     *         这样**至少做到"一个 guest 渠道 ↔ 一个宿主渠道"**，用户在系统设置里能分开调。
     */
    private fun ensureHostChannel(scope: GuestNotificationScope, appLabel: String, guestChannelId: String): String {
        val mapped = scope.channel(guestChannelId)
        if (mapped in hostChannels) return mapped
        val nm = manager ?: return CHANNEL_ID
        if (Build.VERSION.SDK_INT < 26) return CHANNEL_ID

        val guest = guestChannels[mapped]
        val channel = NotificationChannel(
            mapped,
            ChannelMapping.displayName(appLabel, guest?.name),
            guest?.importance ?: NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            guest?.description?.takeIf { it.isNotBlank() }?.let { description = it }
            if (guest != null) {
                val sound = guest.soundUri?.takeIf { it.isNotBlank() }?.let(android.net.Uri::parse)
                // Explicitly silent channels must not regain the system default.
                setSound(sound?.takeUnless { it.scheme == "android.resource" && it.authority != context.packageName }, null)
            }
            if (guest?.vibration == true) runCatching { enableVibration(true) }
            if (guest?.lights == true) runCatching { enableLights(true) }
        }
        val ok = runCatching { nm.createNotificationChannel(channel) }.isSuccess
        if (ok) hostChannels += mapped
        log(
            "通知渠道：宿主侧${if (ok) "重建" else "创建失败"} $mapped" +
                "（importance=${channel.importance}，来源=${if (guest != null) "guest 定义" else "默认"}）",
        )
        return if (ok) mapped else CHANNEL_ID
    }

    private fun handle(method: String, data: Parcel, reply: Parcel?): Boolean {
        val owner = GuestAppRuntime.processApp ?: return false
        return when (method) {
            // Toast：容器内不显示，但必须"成功应答"。
            //
            // 这里必须返回 true（= 已处理，不转发）。返回 false 会继续把 parcel 转给真实服务，
            // NotificationManagerService.checkCallerIsSameApp 会以
            // "Package com.android.vending not in UID 10051" 抛 SecurityException；
            // 异常沿 guest 的 onCreate 冒出去，把它后面的 finish() 一起跳过 ——
            // 路由型 Activity（microG Play Store 的 MainActivity 就是）永远留在栈上，
            // 盖住后面真正要显示的容器页。
            "enqueueToast", "enqueueTextToast", "cancelToast" -> {
                runCatching { reply?.writeNoException() }
                toastIntercepts++
                if (toastIntercepts <= 20) log("Toast 已拦截：$method（容器内不弹，避免包名/UID 校验）")
                true
            }

            "cancelAllNotifications" -> {
                if (!GuestNotificationParcel.isCancelAll(data, owner.packageName)) return false
                val key = scope(owner.packageName) ?: return false
                runCatching {
                    val nm = manager ?: return@runCatching
                    GuestNotificationLedger.get(context).cancelAll(key, remove = nm::cancel)
                    badges.clear(key.deliveryKey)
                }.onFailure { log("Scoped notification cleanup failed: ${it.javaClass.simpleName}") }
                reply?.writeNoException()
                true
            }
            "enqueueNotificationWithTag", "cancelNotificationWithTag" -> {
                val delivery = GuestNotificationParcel.read(
                    data, owner.packageName, posting = method == "enqueueNotificationWithTag",
                ) ?: return false
                val notification = delivery.notification
                if (notification == null) cancel(delivery.request)
                else post(delivery.request, notification)
                reply?.writeNoException()
                true
            }
            else -> false
        }
    }

    /**
     * 前台服务通知（`Service.startForeground`）。
     *
     * 这条链路和 `notify()` 完全不同：`startForeground` 走的是
     * `IActivityManager.setServiceForeground(ComponentName, IBinder token, int id, Notification, …)`，
     * 拿不到 `INotificationManager` 那条 tap。guest 的 Service 没有系统登记的 token，
     * 把调用转给 AMS 只会得到 "Service not registered" 异常 —— 所以由 [AmHook]
     * 在 Java 层（能直接拿到 Notification 对象）把通知交到这里重发。
     *
     * 与普通通知的区别：常驻、不可划走、点击回容器页。
     */
    fun postForeground(pkg: String, id: Int, notification: Notification) {
        post(NotificationRequest(pkg = pkg, tag = null, id = id), notification, ongoing = true)
    }

    /** `stopForeground`：撤掉对应 id 的宿主通知。 */
    fun cancelForeground(pkg: String, id: Int) {
        runCatching {
            val key = scope(pkg) ?: return
            val nm = manager ?: return
            GuestNotificationLedger.get(context).cancel(key, null, id, nm::cancel)
            badges.onCancel(key.deliveryKey)
            log("foreground cancel：pkg=$pkg id=$id")
        }
    }

    private fun post(request: NotificationRequest, notification: Notification, ongoing: Boolean = false) {
        val nm = manager ?: run {
            log("宿主没有 NotificationManager")
            return
        }
        val snapshot = runCatching { NotificationSnapshotReader.read(notification) }.getOrNull()
            ?: NotificationSnapshot(
                title = null,
                text = null,
                bigText = null,
                subText = null,
                progressMax = 0,
                progress = 0,
                indeterminate = false,
                ongoing = false,
                number = 0,
                category = null,
                actions = emptyList(),
                contentIntent = null,
            )
        val key = scope(request.pkg) ?: return
        val label = GuestAppRuntime.processApp?.displayLabel ?: request.pkg
        val channel = notification.channelId?.takeIf { it.isNotBlank() }
            ?.let { ensureHostChannel(key, label, it) } ?: CHANNEL_ID
        val rebuilt = GuestNotificationRenderer.build(context, channel, key, label, notification,
            snapshot, ongoing) { openIntent(key) }
        runCatching {
            val added = GuestNotificationLedger.get(context).post(key, request.tag, request.id, ongoing) { tag, id ->
                nm.notify(tag, id, rebuilt)
            }
            if (added || snapshot.number > 0) badges.onNotify(key.deliveryKey, snapshot.number)
            log("notification posted pkg=${request.pkg} id=${request.id} actions=${snapshot.actions.size}")
        }.onFailure { log("notify 失败：${it.javaClass.simpleName}") }
    }

    private fun cancel(request: NotificationRequest) {
        val key = scope(request.pkg) ?: return
        runCatching {
            val nm = manager ?: return
            GuestNotificationLedger.get(context).cancel(key, request.tag, request.id, nm::cancel)
            badges.onCancel(key.deliveryKey)
            log("cancel：pkg=${request.pkg} id=${request.id}")
        }
    }

    private fun openIntent(key: GuestNotificationScope): PendingIntent? {
        val engine = ContainerEngine.get(context)
        val app = engine.registry.find(key.pkg, key.instance)?.takeIf { it.userId == key.user } ?: return null
        val launch = app.launchComponent ?: return null
        val index = engine.processSlots.assignExclusive(app.processKey,
            SlotProcesses.indexForInstance(app.instanceId)) ?: return null
        val intent = Intent("${context.packageName}.OPEN_NOTIFICATION.${key.key}").apply {
            if (app.installationId.isNotEmpty()) addCategory("opengbox.notification.${app.installationId}")
            component = SlotProcesses.componentForIndex(context.packageName, index)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(ProxyActivity.EXTRA_PACKAGE, key.pkg)
            putExtra(ProxyActivity.EXTRA_COMPONENT, launch)
            putExtra(ProxyActivity.EXTRA_SLOT, index)
            putExtra(ProxyActivity.EXTRA_INSTANCE, key.instance)
            putExtra(PendingIntentRoute.KEY_USER, key.user)
            putExtra(PendingIntentRoute.KEY_INSTALLATION, app.installationId)
        }
        return PendingIntent.getActivity(context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = manager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "容器通知", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "容器内应用（GMS/推送等）的通知"
            },
        )
    }

    companion object {
        /** getTransactionName 反查时的上限：AIDL 接口方法数不会超过这个量级。 */
        const val MAX_TRANSACTION_CODE = 256

        const val DESCRIPTOR = "android.app.INotificationManager"
        const val SERVICE = "notification"
        const val CHANNEL_ID = "opengbox_container"
    }
}
