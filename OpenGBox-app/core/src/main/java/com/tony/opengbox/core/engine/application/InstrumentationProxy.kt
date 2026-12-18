package com.tony.opengbox.core.engine.application

import com.tony.opengbox.core.engine.client.GuestApkFiles
import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.client.ActivityThreadCompat
import com.tony.opengbox.core.engine.reflect.HiddenApi
import com.tony.opengbox.core.engine.client.GuestAppRuntime
import com.tony.opengbox.core.engine.client.*
import com.tony.opengbox.core.engine.proxy.*
import com.tony.opengbox.core.engine.logger.Logger
import com.tony.opengbox.core.engine.systemservice.PendingIntentRoute

/**
 * Instrumentation 代理（对应 GBox `com.vlite.sdk.application.InstrumentationProxy`）。
 *
 * 职责只有一处：`newActivity` 时把**组件桩类**换成 guest 真正的 Activity 类，
 * 并用 guest 的 `ClassLoader` 加载 —— 这是"让系统托管 guest Activity"的入口。
 *
 * 安全设计：
 * - 构造时把原 Instrumentation 的内部字段（`mThread` / `mInstrContext` / `mAppContext`）
 *   复制过来，继承来的隐藏方法（如 `execStartActivity`）才能正常工作；
 * - 除 `newActivity` 外，所有生命周期回调都**显式转发给原对象**（[base]），
 *   避免两个 Instrumentation 各自持有状态；
 * - 默认不安装（`ContainerEngine.settings` 开关），关闭时行为与之前完全一致。
 */
