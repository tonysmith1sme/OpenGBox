package com.tony.opengbox

import android.app.Application
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.application.ActivityThreadHook
import com.tony.opengbox.core.engine.logger.Logger

/**
 * 宿主 Application。
 *
 * 关键：ActivityThread 托管（`InstrumentationProxy`）必须在本进程**任何 Activity 创建之前**装好，
 * 否则 `Instrumentation.newActivity` 已经被调用过了，替换不了类。
 * 之前的安装点在 boot provider（provider 只在主进程跑）与设置页手动触发，
 * 槽位进程（`:gN`）永远装不上 —— 这是 Play Store 黑屏的根因之一。
 *
 * Application.onCreate 每个进程都会执行一次，是最合适的时机（GBox 也是这么做的）。
 */
class OpenGBoxApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // 文件日志 + 观察层（幂等）
        runCatching { ContainerEngine.get(this) }

        val hosting = runCatching { ContainerEngine.get(this).settings.activityThreadHosting }
            .getOrDefault(true)
        if (!hosting) {
            Logger.i("activityThreadHosting: 已关闭（AppSettings）")
            return
        }
        val result = runCatching { ActivityThreadHook.install(this) }.getOrNull()
        Logger.i("activityThreadHosting(pid=${android.os.Process.myPid()}): ${result?.note ?: "安装异常"}")
    }
}
