package com.tony.opengbox.core.engine.client

/**
 * `ActivityThread` 的反射访问器。
 *
 * 说明：`ActivityThread.currentActivityThread()` 是系统隐藏 API，但**不是**受限 API（@UnsupportedAppUsage），
 * 通过反射可以稳定拿到当前进程的实例；M2 阶段用它给 `Activity.attach()` 提供参数。
 */
object ActivityThreadCompat {

    fun current(): Any? = runCatching {
        val type = Class.forName("android.app.ActivityThread")
        type.getMethod("currentActivityThread").invoke(null)
    }.getOrNull()
}