class InstrumentationProxy(
    private val base: Instrumentation,
    private val hostContext: Context,
) : Instrumentation() {

    // Only activities that this proxy actually instantiated belong to a
    // guest. A package prefix also matches the host's own probe APK.
    private val pages = java.util.Collections.synchronizedMap(
        java.util.WeakHashMap<Activity, GuestAppInstance>(),
    )

    init {
        // 复制原对象的内部字段：否则继承来的隐藏方法（execStartActivity 等）会 NPE
        listOf("mThread", "mInstrContext", "mAppContext", "mComponent").forEach { name ->
            runCatching { HiddenApi.getInstanceObject(base, name) }.getOrNull()?.let { value ->
                runCatching { HiddenApi.setInstanceObject(this, name, value) }
            }
        }
    }

    override fun onCreate(arguments: Bundle?) {
        base.onCreate(arguments)
    }

    override fun newApplication(cl: ClassLoader?, className: String?, context: Context?): Application =
        base.newApplication(cl, className, context)

    override fun callApplicationOnCreate(app: Application?) {
        base.callApplicationOnCreate(app)
    }

    /**
     * 关键：桩 → guest 的类替换。
     *
     * 替换成功时用 guest 的 ClassLoader；失败则退回原逻辑（保证不因容器问题而崩溃）。
     */
    override fun newActivity(cl: ClassLoader?, className: String?, intent: Intent?): Activity {
        val target = LaunchClassResolver.resolve(className, intent)
        val guestPkg = LaunchClassResolver.guestPackage(intent)
        if (target == null || guestPkg == null) {
            return base.newActivity(cl, className, intent)
        }
        return runCatching {
            val engine = ContainerEngine.get(hostContext)
            val app = engine.registry.find(guestPkg, intent?.getIntExtra(EXTRA_INSTANCE, 1) ?: 1)
                ?.takeIf { it.userId == engine.settings.currentUserId }
                ?: error("guest 不在容器库：$guestPkg")
            val envelope = requireNotNull(intent)
            require(envelope.getIntExtra(PendingIntentRoute.KEY_USER, app.userId) == app.userId)
            if (envelope.hasExtra(PendingIntentRoute.KEY_SLOT)) {
                require(envelope.getStringExtra(PendingIntentRoute.KEY_INSTALLATION).orEmpty() == app.installationId)
                val slot = envelope.getIntExtra(PendingIntentRoute.KEY_SLOT, 0)
                require(engine.processSlots.indexOf(app.processKey) == slot &&
                    className == StubRegistry.activityClass(slot))
            }
            val instance = GuestAppRuntime.get(app, hostContext) {
                Logger.i("instrumentation: $it")
            }
            instance.refreshLocales(engine)
            android.util.Log.i(
                "OpenGBoxTrace",
                "instrumentation.newActivity: ${className?.substringAfterLast('.')} → $target（${app.packageName}）",
            )
            val original = GuestIntentEnvelope.restore(envelope, instance.loader)
            val info = instance.packageManager.getActivityInfo(android.content.ComponentName(guestPkg, target), 0)
            instance.componentFactory.activity(instance.loader, info.targetActivity ?: target, original)
                .also { pages[it] = instance }
        }.getOrElse { t ->
            android.util.Log.i(
                "OpenGBoxTrace",
                "instrumentation.newActivity 替换失败（$target）：${t.javaClass.simpleName}: ${t.message}",
            )
            base.newActivity(cl, className, intent)
        }
    }

    // ---- 生命周期：全部转发给原对象 ----

    override fun callActivityOnCreate(activity: Activity?, icicle: Bundle?) {
        if (activity != null) pages[activity]?.let { instance ->
            icicle?.classLoader = instance.loader
            bindGuestIdentity(activity, instance)
        }
        base.callActivityOnCreate(activity, icicle)
    }

    /**
     * 把系统刚造出来的 guest Activity 认回 guest 自己。
     *
     * 系统走的是宿主进程的 ActivityThread，`Activity.mApplication` 是**宿主** Application。
     * 于是 guest 一进 `onCreate` 就会看到：
     * ```
     * IllegalStateException: Hilt Activity must be attached to an @HiltAndroidApp Application.
     *   Found: class com.tony.opengbox.OpenGBoxApp
     *   at bakm.t  ← Play Store 的 Hilt activity 基类
     * ```
     * Play Store 的 Application 链是
     * `ClassicApplication → kwy → kwv → kwx(implements bald extends balc) → lad → Application`，
     * 也就是说 `balc`（@HiltAndroidApp 标记）是**沿继承链**满足的 —— 只有真正的
     * ClassicApplication 实例才算数，宿主的 OpenGBoxApp 不是。
     *
     * 这里在 `onCreate` 之前把 `mApplication` 换成容器里那一份 guest Application，
     * 同时把 `mBase`（Activity 的 Context）指向 guest 的 GuestContext：
     * 之后 Activity 里所有 `getApplication()` / `getResources()` / `getPackageManager()`
     * 都回到 guest 自己 —— 这正是 GBox 的 InstrumentationProxy 做的事。
     */
    private fun bindGuestIdentity(activity: Activity, instance: GuestAppInstance) {
        val intent = activity.intent ?: return
        val engine = ContainerEngine.get(hostContext)
        val app = instance.app
        activity.intent = GuestIntentEnvelope.restore(intent, instance.loader)

        // 框架 Hook 必须就位：托管路径不经过 ProxyActivity，没人替我们装 AMS 代理。
        // 少了它，guest 在 onCreate 里 startActivity 会直接打到真 AMS →
        //   ActivityNotFoundException: Unable to find explicit activity class
        //   {com.android.vending/com.google.android.finsky.activities...}
        runCatching { engine.installFrameworkHooks() }
            .onFailure { Logger.w("instrumentation: 框架 Hook 安装失败：${it.javaClass.simpleName}: ${it.message}") }

        val appOk = runCatching {
            HiddenApi.setInstanceObject(activity, "mApplication", instance.application)
        }.getOrDefault(false)
        val baseOk = runCatching {
            HiddenApi.setInstanceObject(activity, "mBase", instance.context)
        }.getOrDefault(false)
        // `Activity.mResources` 是 attach 时从 base context 抓的**宿主** Resources。
        // 只换 mBase 不换它，guest 代码查自己的资源 id 就会
        // `Resources$NotFoundException: Resource ID #0x7f0801d4`（AGP 打包的 Play Store 资源）。
        val resOk = runCatching {
            HiddenApi.setInstanceObject(activity, "mResources", instance.resources)
        }.getOrDefault(false)
        // Guest Activity overrides may cache Resources while framework attach is
        // still using the stub context. Refresh those caches before onCreate.
        var resourceOwner: Class<*>? = activity.javaClass
        while (resourceOwner != null && resourceOwner != Activity::class.java) {
            resourceOwner.declaredFields.filter {
                !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.type == android.content.res.Resources::class.java
            }.forEach { field ->
                runCatching { field.isAccessible = true; field.set(activity, instance.resources) }
            }
            resourceOwner = resourceOwner.superclass
        }
        // Activity.attach creates PhoneWindow's inflater with the host context.
        // Rebuild it after rebinding resources so guest layouts resolve in its APK.
        runCatching {
            val window = activity.window
            val inflater = android.view.LayoutInflater.from(instance.context).cloneInContext(activity)
            HiddenApi.setInstanceObject(window, "mLayoutInflater", inflater)
            HiddenApi.setInstanceObject(activity, "mInflater", inflater)
        }.onFailure { Logger.w("guest window inflater binding failed: ${it.javaClass.simpleName}") }
        // 主题：AMS 是按**桩**的 manifest 解析的，宿主桩只声明了一个 framework 主题，
        // 于是 guest 里所有 `com.android.vending:attr/...` 都解析不到。这里按 guest 自己
        // 的 ActivityInfo 重建 Theme（用 guest Resources 解析）。
        val themeOk = runCatching {
            // 主题来源优先级：
            // 1) 宿主 PM 解析 guest APK 得到的真实 ActivityInfo（`theme` 字段是 @hide，反射读）；
            // 2) 我们自己扫 AXML 的结果；
            // 3) PM 应答层。
            val fromArchive = runCatching {
                val pm = hostContext.packageManager
                val pi = GuestApkFiles.packageInfo(pm, instance.app,
                    android.content.pm.PackageManager.GET_ACTIVITIES,
                )
                val act = pi?.activities?.firstOrNull { it.name == activity.javaClass.name }
                fun themeOf(o: Any?): Int {
                    if (o == null) return 0
                    val f = o.javaClass.getField("theme")
                    f.isAccessible = true
                    return (f.get(o) as? Int) ?: 0
                }
                themeOf(act).takeIf { it > 0 } ?: themeOf(pi?.applicationInfo)
            }.getOrDefault(0)
            val fromManifest = GuestTheme.activityTheme(instance.apk, activity.javaClass.name)
            val themeRes = fromArchive.takeIf { it > 0 }
                ?: fromManifest
                ?: runCatching {
                    val cn = android.content.ComponentName(app.packageName, activity.javaClass.name)
                    val info = instance.packageManager.getActivityInfo(cn, 0)
                    (info.javaClass.getMethod("getThemeResource").invoke(info) as? Int) ?: 0
                }.getOrDefault(0)
            Logger.i(
                "instrumentation: 主题解析 ${activity.javaClass.name} " +
                    "archive=$fromArchive axml=$fromManifest 最终=$themeRes",
            )
            if (themeRes == 0) return@runCatching false
            val theme = instance.resources.newTheme()
            theme.applyStyle(themeRes, true)
            HiddenApi.setInstanceObject(activity, "mTheme", theme)
            HiddenApi.setInstanceObject(activity, "mThemeResource", themeRes)
            // 字段名在各版本会变，公开 API 这条路也走一遍（setTheme 用的是刚换好的 guest Resources）
            runCatching { activity.setTheme(themeRes) }
            true
        }.getOrDefault(false)

        Logger.i(
            "instrumentation.onCreate 身份绑定：${activity.javaClass.name} " +
                "application=$appOk base=$baseOk resources=$resOk theme=$themeOk (${app.packageName})",
        )
    }

    override fun callActivityOnStart(activity: Activity?) = base.callActivityOnStart(activity)

    override fun callActivityOnRestart(activity: Activity?) = base.callActivityOnRestart(activity)

    override fun callActivityOnResume(activity: Activity?) = base.callActivityOnResume(activity)

    override fun callActivityOnPause(activity: Activity?) = base.callActivityOnPause(activity)

    override fun callActivityOnStop(activity: Activity?) = base.callActivityOnStop(activity)

    override fun callActivityOnDestroy(activity: Activity?) {
        try { base.callActivityOnDestroy(activity) } finally { if (activity != null) pages.remove(activity) }
    }

    override fun callActivityOnSaveInstanceState(activity: Activity, outState: Bundle) =
        base.callActivityOnSaveInstanceState(activity, outState)

    override fun callActivityOnRestoreInstanceState(activity: Activity, savedInstanceState: Bundle) {
        pages[activity]?.let { savedInstanceState.classLoader = it.loader }
        base.callActivityOnRestoreInstanceState(activity, savedInstanceState)
    }

    override fun callActivityOnNewIntent(activity: Activity?, intent: Intent?) {
        val instance = activity?.let { pages[it] }
        if (instance == null || intent == null || LaunchClassResolver.guestPackage(intent) == null) {
            base.callActivityOnNewIntent(activity, intent)
            return
        }
        val owner = instance.app
        if (intent.hasExtra(PendingIntentRoute.KEY_SLOT) &&
            intent.getStringExtra(PendingIntentRoute.KEY_INSTALLATION).orEmpty() != owner.installationId) return
        if (LaunchClassResolver.guestPackage(intent) != owner.packageName ||
            intent.getIntExtra(PendingIntentRoute.KEY_USER, owner.userId) != owner.userId ||
            intent.getIntExtra(EXTRA_INSTANCE, 1) != owner.instanceId) return
        val original = GuestIntentEnvelope.restore(intent, instance.loader)
        base.callActivityOnNewIntent(activity, original)
    }



    override fun callActivityOnUserLeaving(activity: Activity?) = base.callActivityOnUserLeaving(activity)



    companion object {
        const val EXTRA_INSTANCE = "opengbox.extra.instance"
    }
}

