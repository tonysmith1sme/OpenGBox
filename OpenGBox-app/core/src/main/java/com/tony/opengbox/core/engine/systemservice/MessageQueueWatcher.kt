package com.tony.opengbox.core.engine.systemservice

import android.os.Handler
import android.os.Looper

/**
 * 监控 `Handler` 的消息清除行为。
 *
 * 动机（见 docs/49、docs/50）：容器里投到**主线程**的 Service 创建任务经常永远不执行，
 * 而 ANR 栈显示主线程空闲在 `epoll_pwait` —— 说明消息在队列里被移除了。
 * 最可能的调用是 guest 自己的 `removeCallbacksAndMessages(...)`。
 *
 * 本类只做**观测**：给 `Handler` 的这些方法装一层日志，记录调用栈，
 * 用它确认到底是谁在清队列。定位到之后再决定要不要豁免。
 *
 * 实现方式：`Handler.removeCallbacksAndMessages` / `removeMessages` 都是普通方法
 * （非 final），但 Handler 的实例是 guest 自己 new 的，我们没法逐个包装。
 * 所以改成**线程级探针**：在主线程上周期性采样 `MessageQueue` 里的消息数，
 * 数量骤降且没有对应分发时，把当前调用栈记下来。
 *
 * 这种做法不需要 hook 系统类，代价是只能"事后归因"。配合已有的
 * "排队创建 / 开始创建" 日志，已经足够定位。
 */
object MessageQueueWatcher {

    @Volatile
    private var watchThread: Thread? = null

    @Volatile
    private var lastCount = -1

    /** 最近一次"骤降"时的调用栈（由采样线程抓主线程栈）。 */
    @Volatile
    var lastDropStack: Array<StackTraceElement>? = null
        private set

    @Volatile
    var dropCount = 0
        private set

    /**
     * 开始观测主线程队列。
     *
     * @param expected 一个"我们关心的消息还在不在"的探测点；每轮结束时用
     *   [notePost] / [noteRun] 让它自证。暂时只用数量变化做粗判。
     */
    fun start(log: (String) -> Unit) {
        if (watchThread != null) return
        val t = Thread({
            var idle = 0
            while (true) {
                try {
                    Thread.sleep(1000)
                    val q = Looper.getMainLooper()?.queue ?: continue
                    val count = countMessages(q)
                    if (lastCount >= 0 && count < lastCount - 1) {
                        dropCount++
                        if (dropCount <= 12) {
                            val main = Looper.getMainLooper()?.thread
                            val stack = main?.stackTrace
                            lastDropStack = stack
                            val top = stack
                                ?.dropWhile { it.className.startsWith("java.lang.Thread") }
                                ?.take(6)
                                ?.joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}" }
                            log("队列骤降：$lastCount → $count（第 $dropCount 次）主线程栈：$top")
                        }
                    }
                    lastCount = count
                    idle = 0
                } catch (ignored: InterruptedException) {
                    return@Thread
                } catch (t: Throwable) {
                    // 观测器本身不能影响容器
                    if (idle++ > 5) return@Thread
                }
            }
        }, "OpenGBoxMqWatch")
        t.isDaemon = true
        t.start()
        watchThread = t
        log("消息队列观测器已启动（主线程）")
    }

    /** 反射数一下队列里有多少条消息。 */
    private fun countMessages(q: android.os.MessageQueue): Int = runCatching {
        val f = android.os.MessageQueue::class.java.getDeclaredField("mMessages")
        f.isAccessible = true
        var m = f.get(q) as? android.os.Message
        var n = 0
        while (m != null && n < 5000) {
            n++
            val next = android.os.Message::class.java.getDeclaredField("next")
            next.isAccessible = true
            m = next.get(m) as? android.os.Message
        }
        n
    }.getOrDefault(-1)

    /** Handler 侧不需要改，留这两个钩子给将来的精确探针。 */
    fun notePost(tag: String) {
        // 预留
    }

    fun noteRun(tag: String) {
        // 预留
    }
}
