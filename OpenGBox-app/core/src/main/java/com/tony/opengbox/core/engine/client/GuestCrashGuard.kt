package com.tony.opengbox.core.engine.client

import android.content.res.Resources
import android.os.Looper
import android.os.RemoteException

/**
 * guest 进程的**容错网**：把"容器固有"的后台线程异常记下来，别让它把整个进程带走。
 *
 * 为什么需要它：容器里的 guest 拿到的不是真系统环境 —— 有些调用在我们这里是
 * "查不到 / 没实现"，而 guest 恰好没有 try/catch 就让它冒泡到线程顶。Android 的默认
 * 行为是**任何线程**抛未捕获异常都杀进程，于是一个"取图标失败"就能让 Play Store 整页消失。
 *
 * 实测案例（API 35 / Play Store 40.0.13）：
 * ```
 * FATAL EXCEPTION: bgExecutor #2
 * Resources$NotFoundException: Drawable ... with resource ID #0x7f08031b
 *   Caused by: Resources$NotFoundException: Resource ID #0x7f0800e6
 * ```
 * 后台线程取图标失败 → 进程被 SIGKILL → 容器页被 finish → 首页永远转圈。
 *
 * 规则：
 * - **主线程永不吞**：主线程崩了，吞掉只会留下一个卡死的界面，如实让它崩、留堆栈；
 * - 只吞"容器固有"类型（资源找不到、RemoteException、SecurityException、缺类缺方法），
 *   其它异常照旧抛给系统 —— 宁可暴露真 bug。
 */
object GuestCrashGuard {

    @Volatile
    private var installed: Thread.UncaughtExceptionHandler? = null

    @Volatile
    private var watchdogStarted = false

    /**
     * 装上容错网。可重复调用：应用自己可能在 `Application.onCreate` 里替换默认处理器
     * （Play Store 就有自己的 CrashDetector），所以创建完 Application 之后要再包一层。
     */
    fun install(log: (String) -> Unit) {
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (current === installed) return
        val handler = Thread.UncaughtExceptionHandler { thread, error ->
            val isMain = thread === Looper.getMainLooper()?.thread
            val tolerated = !isMain && tolerable(error)
            log(
                "guest 未捕获异常：${thread.name}（主线程=$isMain）" +
                    "${error.javaClass.name}: ${error.message?.take(160)} 容错=$tolerated",
            )
            if (!tolerated) {
                // 交回原来那一层（通常是 RuntimeInit 的 KillApplicationHandler 或应用的
                // 崩溃上报），真正的崩溃仍然保留完整堆栈与 tombstone。
                current?.uncaughtException(thread, error)
            }
        }
        installed = handler
        Thread.setDefaultUncaughtExceptionHandler(handler)
        startWatchdog(log, handler)
    }

    /**
     * 看门狗：有些应用会给自己的线程池**逐个线程**装 uncaught handler（Play Store 的
     * CrashDetector 就这么干），默认处理器因此从不会被调用 —— 实测我们的日志一行都没打印，
     * 进程照样被 SIGKILL。这里定期把我们的处理器补到那些线程上（主线程除外），
     * 让"容器固有异常"有机会被容错掉。
     */
    private fun startWatchdog(log: (String) -> Unit, handler: Thread.UncaughtExceptionHandler) {
        if (watchdogStarted) return
        watchdogStarted = true
        Thread({
            var stamped = 0
            while (true) {
                runCatching {
                    // 应用可能在任何时刻换掉默认处理器（Play Store 的 CrashDetector 是懒安装），
                    // 这里定期抢回来，否则容错网形同虚设。
                    if (Thread.getDefaultUncaughtExceptionHandler() !== handler) {
                        Thread.setDefaultUncaughtExceptionHandler(handler)
                    }
                    val main = Looper.getMainLooper()?.thread
                    Thread.getAllStackTraces().keys.forEach { t ->
                        if (t === Thread.currentThread() || t === main) return@forEach
                        if (t.uncaughtExceptionHandler !== handler) {
                            t.uncaughtExceptionHandler = handler
                            stamped++
                        }
                    }
                }
                if (stamped in 1..3) log("容错网：已接管 $stamped 个后台线程的异常处理")
                Thread.sleep(250)
            }
        }, "opengbox-crash-guard").apply { isDaemon = true }.start()
    }

    private fun tolerable(error: Throwable): Boolean {
        val chain = generateSequence(error as Throwable?) { it.cause }.toList()
        return chain.any { e ->
            when (e) {
                is Resources.NotFoundException -> true
                is RemoteException -> true
                is SecurityException -> true
                is ClassNotFoundException -> true
                is NoClassDefFoundError -> true
                is NoSuchMethodException -> true
                is NoSuchFieldException -> true
                is IllegalArgumentException ->
                    e.message?.contains("Unknown package") == true
                is IllegalStateException ->
                    // microG 侧的 "provider 未初始化" 一类问题不影响主链路
                    e.message?.contains("Unknown URL") == true
                else -> false
            }
        }
    }
}
