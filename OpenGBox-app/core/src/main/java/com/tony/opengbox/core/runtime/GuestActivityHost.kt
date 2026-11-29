package com.tony.opengbox.core.runtime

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
import com.tony.opengbox.core.model.InstalledApp
import dalvik.system.PathClassLoader
import java.io.File
import java.lang.reflect.Method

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

    data class Outcome(
        val ok: Boolean,
        val message: String,
        val steps: List<String>,
    )

    private var guest: Activity? = null
    private var guestContext: GuestContext? = null
    private var guestApplication: android.app.Application? = null
    private val steps = mutableListOf<String>()

    /** 供代理页实时展示的日志（bindService/startActivity/策略命中）。 */
    fun diagnostics(): List<String> = synchronized(steps) { steps.toList() }

    private fun logLine(message: String) {
        synchronized(steps) { steps += message }
    }

    fun start(
        app: InstalledApp,
        container: ViewGroup,
        componentOverride: String? = null,
        originalIntentUri: String? = null,
    ): Outcome {
        steps.clear()
        val apk = File(app.apkPath)
        if (!apk.isFile) return fail("APK 不存在：${app.apkPath}")

        val component = componentOverride?.takeIf { it.isNotBlank() }
            ?: app.launchComponent
            ?: return fail("该 APK 没有可启动的 Activity")
        val cn = ComponentName.unflattenFromString(component)
            ?: return fail("组件名无法解析：$component")

        return runCatching {
            val engine = com.tony.opengbox.core.ContainerEngine.get(host)

            // 1) 存储隔离（native 库、odex 都要落在容器私有目录里）
            val storage = GuestStorage(engine.paths.root, app.packageName).ensure()

            // 2) native 库解包 + 类加载器（DexClassLoader 带 librarySearchPath）
            val nativeLibs = GuestNativeLibs(File(storage.base, "native")).extract(apk)
            when {
                nativeLibs.hasLibs -> logLine("guest native：${nativeLibs.files.size} 个 .so（${nativeLibs.abi}）")
                nativeLibs.abi != null -> logLine("guest native：有 ${nativeLibs.abi} 目录但没解出 .so")
                else -> logLine("guest native：该 APK 没有本机可用的 .so")
            }
            val loader = GuestLoader.create(
                apk = apk,
                optDir = File(storage.base, "odex"),
                libDir = nativeLibs.libDir,
                parent = ClassLoader.getSystemClassLoader().parent,
            )
            logLine("ClassLoader: ${loader.javaClass.simpleName}")

            val clazz = loader.loadClass(cn.className)
            logLine("已加载 ${cn.className}")

            // 3) 独立 Resources + 设备环境（Locale）
            val resources = buildResources(apk)
            val profile = engine.deviceProfile()
            if (DeviceEnvInjector.applyLocale(resources, profile)) {
                logLine("设备环境：Locale=${profile.locale}")
            }

            // 4) 反检测 + 完整性拦截
            val ioStatus = NativeIo.ensureLoaded()
            logLine("native IO 重定向：${ioStatus.name}")
            if (ioStatus == NativeIo.Status.LOADED) {
                val applied = NativeIo.applyRules(
                    app = app,
                    guestDataDir = "/data/data/${app.packageName}",
                    guestExternalDir = "/storage/emulated/0/Android/data/${app.packageName}",
                    hostDataDir = storage.base.absolutePath,
                    hostExternalDir = storage.external.absolutePath,
                )
                logLine("IO 规则下发：${if (applied) "成功" else "失败"}")
            }

            // 反检测（照搬 GBox：按包点名 + 隐藏 Hook/伪装 /proc/self）
            val antiStore = com.tony.opengbox.core.antidetect.AntiDetectStore(host)
            val antiConfig = antiStore.get(app.packageName)
            if (antiConfig.anyEnabled) {
                val ok = com.tony.opengbox.core.antidetect.AntiDetectApplier { logLine(it) }
                    .apply(app.packageName, antiConfig)
                logLine("反检测开关：${if (ok) "已下发" else "降级（native 未就绪）"}")
            }

            val traceSink = if (com.tony.opengbox.core.integrity.TraceSettings(host).enabled) {
                com.tony.opengbox.core.integrity.TraceSink(host, app.packageName).also {
                    logLine("协议抓取已开启：${it.path()}")
                }
            } else null

            val integrityInterceptor = com.tony.opengbox.core.integrity.IntegrityBindInterceptor(
                context = host,
                manager = engine.integrity,
                antiDetectStore = antiStore,
                sink = traceSink,
            ) { logLine(it) }
            logLine("完整性策略：${engine.integrity.settings.strategy.id}")
            android.util.Log.i("OpenGBoxTrace", "container start: strategy=${engine.integrity.settings.strategy.id}")

            // 4) Context（含 M5 的 PackageManager 应答层）
            val packageManager = com.tony.opengbox.core.gmscompat.GuestPackageManager(
                host.packageManager,
                engine.gmsPackageState(),
            )
            logLine("PackageManager 应答层：GMS=${engine.gmsPackageState().gmsInstalled}")

            val ctx = GuestContext(
                hostContext = host,
                guestPackage = app.packageName,
                guestClassLoader = loader,
                guestResources = resources,
                storage = storage,
                integrityInterceptor = integrityInterceptor,
                packageManagerOverride = packageManager,
                traceSink = traceSink,
                onLog = { logLine(it) },
            )
            guestContext = ctx

            // 5) 实例化 + attach
            val activity = clazz.getDeclaredConstructor().newInstance() as Activity
            val info = findActivityInfo(apk, cn) ?: ActivityInfo().apply {
                packageName = app.packageName
                name = cn.className
            }
            info.applicationInfo?.apply {
                sourceDir = apk.absolutePath
                publicSourceDir = apk.absolutePath
                // guest 用 ApplicationInfo.nativeLibraryDir 自行加载 .so 时也能找到
                nativeLibs?.libDir?.let { nativeLibraryDir = it.absolutePath }
            }
            info.packageName = app.packageName

            val intent = buildGuestIntent(cn, originalIntentUri)
            guestApplication = createGuestApplication(loader, info, ctx)?.also {
                logLine("guest Application: ${it.javaClass.name}")
            }
            attach(activity, ctx, info, intent)
            steps += "attach: ${activity.javaClass.simpleName}"

            if (info.theme != 0) {
                runCatching { activity.setTheme(info.theme) }
            }

            // 5) 生命周期
            invokeLifecycle(activity, "onCreate", Bundle::class.java to null)
            invokeLifecycle(activity, "onStart")
            invokeLifecycle(activity, "onResume")
            steps += "生命周期: onCreate → onStart → onResume"

            // 6) 把 guest 的画面挂进来
            val decor = activity.window?.decorView
                ?: return fail("guest 没有创建 Window（可能不支持无 ActivityThread 的 attach）")
            (decor.parent as? ViewGroup)?.removeView(decor)
            container.addView(
                decor,
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            steps += "已嵌入 guest 视图（容器模式运行中）"

            guest = activity
            Outcome(true, "容器模式：${app.label}", steps.toList())
        }.getOrElse { t ->
            t.printStackTrace()
            val root = generateSequence(t as Throwable?) { it.cause }.last()
            fail("${root.javaClass.name}: ${root.message}", t)
        }
    }

    fun resume() = guard { guest?.let { invokeLifecycle(it, "onResume") } }

    fun pause() = guard { guest?.let { invokeLifecycle(it, "onPause") } }

    fun stop() = guard { guest?.let { invokeLifecycle(it, "onStop") } }

    fun destroy() = guard {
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

    private fun fail(message: String, t: Throwable? = null): Outcome {        if (t != null) steps += "异常：${t.javaClass.name}"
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

    private fun buildResources(apk: File): Resources {
        val am = AssetManager::class.java.getDeclaredConstructor().newInstance()
        AssetManager::class.java
            .getMethod("addAssetPath", String::class.java)
            .invoke(am, apk.absolutePath)
        return Resources(am, host.resources.displayMetrics, host.resources.configuration)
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
    private fun attach(activity: Activity, ctx: Context, info: ActivityInfo, intent: Intent) {
        val method = findAttachMethod()
            ?: error("找不到 Activity.attach 方法")

        val thread = ActivityThreadCompat.current()
        val instr = hostInstrumentation()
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
        Activity::class.java.getMethod("getInstrumentation").invoke(host) as? Instrumentation
    }.getOrNull()

    private fun invokeLifecycle(activity: Activity, name: String, vararg args: Pair<Class<*>, Any?>) {
        val method = findLifecycleMethod(activity.javaClass, name, args.map { it.first }.toTypedArray())
            ?: return
        method.isAccessible = true
        method.invoke(activity, *args.map { it.second }.toTypedArray())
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
}
