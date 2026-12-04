package com.tony.opengbox.core.engine.application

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
                ?: engine.registry.find(guestPkg)
                ?: error("guest 不在容器库：$guestPkg")
            val instance = GuestAppRuntime.get(app, hostContext) {
                android.util.Log.i("OpenGBoxTrace", "instrumentation: $it")
            }
            android.util.Log.i(
                "OpenGBoxTrace",
                "instrumentation.newActivity: ${className?.substringAfterLast('.')} → $target（${app.packageName}）",
            )
            base.newActivity(instance.loader, target, intent)
        }.getOrElse { t ->
            android.util.Log.i(
                "OpenGBoxTrace",
                "instrumentation.newActivity 替换失败（$target）：${t.javaClass.simpleName}: ${t.message}",
            )
            base.newActivity(cl, className, intent)
        }
    }

    // ---- 生命周期：全部转发给原对象 ----

    override fun callActivityOnCreate(activity: Activity?, icicle: Bundle?) =
        base.callActivityOnCreate(activity, icicle)

    override fun callActivityOnStart(activity: Activity?) = base.callActivityOnStart(activity)

    override fun callActivityOnRestart(activity: Activity?) = base.callActivityOnRestart(activity)

    override fun callActivityOnResume(activity: Activity?) = base.callActivityOnResume(activity)

    override fun callActivityOnPause(activity: Activity?) = base.callActivityOnPause(activity)

    override fun callActivityOnStop(activity: Activity?) = base.callActivityOnStop(activity)

    override fun callActivityOnDestroy(activity: Activity?) = base.callActivityOnDestroy(activity)

    override fun callActivityOnSaveInstanceState(activity: Activity, outState: Bundle) =
        base.callActivityOnSaveInstanceState(activity, outState)

    override fun callActivityOnRestoreInstanceState(activity: Activity, savedInstanceState: Bundle) =
        base.callActivityOnRestoreInstanceState(activity, savedInstanceState)

    override fun callActivityOnNewIntent(activity: Activity?, intent: Intent?) =
        base.callActivityOnNewIntent(activity, intent)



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
        android.util.Log.i("OpenGBoxTrace", "ActivityThreadHook.install: ${if (ok) "ok" else "failed"}")
        return Result(ok, if (ok) "已接管 newActivity" else "写入 mInstrumentation 失败")
    }

    fun isInstalled(): Boolean = installed
}
