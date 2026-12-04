package com.tony.opengbox.core.engine.logger

/**
 * 容器引擎的统一日志入口（对应 GBox 的 `com.vlite.sdk.logger`，3 个类）。
 *
 * 为什么要包一层而不是到处 `android.util.Log`：
 * 1. **统一开关**：release 包可以整体降级到 WARN，debug 包全开；
 * 2. **统一前缀**：所有引擎日志都带 `OpenGBoxTrace`，`adb logcat -s OpenGBoxTrace` 一网打尽；
 * 3. **可替换**：[Logger.sink] 可以换成把日志写进 `files/trace/` 的实现（真机抓协议时用）。
 */
object Logger {

    enum class Level(val priority: Int) {
        VERBOSE(2),
        DEBUG(3),
        INFO(4),
        WARN(5),
        ERROR(6),
        NONE(99),
    }

    /** 默认 tag，与容器其它部分（ProxyActivity/ServiceHook）保持一致。 */
    const val TAG = "OpenGBoxTrace"

    @Volatile
    var minLevel: Level = Level.INFO

    /** 自定义输出（默认 `android.util.Log`）；null 表示用默认实现。 */
    @Volatile
    var sink: ((Level, String, Throwable?) -> Unit)? = null

    fun v(message: String, throwable: Throwable? = null) = log(Level.VERBOSE, message, throwable)

    fun d(message: String, throwable: Throwable? = null) = log(Level.DEBUG, message, throwable)

    fun i(message: String, throwable: Throwable? = null) = log(Level.INFO, message, throwable)

    fun w(message: String, throwable: Throwable? = null) = log(Level.WARN, message, throwable)

    fun e(message: String, throwable: Throwable? = null) = log(Level.ERROR, message, throwable)

    fun log(level: Level, message: String, throwable: Throwable? = null) {
        if (level.priority < minLevel.priority) return
        val custom = sink
        if (custom != null) {
            runCatching { custom(level, message, throwable) }
            return
        }
        // 三参重载在不同 API 上有歧义，这里统一拼成一条文本，避免依赖具体重载
        val text = if (throwable == null) message else "$message | ${throwable.javaClass.simpleName}: ${throwable.message}"
        runCatching {
            when (level) {
                Level.VERBOSE -> android.util.Log.v(TAG, text)
                Level.DEBUG -> android.util.Log.d(TAG, text)
                Level.INFO -> android.util.Log.i(TAG, text)
                Level.WARN -> android.util.Log.w(TAG, text)
                Level.ERROR -> android.util.Log.e(TAG, text)
                Level.NONE -> Unit
            }
        }
    }

    /** 纯逻辑：判断某级别在当前阈值下是否输出（便于单测）。 */
    fun shouldLog(level: Level, threshold: Level = minLevel): Boolean =
        level.priority >= threshold.priority && threshold != Level.NONE
}