/**
 * 把 [InstrumentationProxy] 挂到当前进程的 `ActivityThread.mInstrumentation` 上。
 *
 * 对应 GBox `com.vlite.sdk.application` 里的安装逻辑。幂等；失败只记日志
 * （容器其余功能不依赖它 —— 现在的 ProxyActivity 路径仍然可用）。
 */
object ActivityThreadHook {

    @Volatile
    private var installed = false

    data class Result(val installed: Boolean, val note: String)

    fun install(context: Context): Result {
        if (installed) return Result(true, "已安装")
        val thread = ActivityThreadCompat.current() ?: return Result(false, "拿不到 ActivityThread")
        val current = HiddenApi.getInstanceObject(thread, "mInstrumentation") as? Instrumentation
            ?: return Result(false, "拿不到 mInstrumentation")
        if (current is InstrumentationProxy) {
            installed = true
            return Result(true, "已安装（已存在）")
        }
        val proxy = runCatching { InstrumentationProxy(current, context.applicationContext) }.getOrNull()
            ?: return Result(false, "创建 InstrumentationProxy 失败")
        val ok = HiddenApi.setInstanceObject(thread, "mInstrumentation", proxy)
        if (ok) installed = true
        Logger.i("ActivityThreadHook.install: ${if (ok) "ok" else "failed"}")
        return Result(ok, if (ok) "已接管 newActivity" else "写入 mInstrumentation 失败")
    }

    fun isInstalled(): Boolean = installed
}
