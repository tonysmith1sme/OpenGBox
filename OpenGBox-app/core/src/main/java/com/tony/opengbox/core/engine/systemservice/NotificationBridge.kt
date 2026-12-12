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
import com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel
import com.tony.opengbox.core.engine.reflect.*
import com.tony.opengbox.core.engine.servicehook.*
import com.tony.opengbox.core.engine.proxy.*
/**
 * `enqueueNotificationWithTag` 的入参解析（纯逻辑，可 JVM 单测）。
 *
 * AOSP 签名（Android 8–15 稳定）：
 * ```
 * void enqueueNotificationWithTag(String pkg, String opPkg, String tag,
 *                                 int id, Notification notification, int userId)
 * ```
 * 布局：String16 描述符 → String16 pkg → String16 opPkg → String16 tag（可为空）→ int id
 *      → Notification（parcelable，从这里开始）→ int userId。
 */
data class NotificationRequest(
    val pkg: String,
    val opPkg: String?,
    val tag: String?,
    val id: Int,
    /** Notification 在 parcel 里的起点；读取失败为 -1。 */
    val notificationOffset: Int,
) {
    companion object {
        fun parse(bytes: ByteArray): NotificationRequest? = runCatching {
            var pos = 0
            val token = AidlParcel.string16At(bytes, pos) ?: return null
            pos += token.bytes

            val pkg = AidlParcel.string16At(bytes, pos) ?: return null
            pos += pkg.bytes

            val opPkg = AidlParcel.string16At(bytes, pos)
            pos += opPkg?.bytes ?: 4 // 读不出来就当它是 -1（8 字节里的 4 字节 null 标记）

            // tag 可空：Parcel 用 int32 -1 表示 null
            val tagLen = AidlParcel.intAt(bytes, pos)
            val tag: String?
            if (tagLen < 0) {
                pos += 4
                tag = null
            } else {
                val t = AidlParcel.string16At(bytes, pos) ?: return null
                pos += t.bytes
                tag = t.value
            }

            val id = AidlParcel.intAt(bytes, pos)
            pos += 4

            NotificationRequest(
                pkg = pkg.value,
                opPkg = opPkg?.value,
                tag = tag,
                id = id,
                notificationOffset = if (pos + 8 <= bytes.size) pos else -1,
            )
        }.getOrNull()
    }
}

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
    private val guestChannels = HashMap<String, GuestChannel>()

    /** 已经在宿主侧创建过的渠道 id（避免重复 createNotificationChannel）。 */
    private val hostChannels = HashSet<String>()

    private var channelCaptures = 0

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
        3 to "enqueueTextToast",
        4 to "enqueueToast",
        5 to "cancelToast",
        7 to "enqueueNotificationWithTag",
        8 to "cancelNotificationWithTag",
    )

    /** notification 服务上需要接管的方法（code 在运行期从 Stub 常量读取）。 */
    private val handled = listOf(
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
            sniffer = { code, data, reply -> handleChannelCreation(code, data, reply) },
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

    /**
     * 按内容识别 `createNotificationChannel(pkg, opPkg, channel, userId, …)`。
     *
     * 为什么要"按内容"：Android 14+ 把 `TRANSACTION_*` 常量内联了，未知 code 没有名字可查；
     * 但这次调用的 parcel 里有**可识别的 `NotificationChannel` 对象**，能反推出方法。
     *
     * 识别成功就**吞掉这次调用**（转发给系统只会得到"包名与调用方不符"），
     * 并把定义留给 [ensureHostChannel] 在宿主侧重建同名同参数的渠道。
     */
    private fun handleChannelCreation(code: Int, data: Parcel, reply: Parcel?): Boolean {
        // 宿主自己的渠道创建必须放行：否则 ensureHostChannel/ensureChannel 建的渠道
        // 会被自己吞掉，随后 notify() 直接报"渠道不存在"。
        if (parcelMentionsPackage(data, context.packageName)) return false

        val channel = runCatching { parseChannelCreation(data) }.getOrNull() ?: return false
        guestChannels[channel.id] = channel
        channelCaptures++
        if (channelCaptures <= 10) {
            log(
                "通知渠道：捕获 ${channel.id} importance=${channel.importance} " +
                    "name='${channel.name}' sound=${channel.soundUri != null} vib=${channel.vibration}",
            )
        }
        runCatching { reply?.writeNoException() }
        return true
    }

    /**
     * 在 parcel 里"扫"出一个 `NotificationChannel`。
     *
     * 为什么不按固定偏移读：AIDL 头部有 interfaceToken（名字串 + strict-mode 策略 int），
     * 不同版本/不同调用形态下前置参数个数也会变；而 `NotificationChannel` 自带校验条件
     * （id 非空 + importance 在 0..5），逐个 4 字节偏移试探反而更稳。
     * 渠道创建是低频调用（通常只在 `Application.onCreate`），这点扫描成本可以接受。
     */
    private fun parseChannelCreation(data: Parcel): GuestChannel? {
        val bytes = runCatching { data.marshall() }.getOrNull() ?: return null
        val limit = minOf(bytes.size, 512)
        var offset = 0
        while (offset < limit) {
            val parsed = runCatching {
                data.setDataPosition(offset)
                NotificationChannel.CREATOR.createFromParcel(data)
            }.getOrNull()
            if (parsed != null) {
                val id = parsed.id?.takeIf { it.isNotBlank() }
                if (id != null && ChannelMapping.plausibleImportance(parsed.importance)) {
                    return GuestChannel(
                        packageName = "",
                        id = id,
                        name = parsed.name?.toString().orEmpty(),
                        importance = parsed.importance,
                        soundUri = runCatching { parsed.sound?.toString() }.getOrNull(),
                        vibration = runCatching { parsed.shouldVibrate() }.getOrDefault(false),
                        lights = runCatching { parsed.shouldShowLights() }.getOrDefault(false),
                        description = runCatching { parsed.description }.getOrNull(),
                    )
                }
            }
            offset += 4
        }
        return null
    }

    private fun channelKey(pkg: String, channelId: String): String = "$pkg|$channelId"

    /**
     * parcel 里是否出现某个字符串（用来区分"宿主自己的调用"和"guest 的调用"）。
     *
     * 不去按固定偏移读 pkg：AIDL 头部布局随版本/调用形态变化，逐个 4 字节偏移试读字符串
     * 更稳；渠道创建是低频调用，这点成本可接受。
     */
    private fun parcelMentionsPackage(data: Parcel, packageName: String): Boolean {
        val bytes = runCatching { data.marshall() }.getOrNull() ?: return false
        val limit = minOf(bytes.size, 512)
        var offset = 0
        while (offset < limit) {
            val text = runCatching {
                data.setDataPosition(offset)
                data.readString()
            }.getOrNull()
            if (text == packageName) return true
            offset += 4
        }
        return false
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
        post(NotificationRequest(pkg = pkg, opPkg = pkg, tag = null, id = 1, notificationOffset = -1), notification)
    }

    /**
     * 在宿主侧重建（或复用）guest 渠道。
     *
     * @return 宿主渠道 id（发通知时用它）；没抓到定义时用默认参数建一个，
     *         这样**至少做到"一个 guest 渠道 ↔ 一个宿主渠道"**，用户在系统设置里能分开调。
     */
    private fun ensureHostChannel(pkg: String, appLabel: String, guestChannelId: String): String {
        val mapped = ChannelMapping.hostId(pkg, guestChannelId)
        if (mapped in hostChannels) return mapped
        val nm = manager ?: return CHANNEL_ID
        if (Build.VERSION.SDK_INT < 26) return CHANNEL_ID

        val guest = guestChannels[guestChannelId]
        val channel = NotificationChannel(
            mapped,
            ChannelMapping.displayName(appLabel, guest?.name),
            guest?.importance ?: NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            guest?.description?.takeIf { it.isNotBlank() }?.let { description = it }
            guest?.soundUri?.takeIf { it.isNotBlank() }?.let { uri ->
                runCatching { setSound(android.net.Uri.parse(uri), null) }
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

    private fun handle(method: String, data: Parcel, reply: Parcel?): Boolean {        val bytes = runCatching { data.marshall() }.getOrNull() ?: return false
        val request = NotificationRequest.parse(bytes)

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

            "enqueueNotificationWithTag" -> {
                if (request == null) {
                    log("notify 解析失败（size=${bytes.size}），丢弃")
                } else {
                    val notification = readNotification(data, request.notificationOffset)
                    if (notification == null) {
                        log("notify 读不到 Notification 对象（offset=${request.notificationOffset}），丢弃")
                    } else {
                        post(request, notification)
                    }
                }
                reply?.writeNoException()
                true
            }

            "cancelNotificationWithTag" -> {
                // 参数：pkg, tag, id, userId —— 用同一套顺序解析即可拿到 tag/id
                if (request != null) cancel(request)
                reply?.writeNoException()
                true
            }

            else -> false
        }
    }

    private fun readNotification(data: Parcel, offset: Int): Notification? {
        if (offset < 0) return null
        return runCatching {
            data.setDataPosition(offset)
            Notification.CREATOR.createFromParcel(data)
        }.getOrNull()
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
        post(NotificationRequest(pkg = pkg, opPkg = pkg, tag = null, id = id, notificationOffset = -1), notification, ongoing = true)
    }

    /** `stopForeground`：撤掉对应 id 的宿主通知。 */
    fun cancelForeground(pkg: String, id: Int) {
        runCatching {
            manager?.cancel(pkg, id)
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
        val title = snapshot.title
        val text = snapshot.text ?: snapshot.bigText

        val label = runCatching {
            context.packageManager.getApplicationLabel(
                context.packageManager.getApplicationInfo(request.pkg, 0),
            ).toString()
        }.getOrNull() ?: request.pkg

        val pinned = ongoing || snapshot.ongoing

        // 渠道：guest 有自建渠道就映射到宿主同名渠道（重要度/声音跟着走），
        // 没有就退到容器默认渠道。这样"一个 guest 渠道 ↔ 一个宿主渠道"，
        // 用户在系统设置里能按渠道单独调。
        val guestChannelId = if (Build.VERSION.SDK_INT >= 26) {
            runCatching { notification.channelId }.getOrNull()
        } else {
            null
        }
        val hostChannelId = if (Build.VERSION.SDK_INT >= 26 && !guestChannelId.isNullOrBlank()) {
            ensureHostChannel(request.pkg, label, guestChannelId)
        } else {
            CHANNEL_ID
        }

        val builder = if (Build.VERSION.SDK_INT >= 26) {
            build26(title ?: label, text, hostChannelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context).setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(title ?: label)
                .setContentText(text)
        }

        builder
            .setContentTitle(title ?: label)
            .setContentText(text)
            .setOngoing(pinned)
            .setAutoCancel(!pinned)

        // 富文本/副标题/进度：这三样是"通知看不出来是同一个应用"的主因，能搬就搬
        snapshot.bigText?.let { big ->
            if (Build.VERSION.SDK_INT >= 16) builder.setStyle(Notification.BigTextStyle().bigText(big))
        }
        snapshot.subText?.let { builder.setSubText(it) }
        if (snapshot.progressMax > 0) {
            builder.setProgress(snapshot.progressMax, snapshot.progress, snapshot.indeterminate)
        }
        if (snapshot.number > 0) builder.setNumber(snapshot.number)
        snapshot.category?.let { builder.setCategory(it) }

        // 点击目标：guest 的 PendingIntent 在创建阶段已被 AmHook 改写成本容器页，
        // 所以这里直接复用 —— 点下去会带着 guest 原来的 Intent 回到容器。
        builder.setContentIntent(snapshot.contentIntent ?: openIntent(request.pkg))

        // 按钮：同理复用改写后的 PendingIntent；图标用系统资源（guest 的资源 id 在宿主里无效）
        snapshot.actions.forEach { action ->
            val titleText = action.title.ifBlank { "打开" }
            val pi = action.intent
            if (pi != null) {
                runCatching {
                    builder.addAction(android.R.drawable.ic_menu_more, titleText, pi)
                }
            }
        }

        // 角标数字：优先用 guest 自己设的 number，没有就按"该应用当前通知数"计
        runCatching {
            badges.onNotify(request.pkg, snapshot.number)
        }

        if (Build.VERSION.SDK_INT >= 26) {
            builder.setChannelId(hostChannelId)
        }

        runCatching {
            nm.notify(request.pkg, request.id, builder.build())
            log(
                "notify → 宿主通知栏：pkg=${request.pkg} title=${title ?: label}" +
                    " channel=$hostChannelId actions=${snapshot.actions.size} progress=${snapshot.progressMax}" +
                    (if (snapshot.contentIntent != null) " 点击带目标" else " 点击无目标"),
            )
        }.onFailure { log("notify 失败：${it.javaClass.simpleName}: ${it.message}") }
    }

    private fun cancel(request: NotificationRequest) {
        runCatching {
            manager?.cancel(request.pkg, request.id)
            badges.onCancel(request.pkg)
            log("cancel：pkg=${request.pkg} id=${request.id}")
        }
    }

    private fun build26(title: String, text: String?, channelId: String = CHANNEL_ID): Notification.Builder {
        val b = Notification.Builder(context, channelId)
        b.setSmallIcon(android.R.drawable.stat_notify_chat)
        b.setContentTitle(title)
        if (text != null) b.setContentText(text)
        return b
    }

    /** 点击通知 → 打开对应 guest 的容器页。 */
    private fun openIntent(pkg: String): PendingIntent {
        val intent = Intent(context, ProxyActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(ProxyActivity.EXTRA_PACKAGE, pkg)
        }
        return PendingIntent.getActivity(
            context,
            pkg.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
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
