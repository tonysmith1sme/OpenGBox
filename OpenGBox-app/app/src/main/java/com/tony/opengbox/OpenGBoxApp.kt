package com.tony.opengbox

import android.app.Application
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.application.ActivityThreadHook
import com.tony.opengbox.core.engine.logger.Logger

/**
 * 宿主 Application。
 *
 * 职责：
 * 1. **ActivityThread 托管**必须在任何 Activity 创建前安装（每进程一次）——
 *    之前的安装点在 boot provider（只在主进程跑）与设置页手动触发，槽位进程装不上。
 * 2. **容器级容错**：guest 的 Toast 窗口会被系统拒绝
 *    （`WindowManagerService.doesAddToastWindowRequireToken`），未捕获直接杀进程。
 *    这类"容器环境固有落差"不应让整个容器崩溃，这里识别并记录后继续。
 */
class OpenGBoxApp : Application() {

    override fun onCreate() {
        super.onCreate()
        com.tony.opengbox.core.engine.proxy.reserveRunningSlot(this)
        installCrashTolerance()
        runCatching { ContainerEngine.get(this) }

        // 系统服务接管必须在这里装 —— **Application.onCreate 是进程里最早能跑我们自己代码的点**
        // （ContentProvider 的 onCreate 在它之后才被 ActivityThread 调用）。
        //
        // 晚一步的代价是实打实的：Play Store 的 ClassicApplication.onCreate 里就会去取
        // AccountManager，而 AccountManager 会把 `ServiceManager.getService("account")`
        // 的结果缓存在静态字段里。等 boot provider 再换 `sCache["account"]` 时，
        // 它手里已经握着真系统的 binder，之后 getAccountsByType/getAuthToken 全部绕过容器，
        // 于是 Play Store 永远判定"未登录"。
        runCatching { ContainerEngine.get(this).installObserveTaps() }
            .onFailure { Logger.w("容器接管(Application.onCreate)失败：${it.javaClass.simpleName}: ${it.message}") }

        val hosting = runCatching { ContainerEngine.get(this).settings.activityThreadHosting }
            .getOrDefault(false)
        if (!hosting) {
            Logger.i("activityThreadHosting: 已关闭（AppSettings）")
            return
        }
        val result = runCatching { ActivityThreadHook.install(this) }.getOrNull()
        Logger.i("activityThreadHosting(pid=${android.os.Process.myPid()}): ${result?.note ?: "安装异常"}")
    }

    /**
     * 识别"跨进程窗口/身份"类未捕获异常并吞掉。
     *
     * 真机/模拟器实测：microG Vending 启动时弹 Toast，系统在
     * `doesAddToastWindowRequireToken` 处拒绝（guest 用的 token 不属于自己），
     * 异常冒到主线程 → 进程直接死。容器里这类失败是预期的，
     * 记录后不杀进程，用户至少还能看到界面。
     */
    private fun installCrashTolerance() {
        com.tony.opengbox.core.diagnostics.CrashReporter.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // 崩溃治理：无论容忍还是致命，都先记一条（聚类在 CrashStore 里做）
            runCatching {
                com.tony.opengbox.core.diagnostics.CrashReporter.record(
                    error = error,
                    phase = if (isContainerTolerable(error)) "tolerated" else "fatal",
                )
            }
            if (isContainerTolerable(error)) {
                Logger.w(
                    "已容忍容器异常（不杀进程）: " + error.javaClass.simpleName + ": " + error.message +
                        " thread=" + thread.name,
                )
                // 栈落盘：logcat 里看不到（异常被我们吞了），文件最可靠
                runCatching {
                    val dir = java.io.File(filesDir, "diag").apply { mkdirs() }
                    java.io.File(dir, "tolerated.log").appendText(
                        System.currentTimeMillis().toString() + " " + error.javaClass.name + ": " +
                            error.message + "\n" + error.stackTraceToString() + "\n\n",
                    )
                }
                // 主线程异常会让 Looper 退出（loopOnce 抛出 -> loop 返回），
                // 之后所有窗口/绘制消息都不再处理，宿主窗口永远 add 不上。
                // 这里重新进入消息循环，让 ActivityThread 能继续跑。
                if (thread === android.os.Looper.getMainLooper().thread) {
                    Logger.w("主线程 Looper 已退出，重新进入循环（容器容错）")
                    runCatching { android.os.Looper.loop() }
                }
                // 让容器页重新绘制：吞异常会中断当前 layout/draw 消息
                runCatching { ContainerEngine.get(this).recoveryHook?.invoke() }
            } else {
                previous?.uncaughtException(thread, error)
            }
        }
    }

    private fun isContainerTolerable(error: Throwable): Boolean {
        val chain = generateSequence(error as Throwable?) { it.cause }.toList()
        return chain.any { e ->
            val name = e.javaClass.name
            val msg = (e.message ?: "").lowercase()
            val frames = e.stackTrace.take(24).joinToString(" ") { it.className + "#" + it.methodName }
            name.contains("BadTokenException") ||
                msg.contains("doesaddtoastwindowrequiretoken") ||
                msg.contains("not allowed to add toast window") ||
                frames.contains("doesAddToastWindowRequireToken")
        }
    }
}
