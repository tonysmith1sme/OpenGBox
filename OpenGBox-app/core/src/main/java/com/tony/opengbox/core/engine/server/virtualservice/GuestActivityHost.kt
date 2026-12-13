package com.tony.opengbox.core.engine.server.virtualservice

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import android.os.IBinder
import android.view.View
import android.view.ViewGroup
import com.tony.opengbox.core.engine.model.InstalledApp
import dalvik.system.PathClassLoader
import java.io.File
import java.lang.reflect.Method
import com.tony.opengbox.core.engine.client.*
import com.tony.opengbox.core.engine.context.*
import com.tony.opengbox.core.engine.client.*
import com.tony.opengbox.core.engine.proxy.*
import com.tony.opengbox.core.engine.gms.proxy.*
import com.tony.opengbox.core.engine.trace.*
import com.tony.opengbox.core.engine.trace.*
import com.tony.opengbox.core.engine.trace.*
import com.tony.opengbox.core.engine.trace.*
import com.tony.opengbox.core.engine.utils.antidetect.*
import com.tony.opengbox.core.engine.gms.compat.*

/**
 * M2 核心：把容器库里的 guest Activity **真的跑起来**。
 *
 * 做法（不依赖任何 Hook 框架）：
 * 1. `PathClassLoader` 加载 guest APK；
 * 2. `new AssetManager + addAssetPath` 为 guest 建独立 `Resources`；
 * 3. 反射调用 `Activity.attach(...)`，把 guest 挂到我们伪造的 [GuestContext] 上；
 * 4. 手动驱动 `onCreate/onStart/onResume`，再把 guest 的 `decorView` 嵌进代理页。
 *
 * 这是"单 Activity 跑通"的最小闭环；M2 后续会换成 Instrumentation 注入 + PMS/AMS Hook，
 * 以支持 `startActivity` 跳转、Service、Provider 等完整组件模型。
 */
class GuestActivityHost(private val host: Activity) {

    /** 键盘事件计数（日志限流）。 */
    private var keyEvents = 0

    /** 等待分发 AttachInfo 的 guest 视图（宿主 onResume 后处理）。 */
    private var pendingAttachView: android.view.View? = null

    /** 真实窗口模式（实验）：把 guest decor 挂到宿主的 WindowManager 上。 */
    private var realDialog: android.app.Dialog? = null

    data class Outcome(
        val ok: Boolean,
        val message: String,
        val steps: List<String>,
    )

    private var guest: Activity? = null
    private var guestContext: GuestContext? = null
    private var guestApplication: android.app.Application? = null

    /** 当前页的渲染视图（SurfaceView 桥需要它来定位图层）。 */
    private var renderView: GuestRenderView? = null
    private val steps = mutableListOf<String>()

    /** 供代理页实时展示的日志（bindService/startActivity/策略命中）。 */
    // ---- 结果回传与启动模式（R24：接进宿主链路） ----

    /** 结果回传路由：requestCode 编全局号、回传时解码到发起实例。 */
    private val resultRouter = ActivityResultRouter()

    /** 登记一次 guest 的 forResult 请求，返回应下发给宿主的全局 requestCode。 */
    fun registerForResult(instanceKey: String, guestRequestCode: Int): Int =
        resultRouter.register(instanceKey, guestRequestCode)

    /** 宿主回调到达：取出待回传信息（取出即消费，避免重复投递）。 */
    fun takePendingResult(globalRequestCode: Int): ActivityResultRouter.Pending? =
        resultRouter.consume(globalRequestCode)

    /** 页面销毁：丢弃该实例所有待回传结果。 */
    fun dropPendingResults(instanceKey: String): Int = resultRouter.dropInstance(instanceKey)

    /** 待回传数量（诊断用）。 */
    fun pendingResultCount(): Int = resultRouter.size()
    /**
     * 把结果交给 guest Activity 的 `onActivityResult`（R25）。
     *
     * 用反射调用：guest 的 `onActivityResult` 是 protected，且不同 androidx 版本签名一致，
     * 这里不依赖任何编译期类型，直接按名字+参数类型找方法。
     */
    fun dispatchResult(guestRequestCode: Int, resultCode: Int, data: android.content.Intent?): Boolean {
        val activity = guest ?: return false
        val method = runCatching {
            android.app.Activity::class.java.getDeclaredMethod(
                "onActivityResult",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                android.content.Intent::class.java,
            )
        }.getOrNull() ?: return false
        method.isAccessible = true
        method.invoke(activity, guestRequestCode, resultCode, data)
        logLine("onActivityResult($guestRequestCode, $resultCode)")
        return true
    }

    /**
     * 把配置变更（横竖屏、密度、语言…）交给 guest 的 `onConfigurationChanged`。
     *
     * 之前 ProxyActivity 没有声明 `configChanges`，转屏会重建 Activity，
     * guest 页面整体重置；现在由宿主接住配置变更再转发给 guest。
     */
    fun dispatchConfigurationChanged(newConfig: android.content.res.Configuration): Boolean {
        val activity = guest ?: return false
        return runCatching {
            activity.onConfigurationChanged(newConfig)
            // guest 的视图树也要重新测量，否则会沿用旧尺寸
            activity.window?.decorView?.requestLayout()
            logLine("onConfigurationChanged(orientation=${newConfig.orientation})")
            true
        }.onFailure { logLine("onConfigurationChanged 失败：${it.javaClass.simpleName}") }
            .getOrDefault(false)
    }

    /** 是否对话框形态（`android:windowIsFloating=true`，`Theme.Dialog` 家族都带）。 */    private fun isFloatingTheme(activity: android.app.Activity): Boolean = runCatching {
        val attrs = intArrayOf(android.R.attr.windowIsFloating)
        val ta = activity.theme.obtainStyledAttributes(attrs)
        try {
            ta.getBoolean(0, false)
        } finally {
            ta.recycle()
        }
    }.getOrDefault(false)

    /**
     * 画中画状态变化 → guest 的 `onPictureInPictureModeChanged`。
     *
     * guest 拿不到系统回调（它的窗口不在 WMS 里），只能由宿主页转达；
     * 应用通常在这里切"小窗 UI"/暂停视频控件。
     */
    fun dispatchPipModeChanged(isInPip: Boolean, newConfig: android.content.res.Configuration): Boolean {
        val activity = guest ?: return false
        return runCatching {
            val method = android.app.Activity::class.java.declaredMethods.firstOrNull {
                it.name == "onPictureInPictureModeChanged" && it.parameterTypes.size == 2
            }
            if (method != null) {
                method.isAccessible = true
                val args = method.parameterTypes.map { type ->
                    when {
                        type == Boolean::class.javaPrimitiveType -> isInPip
                        type == android.content.res.Configuration::class.java -> newConfig
                        else -> null
                    }
                }.toTypedArray()
                method.invoke(activity, *args)
            } else {
                // 旧版本只有单参重载
                val single = android.app.Activity::class.java.declaredMethods.firstOrNull {
                    it.name == "onPictureInPictureModeChanged" && it.parameterTypes.size == 1
                }
                single?.isAccessible = true
                single?.invoke(activity, isInPip)
            }
            activity.window?.decorView?.requestLayout()
            logLine("onPictureInPictureModeChanged($isInPip)")
            true
        }.onFailure { logLine("onPictureInPictureModeChanged 失败：${it.javaClass.simpleName}") }
            .getOrDefault(false)
    }

