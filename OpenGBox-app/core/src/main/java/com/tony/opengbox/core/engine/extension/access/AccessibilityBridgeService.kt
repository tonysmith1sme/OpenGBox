package com.tony.opengbox.core.engine.extension.access

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.tony.opengbox.core.engine.logger.Logger

/**
 * 无障碍代理（宿主侧）。
 *
 * 为什么需要"代理"：Android 只允许**系统**绑定 manifest 里声明的 `AccessibilityService`，
 * 容器里的 guest 应用不可能自己注册一个（它连 PackageManager 都没进）。
 * 所以做法是：宿主声明一个无障碍服务，由用户手动启用；容器内的能力查询经由
 * 这个服务转发。
 *
 * 当前提供的能力：
 * - 报告"无障碍是否已启用"（给设置页与 guest 查询用）；
 * - 事件流（[onAccessibilityEvent]）暂不对外暴露，只做连通性验证；
 *
 * 明确不做的事：不读取用户屏幕内容、不代替用户点击 —— 这两件事属于隐私敏感能力，
 * 本项目不实现（docs/10 的边界仍然有效）。
 */
class AccessibilityBridgeService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        Logger.i("accessibility bridge connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // 转发给容器内 guest 自己的无障碍服务（按它们各自的配置过滤）。
        // 注意：只有用户在"无障碍代理"页显式勾选的服务会收到事件。
        runCatching {
            AccessibilityRouter.ensure(this)
            AccessibilityRouter.dispatch(event)
        }
    }

    override fun onInterrupt() {
        running = false
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        @Volatile
        var running: Boolean = false
            private set
    }
}

/** 无障碍状态的查询与跳转（UI 用）。 */
object AccessibilitySupport {

    data class Status(val enabled: Boolean, val note: String)

    fun status(context: Context): Status {
        val enabled = isEnabled(context)
        return Status(
            enabled = enabled,
            note = if (enabled) {
                "已启用：容器内应用的无障碍查询会经由宿主代理"
            } else {
                "未启用：容器内应用拿不到无障碍能力（需在系统设置里手动开启）"
            },
        )
    }

    fun isEnabled(context: Context): Boolean {
        if (AccessibilityBridgeService.running) return true
        val expected = "${context.packageName}/${AccessibilityBridgeService::class.java.name}"
        val setting = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        return setting.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    fun openSettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ContextCompat.startActivity(context, intent, null) }
    }
}
