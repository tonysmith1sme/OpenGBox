package com.tony.opengbox.core.engine.client

import android.content.res.Resources
import android.os.Looper
import android.os.RemoteException
import com.tony.opengbox.core.diagnostics.CrashReporter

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
    fun install(@Suppress("UNUSED_PARAMETER") log: (String) -> Unit) {
        // 注意：这里**不能**用调用方传进来的 log —— 那个 lambda 多数是往"步骤列表"里塞，
        // 等容器页 attach 结束时才一次性刷出去；运行时异常发生在之后，就永远看不到。
        // 容错网的日志必须直接进 engine.log。
        val emit: (String) -> Unit = { com.tony.opengbox.core.engine.logger.Logger.i(it) }
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (current === installed) return
        val handler = Thread.UncaughtExceptionHandler { thread, error ->
            val isMain = thread === Looper.getMainLooper()?.thread
            val tolerated = !isMain && tolerable(error)
            // 先记录，再交回原处理器。第三方处理器可能终止进程，宿主收不到回调。
            if (!tolerated) CrashReporter.recordUncaught(error, tolerated = false)
            emit(
                "guest 未捕获异常（主线程=$isMain）${error.javaClass.name} 容错=$tolerated",
            )
            if (!tolerated) {
                // 交回原来那一层（通常是 RuntimeInit 的 KillApplicationHandler 或应用的
                // 崩溃上报），真正的崩溃仍然保留完整堆栈与 tombstone。
                current?.uncaughtException(thread, error)
            }
        }
        installed = handler
        Thread.setDefaultUncaughtExceptionHandler(handler)
        startWatchdog(emit, handler)
    }

    /**
     * 看门狗：有些应用会给自己的线程池**逐个线程**装 uncaught handler（Play Store 的
     * CrashDetector 就这么干），默认处理器因此从不会被调用 —— 实测我们的日志一行都没打印，
     * 进程照样被 SIGKILL。这里定期把我们的处理器补到那些线程上（主线程除外），
     * 让"容器固有异常"有机会被容错掉。
     */
    private fun startWatchdog(emit: (String) -> Unit, handler: Thread.UncaughtExceptionHandler) {
        if (watchdogStarted) return
        watchdogStarted = true
        Thread({
            var stamped = 0
            var reportedError = false
            var ticks = 0
            while (true) {
                try {
                    // 应用可能在任何时刻换掉默认处理器（Play Store 的 CrashDetector 是懒安装），
                    // 这里定期抢回来，否则容错网形同虚设。
                    if (Thread.getDefaultUncaughtExceptionHandler() !== handler) {
                        Thread.setDefaultUncaughtExceptionHandler(handler)
                    }
                    val main = Looper.getMainLooper()?.thread
                    val threads = runCatching { Thread.getAllStackTraces().keys.toList() }
                        .getOrElse {
                            if (!reportedError) {
                                reportedError = true
                                emit("容错网：枚举线程失败 ${it.javaClass.simpleName}: ${it.message}")
                            }
                            emptyList()
                        }
                    threads.forEach { t ->
                        if (t === Thread.currentThread() || t === main) return@forEach
                        runCatching {
                            if (t.uncaughtExceptionHandler !== handler) {
                                t.uncaughtExceptionHandler = handler
                                stamped++
                            }
                        }.onFailure {
                            if (!reportedError) {
                                reportedError = true
                                emit("容错网：装线程失败 ${it.javaClass.simpleName}: ${it.message}")
                            }
                        }
                    }
                    ticks++
                    // 前几次接管 + 每 4 秒心跳：确认看门狗真的活着（否则容错网等于没有）
                    if (stamped in 1..5 || ticks % 16 == 0) {
                        emit("容错网：已接管 $stamped 个后台线程（在线程 ${threads.size} 个）")
                    }
                } catch (t: Throwable) {
                    if (!reportedError) {
                        reportedError = true
                        emit("容错网：看门狗异常 ${t.javaClass.simpleName}: ${t.message}")
                    }
                }
                // **间隔要够长**。
                //
                // 这个循环体里每一次都调 `Thread.getAllStackTraces()` —— 那会
                // suspend 所有线程再逐个取栈，是极重的操作。原来 150ms 一次，
                // 实测把容器主线程的消息处理严重拖慢：
                //   `postAtFrontOfQueue` 投递的 Service 创建任务 90 秒都没轮到执行，
                //   于是 gRPC 端点起不来、InstallQueue/Init 永久 PENDING、首页一直转圈。
                // 改成 3 秒一次：接管新线程的时机稍晚，但代价可以忽略，
                // 而主线程的实时性回来了。
                try {
                    Thread.sleep(3000)
                } catch (ignored: InterruptedException) {
                    // 被中断也要继续：容错网不能因为一次中断就永久失效
                }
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
                    e.message?.contains("Unknown URL") == true ||
                        // 容器的 Service 创建策略会让部分 Service 在非主线程 onBind/onCreate
                        // 里碰到 Lifecycle 的主线程断言：
                        //   IllegalStateException: Method handleLifecycleEvent must be called on the main thread
                        // 这是**我们**的调用线程选择带来的，不是 guest 自己的 bug。
                        // 真机上这个 Service 由 AMS 在主线程创建，永远不会抛。
                        // 不吞掉的话整个容器进程会被 kill（实测 GoogleApiHandler 线程上
                        // 一次就带走进程），代价远大于收益。
                        e.message?.contains("handleLifecycleEvent must be called on the main thread") == true ||
                        e.message?.contains("must be called on the main thread") == true
                else -> false
            }
        }
    }
}