    /** 把新 Intent 交给 guest 的 `onNewIntent`（launchMode 复用路径）。 */
    fun dispatchNewIntent(intent: android.content.Intent): Boolean {
        val activity = guest ?: return false
        val method = runCatching {
            android.app.Activity::class.java.getDeclaredMethod(
                "onNewIntent",
                android.content.Intent::class.java,
            )
        }.getOrNull() ?: return false
        method.isAccessible = true
        intent.setExtrasClassLoader(activity.classLoader)
        @Suppress("DEPRECATION")
        val original = intent.getParcelableExtra<Intent>("opengbox.extra.original_intent")
            ?: intent.getStringExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_ORIGINAL_URI)
                ?.let { Intent.parseUri(it, Intent.URI_INTENT_SCHEME) }
            ?: intent
        original.setExtrasClassLoader(activity.classLoader)
        // Android does not replace Activity.getIntent automatically on onNewIntent.
        method.invoke(activity, original)
        logLine("onNewIntent(${intent.component?.className})")
        return true
    }


    /**
     * 本次启动该新建还是复用（guest 的 launchMode 由容器解释）。
     *
     * @param launchModeRaw guest ActivityInfo.launchMode（0..3）
     */
    fun launchDecision(
        launchModeRaw: Int,
        atTop: Boolean,
        inStack: Boolean,
        allowReuse: Boolean = true,
    ): ActivityRelaunchPolicy.Decision = ActivityRelaunchPolicy.decide(
        mode = ActivityRelaunchPolicy.LaunchMode.of(launchModeRaw),
        atTop = atTop,
        inStack = inStack,
        allowReuse = allowReuse,
    )
    fun diagnostics(): List<String> = synchronized(steps) { steps.toList() }

    private fun logLine(message: String) {
        synchronized(steps) { steps += message }
    }

    fun start(
        app: InstalledApp,
        container: ViewGroup,
        componentOverride: String? = null,
        originalIntentUri: String? = null,
        originalIntentEnvelope: Intent? = null,
        /** 强制按"对话框"形态布局（调试自检用；正常由 guest 主题的 windowIsFloating 决定）。 */
        forceFloating: Boolean = false,
    ): Outcome {
        steps.clear()
        val apk = File(app.apkPath)
        if (!apk.isFile) return fail("APK 不存在：${app.apkPath}")

        // 启动组件优先实时解析 manifest 里的 MAIN+LAUNCHER：
        // 注册表里的 launchComponent 是安装时用启发式算的，microG Services 那类
        // 用 activity-alias 声明入口的 APK 会算错（曾经落到 PlacePickerActivity）。
        val resolved = com.tony.opengbox.core.installer.ManifestLauncher.resolve(apk)
        val component = componentOverride?.takeIf { it.isNotBlank() }
            ?: resolved.component
            ?: app.launchComponent
            ?: return fail("该 APK 没有可启动的 Activity")
        logLine("启动组件：$component（${resolved.note}）")
        // 兼容只有类名的形式（AmHook 路由时可能只带类名，例如
        // org.microg.vending.ui.WorkAppsActivity）：用自身包名补齐
        val cn = ComponentName.unflattenFromString(component)
            ?: runCatching { ComponentName(app.packageName, component.removePrefix(".")) }.getOrNull()
            ?: return fail("组件名无法解析：$component")

        return runCatching {
            val engine = com.tony.opengbox.core.ContainerEngine.get(host)

            // 1) 应用级实例（存储/native 库/ClassLoader/Resources/Application，Activity 与 Service 共享）
            val instance = GuestAppRuntime.get(app, host) { logLine(it) }
            logLine("ClassLoader: ${instance.loader.javaClass.simpleName}")
            guestContext = instance.context
            // Service 宿主：让 guest 的 Context.bindService 能打到容器内的 microG 等服务
            instance.context.serviceHost = engine.services

            // 位置 / 运营商伪造自检：**站在 guest 的 Context 上**读一遍，
            // 结果直接进容器页诊断信息与 engine.log（不用真机跑定位应用也能看到接管与否）。
            runCatching {
                instance.context.spoofStatus().forEach { steps += it }
                // 机型注入自检：读的是**本进程**的 Build（applyBuild 已经改过它）
                steps += "机型自检：Build=${android.os.Build.BRAND}/${android.os.Build.MANUFACTURER}/" +
                    "${android.os.Build.MODEL} device=${android.os.Build.DEVICE}"
                val lm = instance.context.getSystemService(Context.LOCATION_SERVICE)
                    as? android.location.LocationManager
                if (lm != null) {
                    val provider = android.location.LocationManager.GPS_PROVIDER
                    val last = runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
                    steps += "位置自检：gps enabled=${runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)} " +
                        "last=${last?.latitude},${last?.longitude}"
                } else {
                    steps += "位置自检：拿不到 LocationManager"
                }
                val tm = instance.context.getSystemService(Context.TELEPHONY_SERVICE)
                    as? android.telephony.TelephonyManager
                if (tm != null) {
                    @Suppress("DEPRECATION", "HardwareIds")
                    val imei = runCatching { tm.deviceId }.getOrNull()
                    @Suppress("DEPRECATION", "HardwareIds")
                    val imsi = runCatching { tm.subscriberId }.getOrNull()
                    @Suppress("DEPRECATION")
                    val state = runCatching { tm.simState }.getOrDefault(-1)
                    steps += "运营商自检：numeric=${tm.networkOperator} name=${tm.networkOperatorName} " +
                        "sim=$state imei=$imei imsi=$imsi"
                } else {
                    steps += "运营商自检：拿不到 TelephonyManager"
                }
                // WiFi / 存储：走 guest 自己的 Context，验证伪造值确实到达应用 API
                runCatching {
                    val wm = instance.context.getSystemService(Context.WIFI_SERVICE)
                        as? android.net.wifi.WifiManager
                    if (wm != null) {
                        val scanTry = runCatching { wm.scanResults?.size ?: -1 }
                        val scans = scanTry.getOrDefault(-1)
                        val configured = runCatching { wm.configuredNetworks?.size ?: -1 }.getOrDefault(-1)
                        val enabled = runCatching { wm.isWifiEnabled }.getOrDefault(false)
                        steps += "WiFi 自检：enabled=$enabled 扫描结果=$scans 已保存网络=$configured" +
                            "（伪造生效时应为 0）"
                        scanTry.exceptionOrNull()?.let {
                            steps += "WiFi 自检异常：${it.javaClass.simpleName}: ${it.message}"
                        }
                        // 服务层自检：看 wifi 服务是否已换成我们的本地代理
                        runCatching {
                            val sm = Class.forName("android.os.ServiceManager")
                            val binder = sm.getMethod("getService", String::class.java)
                                .invoke(null, "wifi") as? android.os.IBinder
                            val local = binder?.queryLocalInterface("android.net.wifi.IWifiManager")
                            steps += "服务层自检[wifi]：binder=${binder?.javaClass?.simpleName} 本地接口=${local != null}"
                        }.onFailure { steps += "服务层自检[wifi]失败：${it.javaClass.simpleName}" }
                    } else {
                        steps += "WiFi 自检：拿不到 WifiManager"
                    }
                    val sm = instance.context
                        .getSystemService(android.app.usage.StorageStatsManager::class.java)
                    if (sm != null) {
                        val uuid = android.os.storage.StorageManager.UUID_DEFAULT
                        val total = runCatching { sm.getTotalBytes(uuid) }.getOrNull()
                        val free = runCatching { sm.getFreeBytes(uuid) }.getOrNull()
                        steps += "存储自检：total=${total?.let { it / GiB }}GiB free=${free?.let { it / GiB }}GiB" +
                            "（伪造生效时应为 64GiB 配额）"
                    } else {
                        steps += "存储自检：拿不到 StorageStatsManager"
                    }
                    // 网络：SSID（extraInfo）应为空，网络枚举应收敛
                    val cm = instance.context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                        as? android.net.ConnectivityManager
                    if (cm != null) {
                        val info = runCatching { cm.activeNetworkInfo }.getOrNull()
                        val extra = runCatching { info?.extraInfo }.getOrNull()
                        val all = runCatching { cm.allNetworks?.size ?: -1 }.getOrDefault(-1)
                        val active = runCatching { cm.activeNetwork != null }.getOrDefault(false)
                        steps += "网络自检：connected=${info?.isConnected} type=${info?.typeName} " +
                            "extraInfo=${if (extra.isNullOrBlank()) "空（已抹掉）" else "有值"} " +
                            "网络数=$all 活动网络=$active"
                    } else {
                        steps += "网络自检：拿不到 ConnectivityManager"
                    }
                    // 剪贴板：容器内可写可读，且不落到宿主
                    val clip = instance.context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                        as? android.content.ClipboardManager
                    if (clip != null) {
                        val beforeText = runCatching {
                            clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                        }.getOrNull()
                        val before = clip.primaryClip?.itemCount ?: 0
                        val marker = "container-only:" + instance.app.packageName
                        runCatching {
                            clip.setPrimaryClip(
                                android.content.ClipData.newPlainText("opengbox-probe", marker),
                            )
                        }
                        val afterText = runCatching {
                            clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                        }.getOrNull()
                        steps += "剪贴板自检：写入后读取=${if (afterText == marker) "成功" else "失败"}（写入前 $before 项）"
                        // 跨进程共享的判据：读到的内容不是本应用写的（说明是另一个槽位进程写的）
                        val shared = !beforeText.isNullOrBlank() && beforeText != marker
                        steps += "剪贴板自检：跨进程共享=${if (shared) "是（读到 $beforeText）" else "否（读不到其它容器应用的内容）"}"
                        steps += com.tony.opengbox.core.engine.spoof.SpoofRuntime.clipboardState()
                        // 服务层判据（Android 10+ 读剪贴板受前台限制，内容不可靠）：
                        // guest 进程里 clipboard 必须已经是本地代理，宿主进程才应该还是真实 binder
                        runCatching {
                            val sm = Class.forName("android.os.ServiceManager")
                            val binder = sm.getMethod("getService", String::class.java)
                                .invoke(null, "clipboard") as? android.os.IBinder
                            val local = binder?.queryLocalInterface("android.content.IClipboard")
                            steps += "服务层自检[clipboard]：binder=${binder?.javaClass?.simpleName} " +
                                "本地代理=${local != null}"
                        }.onFailure { steps += "服务层自检[clipboard]失败：${it.javaClass.simpleName}" }
                    } else {
                        steps += "剪贴板自检：拿不到 ClipboardManager"
                    }
                }.onFailure { steps += "WiFi/存储自检失败：${it.javaClass.simpleName}" }
                // 直接验"服务层代理"是否生效：绕过 TelephonyManager 自己的早退逻辑
                // （getDeviceId→getImei→getDefaultDataSubscriptionId 在无数据卡时会先返回 null）。
                runCatching {
                    val sm = Class.forName("android.os.ServiceManager")
                    val get = sm.getMethod("getService", String::class.java)
                    listOf("phone" to "com.android.internal.telephony.ITelephony").forEach { (svc, desc) ->
                        val binder = get.invoke(null, svc) as? android.os.IBinder
                        val local = binder?.queryLocalInterface(desc)
                        steps += "服务层自检[$svc]：binder=${binder?.javaClass?.simpleName} 本地接口=${local != null}"
                        if (local != null) {
                            val method = local.javaClass.methods.firstOrNull {
                                it.name == "getDeviceId" && it.parameterTypes.size == 1
                            }
                            val value = runCatching { method?.invoke(local, "com.google.android.gms") }.getOrNull()
                            steps += "  ITelephony.getDeviceId()=$value"
                        }
                    }
                }.onFailure { steps += "服务层自检失败：${it.javaClass.simpleName}" }
            }.onFailure { steps += "伪造自检失败：${it.javaClass.simpleName}: ${it.message}" }

            val clazz = instance.loader.loadClass(cn.className)
            logLine("已加载 ${cn.className}")

            // 2) 实例化 + attach
            val typedOriginal = originalIntentEnvelope?.let { envelope ->
                envelope.setExtrasClassLoader(instance.loader)
                @Suppress("DEPRECATION")
                envelope.getParcelableExtra<Intent>("opengbox.extra.original_intent")
            }
            val intent = typedOriginal?.let { Intent(it).setComponent(cn) }
                ?: buildGuestIntent(cn, originalIntentUri)
            intent.setExtrasClassLoader(instance.loader)
            val activity = instance.componentFactory.activity(instance.loader, cn.className, intent)
            val info = findActivityInfo(apk, cn) ?: ActivityInfo().apply {
                packageName = app.packageName
                name = cn.className
            }
            info.applicationInfo?.apply { instance.fillApplicationInfo(this) }
            info.packageName = app.packageName

            guestApplication = instance.application.also {
                logLine("guest Application: ${it.javaClass.name}")
            }
            // guest 进程的容错网：后台线程的"资源找不到 / RemoteException"不该把整个容器
            // 进程带走（Play Store 取图标失败 → SIGKILL → 容器页被 finish → 首页永远转圈）。
            runCatching {
                com.tony.opengbox.core.engine.client.GuestCrashGuard.install { line -> logLine(line) }
            }.onFailure { logLine("容错网安装失败：${it.javaClass.simpleName}") }
            logLine(
                "容错网：当前默认处理器=" +
                    (Thread.getDefaultUncaughtExceptionHandler()?.javaClass?.name ?: "null"),
            )
            // 资源自检：Play Store 首页崩在 AVG 的 animator 资源上（getAnimation 取不到），
            // 这里用**guest 进程里真正在用的那份 Resources** 复现一次。
            runCatching {
                val r = activity.resources
                val anim = runCatching { r.getAnimation(0x7f0800e6); "ok" }
                    .getOrElse { "${it.javaClass.simpleName}:${it.message}" }
                val draw = runCatching { r.getDrawable(0x7f08031b, activity.theme); "ok" }
                    .getOrElse { "${it.javaClass.simpleName}:${it.message}" }
                val names = runCatching { r.getResourceName(0x7f0800e6) }
                    .getOrElse { "${it.javaClass.simpleName}" }
                logLine(
                    "资源自检：getAnimation=$anim getDrawable=$draw name=$names " +
                        "cfg=${r.configuration}",
                )
            }.onFailure { logLine("资源自检异常：${it.javaClass.simpleName}") }
            // 给 Activity 一个"面向系统"的 Context：getPackageName 返回宿主包名，
            // 否则 Toast/窗口的 "包名↔UID" 校验必然失败（tolerated.log 实测）。
            attach(activity, instance.context, info, intent)

            // 资源自检 + 时间序列采样：Play Store 首页崩在 AVG 的 animator 资源上
            // （`Resources.getAnimation(0x7f0800e6)` 取不到），而 attach 时刻同一份 Resources
            // 是读得到的 —— 说明是**运行过程中**变了。这里持续采样，把"变坏的时刻"和当时的
            // 配置/实例身份打出来，才能定位是谁动了它。
            runCatching {
                val r = activity.resources
                val anim = runCatching { r.getAnimation(0x7f0800e6); "ok" }
                    .getOrElse { "${it.javaClass.simpleName}:${it.message}" }
                val draw = runCatching { r.getDrawable(0x7f08031b, activity.theme); "ok" }
                    .getOrElse { "${it.javaClass.simpleName}:${it.message}" }
                val name = runCatching { r.getResourceName(0x7f0800e6) }
                    .getOrElse { "${it.javaClass.simpleName}" }
                logLine("资源自检：getAnimation=$anim getDrawable=$draw name=$name")
                startResourceWatch(activity)
            }.onFailure { logLine("资源自检异常：${it.javaClass.simpleName}: ${it.message}") }

            // 兜底：mInstrumentation 为 null 时 guest 的 startActivity 会 NPE
            // （android.app.Instrumentation.execStartActivity ... on a null object reference）
            runCatching {
                val f = Activity::class.java.getDeclaredField("mInstrumentation")
                f.isAccessible = true
                if (f.get(activity) == null) {
                    val fallback = hostInstrumentation() ?: Instrumentation()
                    f.set(activity, fallback)
                    steps += "mInstrumentation 兜底注入：" + fallback.javaClass.simpleName
                } else {
                    steps += "mInstrumentation 已就位"
                }
            }.onFailure { steps += "mInstrumentation 注入失败：" + it.javaClass.simpleName }
            steps += "attach: ${activity.javaClass.simpleName}"

            // 主题必须在 guest 的 onCreate 之前就落到 Activity 上：
            // AppCompatActivity 会校验 "You need to use a Theme.AppCompat theme"，
            // 校验用的是 `activity.getTheme()`，未设主题时拿到的是宿主默认主题。
            // manifest 里没给该组件写 theme 时回退到 application 级的 theme。
            val themeRes = info.theme.takeIf { it != 0 }
                ?: runCatching {
                    host.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
                        ?.applicationInfo?.theme
                }.getOrNull()?.takeIf { it != 0 }
                ?: 0
            if (themeRes != 0) {
                val err = runCatching { activity.setTheme(themeRes) }.exceptionOrNull()
                steps += "主题：0x${Integer.toHexString(themeRes)}" +
                    (err?.let { "（setTheme 失败：${it.javaClass.simpleName}）" } ?: "")
            } else {
                steps += "主题：manifest 未声明（沿用可用主题）"
            }



            // 5) 生命周期
            // guest 首次进入系统服务时，可能因"调用方身份"被系统拒绝（真机典型：
            // NotificationManagerService.checkCallerIsSameApp → Toast 抛 RemoteException）。
            // 这类失败属于容器环境固有落差，不该让整页失败——记录并继续，交由
            // notification 服务改写（NotificationBridge）逐步收敛。
            // uid 数据面：guest 通过 PackageManager 看到的 uid 必须是伪造值，
            // 否则应用一比对就知道自己和宿主同 uid（多开最典型的特征）。
            runCatching {
                val info = activity.packageManager.getApplicationInfo(activity.packageName, 0)
                steps += "uid 数据面：getApplicationInfo().uid=${info.uid}" +
                    "（进程真实 uid=${android.os.Process.myUid()}）"
            }.onFailure { steps += "uid 数据面：查询失败（${it.javaClass.simpleName}）" }

            // 签名伪装诊断：走 GET_SIGNING_CERTIFICATES 这条路，确认 signingInfo 也被换了
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    val pi = activity.packageManager.getPackageInfo(
                        activity.packageName,
                        android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES,
                    )
                    val signers = pi.signingInfo?.apkContentsSigners
                    val sha1 = signers?.firstOrNull()?.let { sig ->
                        java.security.MessageDigest.getInstance("SHA-1")
                            .digest(sig.toByteArray())
                            .joinToString("") { "%02x".format(it) }
                    }
                    steps += "签名伪装：signingInfo=${pi.signingInfo != null} " +
                        "signers=${signers?.size ?: 0} sha1=${sha1 ?: "null"} " +
                        "note=${com.tony.opengbox.core.engine.gms.spoof.SigningInfoSpoof.lastNote}"
                }
            }.onFailure { steps += "签名伪装：查询失败（${it.javaClass.simpleName}）" }

            // 批量查询路径也要验：getInstalledPackages 是应用最常用来"扫全部包签名"的入口
            runCatching {
                @Suppress("DEPRECATION")
                val list = activity.packageManager.getInstalledPackages(
                    android.content.pm.PackageManager.GET_SIGNATURES,
                )
                fun sha1(sig: android.content.pm.Signature?): String? = sig?.let {
                    java.security.MessageDigest.getInstance("SHA-1")
                        .digest(it.toByteArray())
                        .joinToString("") { b -> "%02x".format(b) }
                }
                val gms = list.firstOrNull { it.packageName == "com.google.android.gms" }
                val vending = list.firstOrNull { it.packageName == "com.android.vending" }
                steps += "签名伪装(批量)：共 ${list?.size ?: 0} 个包 " +
                    "gms=${gms?.let { sha1(it.signatures?.firstOrNull()) } ?: "不在列表"} " +
                    "vending=${vending?.let { sha1(it.signatures?.firstOrNull()) } ?: "不在列表"}"
            }.onFailure { steps += "签名伪装(批量)：查询失败（${it.javaClass.simpleName}）" }

            // 包/版本伪装诊断：vending 必须报"系统级且被商店更新过"的版本，而不是 microG 的 0.x
            runCatching {
                @Suppress("DEPRECATION")
                val vending = activity.packageManager.getPackageInfo("com.android.vending", 0)
                val gms = activity.packageManager.getPackageInfo("com.google.android.gms", 0)
                val flags = vending.applicationInfo?.flags ?: 0
                val isSystem =
                    (flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                val isUpdated =
                    (flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                steps += "包伪装：vending=${vending.versionName}(${vending.longVersionCode}) " +
                    "sys=$isSystem updated=$isUpdated / gms=${gms.versionName}(${gms.longVersionCode})"
            }.onFailure { steps += "包伪装：查询失败（${it.javaClass.simpleName}）" }

            // 属性伪装的实际效果：走 SystemProperties.get → libart 的
            // __system_property_get（已被 PLT/GOT hook 改写）→ 应读到伪造/屏蔽后的值
            runCatching {
                val sp = Class.forName("android.os.SystemProperties")
                val get = sp.getMethod("get", String::class.java)
                @Suppress("UNCHECKED_CAST")
                val miuiCode = get.invoke(null, "ro.miui.ui.version.code") as String
                @Suppress("UNCHECKED_CAST")
                val emui = get.invoke(null, "ro.build.version.emui") as String
                @Suppress("UNCHECKED_CAST")
                val selinux = get.invoke(null, "ro.build.selinux") as String
                // 同时用 native 侧读一遍（不经过 art 的缓存），两者应一致
                val nativeMiui = com.tony.opengbox.core.engine.jni.NativeIo
                    .readProp("ro.miui.ui.version.code")
                steps += "属性伪装(Java)：miui.code='${miuiCode}' emui='${emui}' " +
                    "selinux='${selinux}'"
                steps += "属性伪装(native)：miui.code='${nativeMiui}'"
            }.onFailure { steps += "属性伪装：读取失败（${it.javaClass.simpleName}）" }

            // uid 伪造的实际效果：直接问 libc，而不是 Java 层的缓存值
            runCatching {
                val libc = System.loadLibrary("c").let { null }
                val os = Class.forName("android.system.Os")
                val getuid = os.getMethod("getuid")
                val real = getuid.invoke(null) as Int
                steps += "uid 伪装：Os.getuid()=$real"
            }.onFailure { steps += "uid 伪装：读取失败（${it.javaClass.simpleName}）" }

            // 网络黑名单自检：起一个本地监听端口，对比"拦截前/拦截后"的 connect 结果。
            // 只看"连不上"是不够的 —— 端口没开本来就连不上，必须有一个能连通的基线。
            runCatching {
                val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
                try {
                    val port = server.localPort
                    val before = com.tony.opengbox.core.engine.jni.NativeIo.testConnect("127.0.0.1", port)
                    val added = com.tony.opengbox.core.engine.jni.NativeIo.blockCidr("127.0.0.0/8")
                    val after = com.tony.opengbox.core.engine.jni.NativeIo.testConnect("127.0.0.1", port)
                    val count = com.tony.opengbox.core.engine.jni.NativeIo.blockedCidrCount()
                    com.tony.opengbox.core.engine.jni.NativeIo.clearBlockedCidrs()
                    steps += "网络黑名单：拦截前 errno=$before（0=连通）→ 下发=$added " +
                        "规则数=$count 拦截后 errno=$after（111=ECONNREFUSED 即已拦）"
                } finally {
                    runCatching { server.close() }
                }
            }.onFailure { steps += "网络黑名单：自检失败（${it.javaClass.simpleName}）" }

            // 路径 hide 自检：同一个目录，隐藏前后各列一次
            runCatching {
                val dir = java.io.File("/storage/emulated/0/Android/data/${activity.packageName}")
                dir.mkdirs()
                val marker = java.io.File(dir, "opengbox-hidden-test")
                marker.writeText("x")
                val listedBefore = dir.list()?.contains("opengbox-hidden-test") == true
                val added = com.tony.opengbox.core.engine.jni.NativeIo
                    .addHideName("opengbox-hidden-test")
                val listedAfter = dir.list()?.contains("opengbox-hidden-test") == true
                val stillOpenable = marker.exists()
                com.tony.opengbox.core.engine.jni.NativeIo.clearHideNames()
                marker.delete()
                steps += "路径 hide：隐藏前可见=$listedBefore 下发=$added " +
                    "隐藏后可见=$listedAfter（应为 false）文件仍可 stat=$stillOpenable"
            }.onFailure { steps += "路径 hide：自检失败（${it.javaClass.simpleName}）" }

            // /proc 伪造自检：cmdline 真实值是宿主进程名，伪装后应是 guest 包名
            runCatching {
                fun readCmdline(): String {
                    val bytes = java.io.File("/proc/self/cmdline").readBytes()
                    val end = bytes.indexOf(0.toByte()).let { if (it < 0) bytes.size else it }
                    return String(bytes, 0, end)
                }
                val before = readCmdline()
                val set = com.tony.opengbox.core.engine.jni.NativeIo
                    .setFakeCmdline(activity.packageName)
                val after = readCmdline()
                steps += "proc 伪造：cmdline 伪装前='$before' 下发=$set 伪装后='$after'"
                steps += "frida 隐藏：开关=${com.tony.opengbox.core.engine.jni.NativeIo.isFridaHide()}"
            }.onFailure { steps += "proc 伪造：自检失败（${it.javaClass.simpleName}）" }

            // AMS 方法直方图：guest 到底经过代理调了哪些方法（判断 provider 解析是否走框架）
            runCatching {
                val hook = com.tony.opengbox.core.ContainerEngine.get(activity).amHookTopMethods()
                if (hook.isNotBlank()) steps += "AMS 方法直方图：$hook"
            }.onFailure { steps += "AMS 直方图失败：${it.javaClass.simpleName}" }

            // 权限应答自检：容器内应当一律授予（短信/通话类透传宿主）
            runCatching {
                @Suppress("DEPRECATION")
                val perms = listOf(
                    "android.permission.CAMERA",
                    "android.permission.ACCESS_FINE_LOCATION",
                    "android.permission.POST_NOTIFICATIONS",
                    "android.permission.READ_CONTACTS",
                    "android.permission.READ_EXTERNAL_STORAGE",
                    "android.permission.RECORD_AUDIO",
                    "android.permission.SEND_SMS",
                )
                val line = perms.joinToString(" ") { p ->
                    val ok = activity.checkSelfPermission(p) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    val short = p.substringAfterLast('.')
                    "$short=${if (ok) "Y" else "N"}"
                }
                steps += "权限应答：$line"
            }.onFailure { steps += "权限应答：自检失败（${it.javaClass.simpleName}）" }

            // 跨应用 provider 自检：Play Store 的 Application.onCreate 会读 GServices，
            // provider 在 microG 的进程里，这里验证"按需引导到本进程"是否真的生效。
            runCatching {
                val uri = android.net.Uri.parse("content://com.google.android.gsf.gservices")
                val result = runCatching { activity.contentResolver.call(uri, "getString", "android_id", null) }
                val err = result.exceptionOrNull()
                val detail = result.getOrNull()
                    ?: err?.let { "${it.javaClass.simpleName}: ${it.message?.take(90)}" }
                steps += "跨应用 provider 自检[gservices]：$detail"
                err?.stackTrace?.take(6)?.forEachIndexed { i, f -> steps += "  gservices 栈[$i] $f" }
                // GMS 的 GservicesValue 用的是 acquireContentProviderClient 而不是 call()：
                // 单独验一遍，看两条路是否一致（不一致就是 mProviderMap / stable 标志的问题）
                val client = runCatching { activity.contentResolver.acquireContentProviderClient(uri) }
                steps += "跨应用 provider 自检[gservices.client]：${client.getOrNull()?.let { "非空" } ?: client.exceptionOrNull()?.let { "${it.javaClass.simpleName}: ${it.message?.take(60)}" } ?: "null"}"
                client.getOrNull()?.close()
                // GMS 的 config 读取走的是 **unstable** client，单独验一遍
                val unstable = runCatching { activity.contentResolver.acquireUnstableContentProviderClient(uri) }
                steps += "跨应用 provider 自检[gservices.unstable]：" +
                    (unstable.getOrNull()?.let { "非空" }
                        ?: unstable.exceptionOrNull()?.let { "${it.javaClass.simpleName}: ${it.message?.take(60)}" }
                        ?: "null")
                unstable.getOrNull()?.close()
                // GMS 的文件层判断"能否读凭据保护存储"，看它到底依赖哪个 API
                runCatching {
                    val um = activity.getSystemService(android.os.UserManager::class.java)
                    val sm = activity.getSystemService(android.os.storage.StorageManager::class.java)
                    // isUserKeyUnlocked 是隐藏 API，反射调用
                    val keyUnlocked = runCatching {
                        sm?.javaClass?.getMethod("isUserKeyUnlocked", Int::class.java)
                            ?.invoke(sm, 0)
                    }.getOrNull()
                    steps += "用户/存储状态自检：isUserUnlocked=${um?.isUserUnlocked} " +
                        "isUserKeyUnlocked=$keyUnlocked " +
                        "myUserId=${android.os.Process.myUid() / 100000}"
                }.onFailure { steps += "用户/存储状态自检失败：${it.javaClass.simpleName}: ${it.message}" }
                steps += "跨应用 provider 自检：可应答=${com.tony.opengbox.core.engine.server.virtualservice.GuestProviderRegistry.authorities().size} 个 " +
                    "已尝试=${com.tony.opengbox.core.engine.server.virtualservice.CrossAppProviderBootstrap.attemptedAuthorities()}"
            }.onFailure { steps += "跨应用 provider 自检失败：${it.javaClass.simpleName}: ${it.message}" }

            val launchesBefore = com.tony.opengbox.core.engine.proxy.ContainerLaunchSignal.snapshot()
            val createError = runCatching {
                invokeLifecycle(activity, "onCreate", Bundle::class.java to null)
            }.exceptionOrNull()
            if (createError != null) {
                val root = generateSequence(createError as Throwable?) { it.cause }.last()
                if (isIdentityFailure(root)) {
                    // 完整栈落盘：日志行会被截断/转义，文件最可靠
                    runCatching {
                        val dir = java.io.File(host.filesDir, "diag").apply { mkdirs() }
                        val f = java.io.File(dir, "identity.log")
                        f.appendText(
                            System.currentTimeMillis().toString() + " " + root.javaClass.name +
                                ": " + root.message + "\n" +
                                root.stackTraceToString() + "\n\n",
                        )
                    }
                    steps += "非致命：onCreate 期间身份校验失败（${root.javaClass.simpleName}: ${root.message?.take(120)}），继续"
                    // 如果这个页面在异常之前已经发起了新的容器页跳转（典型：路由页
                    // startActivity 后还要 finish，但 finish 前被 Toast 加窗失败打断），
                    // 就必须替它关掉本页 —— 否则本进程稍后 resume 时这张空页会盖住新页。
                    val jumped = com.tony.opengbox.core.engine.proxy.ContainerLaunchSignal.snapshot() >
                        launchesBefore
                    if (jumped) {
                        steps += "guest 已跳转但 onCreate 被打断 → 关闭本页（避免盖住新页）"
                        runCatching { host.finish() }
                    }
                } else {
                    throw createError
                }
            }
            invokeLifecycle(activity, "onStart")
            invokeLifecycle(activity, "onResume")
            steps += "生命周期: onCreate → onStart → onResume"

            // 6) 把 guest 的画面挂进来
            val decor = activity.window?.decorView
                ?: return fail("guest 没有创建 Window（可能不支持无 ActivityThread 的 attach）")
            (decor.parent as? ViewGroup)?.removeView(decor)

            // 绘制桥：由宿主驱动 guest 视图绘制（ViewRootImpl 遍历无法跨窗口驱动）
            // 对话框形态（Theme.Dialog / windowIsFloating）：guest 期望的是"浮在中间的小窗"，
            // 按全屏铺开会让它变成一页奇怪的界面 —— 这里改成居中卡片 + 半透明遮罩。
            val floating = forceFloating || isFloatingTheme(activity)
            steps += if (floating) "窗口形态：对话框（floating theme）" else "窗口形态：全屏"
            val render = GuestRenderView(host)
            if (floating) {
                container.addView(
                    android.view.View(host).apply { setBackgroundColor(0x66000000) },
                    android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
                container.addView(
                    render,
                    android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.CENTER,
                    ),
                )
            } else {
                container.addView(
                    render,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }

            // SurfaceView 的宿主图层：与渲染视图同位置同尺寸，叠在它上面。
            // guest 的 SurfaceView 会被搬到这里（见 SurfaceBridge），从而拿到真实图层。
            val surfaceOverlay = android.widget.FrameLayout(host).apply {
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                // 必须可点击才会收到事件；收到后原样转发给渲染视图（两者坐标一致）
                isClickable = true
                setOnTouchListener { _, event -> render.dispatchTouchEvent(event) }
            }
            if (floating) {
                container.addView(
                    surfaceOverlay,
                    android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.CENTER,
                    ),
                )
            } else {
                container.addView(
                    surfaceOverlay,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            render.surfaceOverlay = surfaceOverlay
            renderView = render
            steps += "Surface 桥：宿主图层已就绪"
            // Compose 前提：ViewTree owners 必须在 attach 前挂到根视图上，
            // 否则 ComposeView 不组合（表现为整屏空白）。
            runCatching {
                attachViewTreeOwners(decor, pickGuestLoader(activity, instance.context))
                steps += "ViewTree owners 已挂载（Compose 可组合）"
            }.onFailure {
                steps += "ViewTree owners 挂载失败: " + it.javaClass.simpleName
            }
            render.guestView = decor
            // 绘制桥是 canvas 转发（宿主 onDraw 里 guest.draw(canvas)），只吃得下**软件绘制**。
            // Compose / 部分自定义 View 默认走硬件加速（RenderNode），画面进不到我们的 canvas 里
            // —— 表现就是"树里有节点、屏幕一片白"。这里给 guest 根视图强制软件图层，
            // 并把窗口的硬件加速关掉，保证每一帧都落到我们的 canvas 上。
            runCatching {
                decor.setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
                activity.window?.setFlags(
                    0,
                    android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                )
                steps += "绘制：guest 强制软件图层（canvas 桥可捕获）"
            }.onFailure { steps += "绘制：软件图层设置失败 " + it.javaClass.simpleName }
            steps += "绘制桥已接管（宿主 canvas 转发 guest 视图）"
            // ---- 实验：真实窗口模式 ----
            // Play Store 40.x 首页是 Compose，Compose 的 WindowRecomposer 需要"真窗口"
            // （有真 ViewRootImpl / Choreographer 驱动）。canvas 转发这套对经典 View 够用，
            // 对 Compose 不成立 —— ComposeView 永远 0x0。这里把 guest decor 直接挂到
            // 宿主的 WindowManager 上（TYPE_APPLICATION 子窗口），让系统替我们管布局与绘制。
            var realWindowAttached = false
            if (usesRealWindow(app.packageName)) {
                realWindowAttached = runCatching {
                    // 不用 Presentation：默认显示器上会被 WindowManager 直接拒绝
                    // （"Attempted to add presentation window to a non-suitable display"）。
                    // 用 Dialog：窗口是 TYPE_APPLICATION、token 来自宿主 Activity，
                    // 系统会给它分配真 ViewRootImpl —— Compose 要的就是这个。
                    realWindowAttached = true
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        runCatching {
                            val dlg = android.app.Dialog(
                                host,
                                android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen,
                            )
                            dlg.setContentView(
                                decor,
                                android.view.ViewGroup.LayoutParams(
                                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                ),
                            )
                            dlg.show()
                            realDialog = dlg
                            com.tony.opengbox.core.engine.logger.Logger.i("真实窗口模式：Dialog 已显示（decor 有真 ViewRootImpl）")
                            // 3 秒后把真实窗口里的视图树打一遍：确认 ComposeView 到底有没有测量
                            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                                runCatching { dumpTree(decor, "real-window") }
                            }, 3000)
                        }.onFailure {
                            com.tony.opengbox.core.engine.logger.Logger.i("真实窗口模式：Dialog 失败 ${it.javaClass.simpleName}: ${it.message}")
                        }
                    }, 400)
                    steps += "真实窗口模式：已排队 Presentation"
                    render.guestView = null
                    true
                }.getOrElse {
                    steps += "真实窗口模式失败（回退 canvas 桥）：${it.javaClass.simpleName}: ${it.message}"
                    render.guestView = decor
                    false
                }
            }
            if (!realWindowAttached) {
            // 真机黑屏根因：guest decorView 仍绑定着自己的 ViewRootImpl（不可见），
            // 移进容器后不会自动 measure/layout，也不会被绘制。
            runCatching {
                val w = container.width.takeIf { it > 0 } ?: host.resources.displayMetrics.widthPixels
                val h = container.height.takeIf { it > 0 } ?: host.resources.displayMetrics.heightPixels
                if (floating) {
                    // 对话框：按内容测量，居中放置（最大 92% 宽 / 90% 高）
                    val maxW = (w * 0.92f).toInt().coerceAtLeast(1)
                    val maxH = (h * 0.90f).toInt().coerceAtLeast(1)
                    decor.measure(
                        android.view.View.MeasureSpec.makeMeasureSpec(maxW, android.view.View.MeasureSpec.AT_MOST),
                        android.view.View.MeasureSpec.makeMeasureSpec(maxH, android.view.View.MeasureSpec.AT_MOST),
                    )
                    val dw = decor.measuredWidth.coerceIn((w * 0.4f).toInt(), maxW)
                    val dh = decor.measuredHeight.coerceIn(1, maxH)
                    decor.layout(0, 0, dw, dh)
                    render.layoutParams = android.widget.FrameLayout.LayoutParams(
                        dw,
                        dh,
                        android.view.Gravity.CENTER,
                    )
                    // overlay 必须跟着渲染视图一起缩放（否则 Surface 图层会盖住整屏）
                    surfaceOverlay.layoutParams = android.widget.FrameLayout.LayoutParams(
                        dw,
                        dh,
                        android.view.Gravity.CENTER,
                    )
                    render.requestLayout()
                    decor.invalidate()
                    steps += "对话框尺寸 ${dw}x${dh}（容器 ${w}x${h}）"
                } else {
                    decor.measure(
                        android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                        android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY),
                    )
                    decor.layout(0, 0, w, h)
                    decor.invalidate()
                }

                // 关键：decorView 必须挂到**宿主的 AttachInfo** 上才会真正被绘制，
                // 否则尺寸/可见性都对但屏幕全黑（真机实测）。
                // 宿主窗口此刻还没 attach（mAttachInfo 为 null），先记下来，
                // 等 onResume（宿主已 attach）再分发 AttachInfo。
                pendingAttachView = decor

                val group = decor as? ViewGroup
                steps += "decor " + w + "x" + h + " -> " + decor.width + "x" + decor.height +
                    " child=" + (group?.childCount ?: 0) + " vis=" + decor.visibility
                group?.getChildAt(0)?.let { c ->
                    steps += "content " + c.javaClass.simpleName + " " + c.width + "x" + c.height +
                        " vis=" + c.visibility
                }
            }
            }
            steps += "已嵌入 guest 视图（容器模式运行中）"

            guest = activity
            LoggerCompat.i(
                "guest 状态: finishing=" + activity.isFinishing + " destroyed=" + activity.isDestroyed +
                    " hasWindow=" + (activity.window != null),
            )
            val contentView = guest?.window?.decorView?.findViewById<android.view.ViewGroup>(android.R.id.content)
            val contentChildren = contentView?.childCount ?: 0
            val contentNames = contentView?.let { g ->
                (0 until g.childCount).joinToString(",") { g.getChildAt(it).javaClass.simpleName }
            } ?: "none"
            LoggerCompat.i(
                "content 视图: children=" + contentChildren + " [" + contentNames + "]",
            )
            steps += "content 视图: " + contentChildren + " 个子节点 [" + contentNames + "]"
            if (contentChildren == 0) {
                showEmptyContentHint(container, app)
            }
            Outcome(true, "容器模式：${app.label}", steps.toList())
        }.getOrElse { t ->
            t.printStackTrace()
            val root = generateSequence(t as Throwable?) { it.cause }.last()
            fail("${root.javaClass.name}: ${root.message}", t)
        }
    }

    fun resume() {
        // 容器页必须跟随 guest 的生命周期：guest 自己已经 finish 了（典型是
        // "跳转到新页面然后 finish()" 的路由页），宿主页就不能再活着——
        // 它会在本进程 resume 时盖到刚打开的新页面上面，用户看到的是空页/诊断页。
        val current = guest
        if (current != null && current.isFinishing && !host.isFinishing) {
            com.tony.opengbox.core.engine.logger.Logger.i(
                "guest 已 finish（${current.javaClass.simpleName}）→ 关闭容器页",
            )
            runCatching { host.finish() }
            return
        }
        guard { guest?.let { invokeLifecycle(it, "onResume") } }
        val view = pendingAttachView ?: return
        pendingAttachView = null
        // 宿主窗口可能此刻还没 attach（mAttachInfo=null），用 post 延到下一帧再分发。
        val hostDecor = host.window?.decorView
        if (hostDecor == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("ATTACH 跳过：宿主 decorView 为空")
            return
        }
        hostDecor.post {
            runCatching {
                val attachInfo = com.tony.opengbox.core.engine.reflect.HiddenApi
                    .getInstanceObject(hostDecor, "mAttachInfo")
                if (attachInfo == null) {
                    com.tony.opengbox.core.engine.logger.Logger.i("ATTACH 失败：宿主 mAttachInfo 仍为 null")
                    steps += "ATTACH: 宿主 mAttachInfo 仍为 null"
                } else {
                    val dispatch = android.view.View::class.java.getDeclaredMethod(
                        "dispatchAttachedToWindow",
                        Class.forName("android.view.View\$AttachInfo"),
                        Int::class.javaPrimitiveType,
                    )
                    dispatch.isAccessible = true
                    dispatch.invoke(view, attachInfo, 0)
                    view.requestLayout()
                    view.invalidate()
                    com.tony.opengbox.core.engine.logger.Logger.i(
                        "ATTACH ok: " + view.javaClass.simpleName + " " + view.width + "x" + view.height,
                    )
                    steps += "ATTACH ok（接入宿主绘制链路）"
                }
            }.onFailure {
                com.tony.opengbox.core.engine.logger.Logger.i("ATTACH 异常: " + it.javaClass.simpleName + ": " + it.message)
                steps += "ATTACH 异常: " + it.javaClass.simpleName
            }
        }
    }

    /**
     * 把宿主的键盘事件交给 guest。
     *
     * 顺序与真实框架一致：先给当前焦点的 View（`decorView.dispatchKeyEvent` 自己会
     * 下发给焦点 View），未被消费再给 Activity 的 `onKeyDown`（走 `dispatchKeyEvent`）。
     */
    fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val activity = guest ?: return false
        val decor = activity.window?.decorView ?: return false
        if (runCatching { decor.dispatchKeyEvent(event) }.getOrDefault(false)) {
            keyEvents++
            if (keyEvents <= 20) {
                com.tony.opengbox.core.engine.logger.Logger.i(
                    "KEY 已交给 guest 视图：" + event.keyCode + " action=" + event.action,
                )
            }
            return true
        }
        return runCatching { activity.dispatchKeyEvent(event) }.getOrDefault(false)
    }

    fun pause() = guard { guest?.let { invokeLifecycle(it, "onPause") } }

    fun stop() = guard { guest?.let { invokeLifecycle(it, "onStop") } }

    fun destroy() = guard {
        // 先把搬进宿主窗口的 SurfaceView 摘掉，再销毁页面（避免图层/引用留给下一页）
        runCatching {
            renderView?.surfaceOverlay = null
            renderView = null
        }
        guest?.let {
            invokeLifecycle(it, "onDestroy")
            (it.window?.decorView?.parent as? ViewGroup)?.removeView(it.window?.decorView)
        }
        guest = null
    }

    fun isFinishing(): Boolean = guest?.isFinishing == true

    /**
     * 把返回键交给 guest 自己处理。
     * @return true 表示 guest 消费了（页面保留）；false 表示可以关掉本代理页
     */
    fun back(): Boolean {
        val g = guest ?: return false
        val before = g.isFinishing
        runCatching {
            findLifecycleMethod(g.javaClass, "onBackPressed", emptyArray())?.invoke(g)
        }.onFailure { logLine("guest onBackPressed 异常：${it.javaClass.simpleName}") }
        return !before && !g.isFinishing
    }

    // ---- 内部实现 ----

    /**
     * 创建 guest 的 Application（attachBaseContext + onCreate）。
     *
     * 失败时退化为一个"裸 Application"（仍绑定 GuestContext），
     * 因为 `Activity.attach` 里会调用 `mApplication.getAutofillOptions()`，null 会直接 NPE。
     */
    private fun createGuestApplication(
        loader: ClassLoader,
        info: ActivityInfo,
        ctx: Context,
    ): android.app.Application {
        val name = info.applicationInfo?.className
        val guest = runCatching {
            if (name.isNullOrBlank()) return@runCatching null
            val clazz = loader.loadClass(name)
            val app = clazz.getDeclaredConstructor().newInstance() as android.app.Application
            attachApplicationBase(app, ctx)
            app.onCreate()
            app
        }.getOrNull()

        if (guest != null) return guest

        logLine("guest Application 创建失败，使用裸 Application（${name ?: "默认"}）")
        return android.app.Application().also {
            attachApplicationBase(it, ctx)
            it.onCreate()
        }
    }

    private fun attachApplicationBase(app: android.app.Application, ctx: Context) {
        // attachBaseContext 声明在 ContextWrapper 上，需要沿继承链查找
        var type: Class<*>? = app.javaClass
        var method: java.lang.reflect.Method? = null
        while (type != null && method == null) {
            method = runCatching {
                type!!.getDeclaredMethod("attachBaseContext", Context::class.java)
            }.getOrNull()
            type = type.superclass
        }
        requireNotNull(method) { "找不到 attachBaseContext" }
        method.isAccessible = true
        try {
            method.invoke(app, ctx)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw (e.targetException ?: e)
        }
    }

    private fun fail(message: String, t: Throwable? = null): Outcome {
        if (t != null) {
            // 只写类名定位不到问题（Resources$NotFoundException 之类必须看栈才知道是谁引用的资源）
            steps += "异常：${t.javaClass.name}: ${t.message}"
            t.stackTrace.take(14).forEachIndexed { i, f -> steps += "  at[$i] $f" }
            var cause = t.cause
            var depth = 0
            while (cause != null && depth < 4) {
                steps += "原因[$depth]：${cause.javaClass.name}: ${cause.message}"
                cause.stackTrace.take(8).forEachIndexed { i, f -> steps += "  at[$i] $f" }
                cause = cause.cause
                depth++
            }
        }
        return Outcome(false, message, steps.toList())
    }

    private inline fun guard(block: () -> Unit) {
        runCatching(block)
    }

    /**
     * guest 页面的启动 Intent。
     *
     * 优先用 AM 代理转过来的原始 Intent（`Intent.parseUri` 还原），这样 guest 页面
     * 拿到的 action/data/extras 与它自己 `startActivity` 时一致；解析失败再退回"只有组件"。
     */
    private fun buildGuestIntent(cn: ComponentName, originalUri: String?): Intent {
        if (!originalUri.isNullOrBlank()) {
            val restored = runCatching { Intent.parseUri(originalUri, Intent.URI_INTENT_SCHEME) }.getOrNull()
            if (restored != null) {
                steps += "原始 Intent 已还原：${restored.action ?: restored.component?.flattenToShortString()}"
                return restored.setComponent(cn)
            }
            steps += "原始 Intent 还原失败，退回仅组件启动"
        }
        return Intent().setComponent(cn)
    }

    /**
     * 构建 guest 的 Resources：**base.apk 与所有 split 都要加进去**。
     *
     * 之前只加了 base.apk，多 split 应用（如 microG Services）在容器里会
     * 抛 Resources$NotFoundException —— split 里的资源根本没进 AssetManager。
     */
    private fun buildResources(apk: File, splits: List<String> = emptyList()): Resources {
        val am = AssetManager::class.java.getDeclaredConstructor().newInstance()
        val addAssetPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
        var paths = 0
        (listOf(apk.absolutePath) + splits).forEach { path ->
            runCatching { addAssetPath.invoke(am, path) }
                .onSuccess { paths += 1 }
                .onFailure { steps += "资源跳过 " + path + "：" + it.javaClass.simpleName }
        }
        val resources = Resources(am, host.resources.displayMetrics, host.resources.configuration)
        steps += "资源加载：$paths 个 APK"
        return resources
    }

    @Suppress("DEPRECATION")
    private fun findActivityInfo(apk: File, cn: ComponentName): ActivityInfo? {
        val pm = host.packageManager
        val pi = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_ACTIVITIES) ?: return null
        pi.applicationInfo?.apply {
            sourceDir = apk.absolutePath
            publicSourceDir = apk.absolutePath
        }
        return pi.activities?.firstOrNull { it.name == cn.className }
    }

    /** 反射调用 `Activity.attach(...)`：按参数类型填值，兼容 API 26–37 的不同签名。 */
    /**
     * 资源采样线程：每 400ms 用 **guest Activity 自己的 Resources** 读一次
     * `getAnimation(0x7f0800e6)`（Play Store 崩的那个 animator），只在"结果变化"时打日志。
     *
     * 目的：把"资源什么时候变得读不到"和当时的 Configuration 绑在一起。attach 时刻是 ok 的，
     * 崩溃却发生在之后，中间唯一的变量就是应用自己改配置（Play Store 会按语言重建上下文）。
     */
    private fun startResourceWatch(activity: Activity) {
        Thread({
            var last = ""
            var lastId = -1
            var seen = 0
            while (seen < 150) {   // 约 60 秒
                runCatching {
                    val r = activity.resources
                    val state = runCatching { r.getAnimation(0x7f0800e6); "ok" }
                        .getOrElse { "${it.javaClass.simpleName}:${it.message}" }
                    val id = System.identityHashCode(r)
                    val snapshot = "$state|$id|${r.configuration}"
                    if (snapshot != last) {
                        if (last.isNotEmpty()) {
                            com.tony.opengbox.core.engine.logger.Logger.i(
                                "资源变化：$state（实例 ${if (id != lastId) "变了" else "没变"}）" +
                                    "cfg=${r.configuration}",
                            )
                        }
                        last = snapshot
                        lastId = id
                    }
                }
                Thread.sleep(400)
                seen++
            }
        }, "opengbox-res-watch").apply { isDaemon = true }.start()
    }

    /**
     * 从任意根视图打一份"轻量视图树"（类名 + 尺寸 + 可见性），只给诊断用。
     * 真实窗口模式下画布桥不再驱动，所以原来 TREE 那套日志不会出现，需要这个。
     */
    private fun dumpTree(root: android.view.View, tagName: String) {
        val sb = StringBuilder()
        var nodes = 0
        fun walk(v: android.view.View, depth: Int) {
            if (nodes > 60 || depth > 12) return
            nodes++
            if (depth > 0) sb.append(" | ")
            sb.append(v.javaClass.simpleName)
                .append('@').append(System.identityHashCode(v) % 10000)
                .append('[').append(v.width).append('x').append(v.height)
                .append(" v=").append(v.visibility).append(']')
            if (v.javaClass.name.contains("Compose", ignoreCase = true) ||
                v.javaClass.simpleName == "fij"
            ) {
                // Compose 相关视图：把"组合有没有建起来"的证据打出来。
                //
                // Play Store 40 的 Compose 是 R8 混淆后的（宿主 View 叫 `fij`，
                // 继承 ViewGroup 并实现 fft/eva/hig 三个接口），字段名全变，
                // 所以按名字找 mComposition 一律拿到 "?"。这里改成"按类型"找：
                // 只要某个字段的声明类型名里带 Composition / Recomposer 就打出来。
                val detail = runCatching {
                    val hits = ArrayList<String>(4)
                    var cls: Class<*>? = v.javaClass
                    var guard = 0
                    while (cls != null && guard++ < 8) {
                        for (f in cls.declaredFields) {
                            val tn = f.type.name
                            if (tn.contains("Composition") || tn.contains("Recomposer")) {
                                runCatching {
                                    f.isAccessible = true
                                    hits += "${f.name}:${tn.substringAfterLast('.')}=" +
                                        (if (f.get(v) == null) "null" else "set")
                                }
                            }
                        }
                        cls = cls.superclass
                    }
                    if (hits.isEmpty()) "无 Composition/Recomposer 字段（混淆）" else hits.joinToString(",")
                }.getOrDefault("!")
                sb.append(" {").append(detail).append(" attached=")
                    .append(v.isAttachedToWindow).append('}')
                // `fij` 是 Play Store 自己写的 Compose 宿主：
                // 它把 Compose 的 AndroidComposeView 类/方法**反射**存在字段 a(Class) / b(Method) 里，
                // 再在 onMeasure 里创建并测量。a 为 null = 反射没拿到 Compose 类 = 宿主里一个子 View 都没有。
                if (v.javaClass.simpleName == "fij") {
                    sb.append(" fij{")
                    runCatching {
                        val cls = v.javaClass.getDeclaredField("a").apply { isAccessible = true }.get(v)
                        val mth = runCatching {
                            v.javaClass.getDeclaredField("b").apply { isAccessible = true }.get(v)
                        }.getOrNull()
                        sb.append("a=").append(cls ?: "null").append(" b=").append(mth ?: "null")
                    }.onFailure { sb.append("字段读不到:").append(it.javaClass.simpleName) }
                    sb.append('}')
                }
            }
            if (v is android.view.ViewGroup) {
                sb.append(" children=").append(v.childCount)
            }
            if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
            }
        }
        walk(root, 0)
        com.tony.opengbox.core.engine.logger.Logger.i("TREE($tagName) nodes=$nodes $sb")

        // Compose 的尺寸来自"窗口度量"，不是父容器：guest 页面如果没有真实窗口，
        // WindowMetrics/insets 会是 0，Compose 内容就永远是 0x0。这条日志把两者摆在一起。
        runCatching {
            val dm = root.context.resources.displayMetrics
            val metrics = runCatching {
                val wm = root.context.getSystemService(android.content.Context.WINDOW_SERVICE)
                    as? android.view.WindowManager
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    wm?.currentWindowMetrics?.bounds?.toShortString()
                } else null
            }.getOrNull()
            com.tony.opengbox.core.engine.logger.Logger.i(
                "WINDOW($tagName) rootView=${root.rootView.width}x${root.rootView.height} " +
                    "density=${dm.density} dm=${dm.widthPixels}x${dm.heightPixels} metrics=$metrics",
            )
        }
    }

    private fun attach(activity: Activity, ctx: Context, info: ActivityInfo, intent: Intent) {
        val method = findAttachMethod()
            ?: error("找不到 Activity.attach 方法")

        val thread = ActivityThreadCompat.current()
        // guest Activity 的 mInstrumentation 不能是 null：
        // 它调用 startActivity 时会走 Instrumentation.execStartActivity（真机/模拟器实测 NPE）。
        // 取不到宿主 instrumentation 就现场造一个并 init（需要 ActivityThread 与 Context）。
        // guest Activity 的 mInstrumentation 不能为 null（startActivity 会走 execStartActivity）
        val instr: Instrumentation? = hostInstrumentation() ?: runCatching {
            @Suppress("DEPRECATION")
            Instrumentation().also { ins ->
                val thread = com.tony.opengbox.core.engine.client.ActivityThreadCompat.current()
                val init = Instrumentation::class.java.getDeclaredMethod(
                    "init",
                    Class.forName("android.app.ActivityThread"),
                    android.content.Context::class.java,
                )
                init.isAccessible = true
                init.invoke(ins, thread, host)
            }
        }.getOrNull()
        val config: Configuration = ctx.resources.configuration

        val args = method.parameterTypes.map { type ->
            when {
                type == Context::class.java -> ctx
                type.name.endsWith("ActivityThread") -> thread
                type == Instrumentation::class.java -> instr
                type == IBinder::class.java -> null
                type == Int::class.javaPrimitiveType -> 0
                type == Boolean::class.javaPrimitiveType -> false
                type == Application::class.java -> guestApplication ?: ctx.applicationContext as? Application
                type == Intent::class.java -> intent
                type == ActivityInfo::class.java -> info
                type == CharSequence::class.java -> info.loadLabel(host.packageManager)
                type == Activity::class.java -> null
                type == String::class.java -> null
                type == Configuration::class.java -> config
                else -> null
            }
        }.toTypedArray()

        method.isAccessible = true
        try {
            method.invoke(activity, *args)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw (e.targetException ?: e)
        }
    }

    private fun findAttachMethod(): Method? {
        val candidates = Activity::class.java.declaredMethods.filter {
            it.name == "attach" && it.parameterTypes.isNotEmpty() && it.parameterTypes[0] == Context::class.java
        }
        // 优先带 ActivityThread 参数的完整签名（参数最多的那个）
        return candidates.maxByOrNull { it.parameterTypes.size }
    }

    /** `Activity.getInstrumentation()` 是隐藏 API，只能反射取。 */
    private fun hostInstrumentation(): Instrumentation? = runCatching {
        // 直接读字段：getInstrumentation() 是隐藏方法，部分 API 上反射取不到
        val f = Activity::class.java.getDeclaredField("mInstrumentation")
        f.isAccessible = true
        f.get(host) as? Instrumentation
    }.getOrNull()

    private fun invokeLifecycle(activity: Activity, name: String, vararg args: Pair<Class<*>, Any?>) {
        val method = findLifecycleMethod(activity.javaClass, name, args.map { it.first }.toTypedArray())
            ?: return
        method.isAccessible = true
        try {
            method.invoke(activity, *args.map { it.second }.toTypedArray())
        } catch (e: java.lang.reflect.InvocationTargetException) {
            // 解包：否则上层只能看到 InvocationTargetException，看不到 guest 真正的异常
            throw (e.targetException ?: e)
        }
    }

    private fun findLifecycleMethod(type: Class<*>, name: String, argTypes: Array<Class<*>>): Method? {
        var c: Class<*>? = type
        while (c != null) {
            runCatching {
                return c.getDeclaredMethod(name, *argTypes)
            }
            c = c.superclass
        }
        return null
    }

    /** 判断是否是"跨进程身份校验"类失败（容器环境固有问题，非 guest 代码 bug）。 */
    private fun isIdentityFailure(t: Throwable): Boolean {
        val chain = generateSequence(t as Throwable?) { it.cause }.toList()
        return chain.any { e ->
            val name = e.javaClass.name
            val msg = e.message?.lowercase().orEmpty()
            name.contains("RemoteException") ||
                name.contains("SecurityException") ||
                msg.contains("checkcallerissameapp") ||
                msg.contains("enqueuetoast") ||
                msg.contains("not allowed to")
        }
    }


    /**
     * 挑一个**真能加载 guest 库**的 ClassLoader。
     *
     * `Activity.getClassLoader()` 在容器里并不可靠：它取自 `ContextImpl.mClassLoader`，
     * 有的 attach 路径下还是宿主的 PathClassLoader —— 那样取 `androidx.lifecycle.LifecycleOwner`
     * 会 `ClassNotFoundException`，ViewTree owners 就静默退回宿主侧（等于没装）。
     * 所以这里按"能加载 LifecycleOwner"来验收，第一个通过的才用。
     */
    private fun pickGuestLoader(activity: Activity, guestContext: android.content.Context?): ClassLoader {
        val candidates = listOfNotNull(
            runCatching { guestContext?.classLoader }.getOrNull(),
            runCatching { activity.application?.classLoader }.getOrNull(),
            runCatching { activity.classLoader }.getOrNull(),
            runCatching { activity.baseContext?.classLoader }.getOrNull(),
        ).distinctBy { System.identityHashCode(it) }
        val probe = "androidx.lifecycle.LifecycleOwner"
        val report = candidates.joinToString("/") { l ->
            val a = runCatching { l.loadClass("androidx.compose.ui.platform.ComposeView") }.isSuccess
            val b = runCatching { l.loadClass("androidx.lifecycle.LifecycleOwner") }.isSuccess
            "${l.javaClass.simpleName}:lifecycle=$b compose=$a"
        }
        steps += "ViewTree owners：loader 候选=$report"
        candidates.forEach { l ->
            if (l is dalvik.system.DexClassLoader) {
                steps += "ViewTree owners：dex=${runCatching { l.toString() }.getOrNull()}"
            }
        }
        // 优先 DexClassLoader：guest 的 dex/androidx/R.id 都在它里面。PathClassLoader 是宿主那套，
        // 用它设 tag 等于没设（guest 查的是自己的 id）。
        val ordered = candidates.filterIsInstance<dalvik.system.DexClassLoader>() + candidates
        ordered.forEach { loader ->
            if (runCatching { loader.loadClass(probe) }.isSuccess) {
                steps += "ViewTree owners：选中 ${loader.javaClass.simpleName}"
                return loader
            }
        }
        steps += "ViewTree owners：没有能加载 $probe 的 loader（退回宿主侧）"
        return javaClass.classLoader
    }

    /**
     * 把三个 owner 挂到 guest 根视图上（Compose 组合所需）。
     *
     * **必须用 guest 自己的类**：`ViewTreeLifecycleOwner.set(...)` 内部是
     * `view.setTag(R.id.view_tree_lifecycle_owner, owner)`，而 `R.id` 是**每个 APK 各自
     * 编号**的 —— 用宿主的类去设，guest 的 Compose 再用它自己的 id 去查，永远查不到，
     * 于是 `ComposeView` 一直 0x0（整屏空白，不崩、不报错，最难查的一种）。
     *
     * 做法：用 guest 的 ClassLoader 载入 `LifecycleRegistry` / 各 owner 接口，
     * 造一个"实现了 guest 接口"的动态代理当 owner，再把 registry 推到 RESUMED。
     */
    private fun attachViewTreeOwners(root: android.view.View, loader: ClassLoader) {
        if (attachOwnersFromGuest(root, loader)) return
        attachOwnersFromHost(root)
    }

    /** guest 侧（正确的那条路）。 */
    private fun attachOwnersFromGuest(root: android.view.View, loader: ClassLoader): Boolean = runCatching {
        val lifecycleOwnerIface = loader.loadClass("androidx.lifecycle.LifecycleOwner")
        val registryCls = loader.loadClass("androidx.lifecycle.LifecycleRegistry")
        val eventCls = loader.loadClass("androidx.lifecycle.Lifecycle\$Event")

        val holder = arrayOfNulls<Any?>(1)
        val lifecycleOwner = java.lang.reflect.Proxy.newProxyInstance(
            loader,
            arrayOf(lifecycleOwnerIface),
        ) { _, method, args ->
            when (method.name) {
                "getLifecycle" -> holder[0]
                "hashCode" -> System.identityHashCode(holder)
                "equals" -> holder[0] === args?.getOrNull(0)
                "toString" -> "OpenGBoxGuestLifecycleOwner"
                else -> null
            }
        }
        val registry = registryCls.getConstructor(lifecycleOwnerIface).newInstance(lifecycleOwner)
        holder[0] = registry
        // 推到 RESUMED：Compose 的 WindowRecomposer 只在这之后才开始跑帧
        val handleEvent = registryCls.getMethod("handleLifecycleEvent", eventCls)
        val onStart = java.lang.Enum.valueOf(eventCls.asSubclass(Enum::class.java), "ON_START")
        val onResume = java.lang.Enum.valueOf(eventCls.asSubclass(Enum::class.java), "ON_RESUME")
        handleEvent.invoke(registry, onStart)
        handleEvent.invoke(registry, onResume)

        val vtOwnerCls = loader.loadClass("androidx.lifecycle.ViewTreeLifecycleOwner")
        vtOwnerCls.getMethod("set", android.view.View::class.java, lifecycleOwnerIface)
            .invoke(null, root, lifecycleOwner)
        logLine("ViewTree owners：guest 侧（${loader.javaClass.simpleName}）已挂载 LifecycleOwner")
        true
    }.getOrElse {
        logLine("ViewTree owners：guest 侧失败 ${it.javaClass.simpleName}: ${it.message?.take(120)}")
        false
    }

    /** 宿主侧兜底（id 对不上时对 guest Compose 无效，但对宿主自己的视图有效）。 */
    private fun attachOwnersFromHost(root: android.view.View) {
        val attempts = listOf(
            Triple(
                "androidx.lifecycle.ViewTreeLifecycleOwner",
                "androidx.lifecycle.LifecycleOwner",
                host as? Any,
            ),
            Triple(
                "androidx.savedstate.ViewTreeSavedStateRegistryOwner",
                "androidx.savedstate.SavedStateRegistryOwner",
                host as? Any,
            ),
            Triple(
                "androidx.lifecycle.ViewTreeViewModelStoreOwner",
                "androidx.lifecycle.ViewModelStoreOwner",
                host as? Any,
            ),
        )
        var ok = 0
        attempts.forEach { (ownerCls, ifaceCls, owner) ->
            if (owner == null) return@forEach
            runCatching {
                val cls = Class.forName(ownerCls)
                val iface = Class.forName(ifaceCls)
                cls.getMethod("set", android.view.View::class.java, iface).invoke(null, root, owner)
                ok += 1
            }
        }
        if (ok == 0) error("三个 owner 都设置失败")
    }


    /**
     * guest 没有创建任何内容视图时的兜底：在容器上显示诊断文字。
     *
     * 真实场景：microG Vending 的 onCreate 完成、Activity 处于 resumed，
     * 但 content 里只有 ViewStub（说明它没 setContent）。此时屏幕是纯背景色，
     * 没有任何可判断的信息 —— 这里把诊断信息显示出来。
     */
    private fun showEmptyContentHint(container: android.view.ViewGroup, app: com.tony.opengbox.core.engine.model.InstalledApp) {
        runCatching {
            val ctx = host
            val text = android.widget.TextView(ctx).apply {
                setPadding(48, 120, 48, 48)
                textSize = 15f
                setTextColor(0xFFE6E1E5.toInt())
                setBackgroundColor(0xFF1B1B1F.toInt())
                text = buildString {
                    appendLine("容器已就绪，但目标应用没有渲染界面")
                    appendLine()
                    appendLine("应用：" + app.label + "（" + app.packageName + "）")
                    appendLine("组件：" + (guest?.javaClass?.name ?: "?"))
                    appendLine("Activity 状态：resumed，内容视图为空")
                    appendLine()
                    appendLine("可能原因：")
                    appendLine("· 该应用把首屏放在 startActivity 路由后的另一个 Activity")
                    appendLine("· 首屏依赖 Google Play 服务连接（microG 未连通）")
                    appendLine("· 使用了容器尚未支持的 UI 通道")
                    appendLine()
                    appendLine("容器诊断（最近步骤）：")
                    steps.takeLast(8).forEach { appendLine("· " + it) }
                }
            }
            container.addView(
                text,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            )
            steps += "内容为空 -> 已显示诊断页"
            LoggerCompat.i("guest 内容为空，已显示诊断页: " + app.packageName)
        }
    }

    private object LoggerCompat {
        fun i(message: String) = com.tony.opengbox.core.engine.logger.Logger.i(message)
    }

    private companion object {
        const val GiB = 1024L * 1024L * 1024L

        /**
         * 真实窗口模式（实验开关）。
         *
         * `true`：guest 的 decor 直接 `WindowManager.addView`（TYPE_APPLICATION 子窗口），
         * 由系统创建真 ViewRootImpl —— Compose 的 WindowRecomposer 需要这个；
         * `false`：走原来的 canvas 转发（经典 View 够用，Compose 会停在 0x0）。
         */
        /** 真实窗口包名单：Compose 页面必须有真 windowToken，否则 windowRecomposer 解析不出来。 */
        val REAL_WINDOW_PACKAGES = setOf("com.tony.opengbox.probe", "com.android.vending")

        fun usesRealWindow(pkg: String): Boolean = pkg in REAL_WINDOW_PACKAGES
    }

}
