package com.tony.opengbox.core.engine.extension.overlay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * 悬浮窗（`SYSTEM_ALERT_WINDOW`）支持。
 *
 * 两件事：
 * 1. **宿主自己的悬浮球**（见 [FloatingDockService]）——只用宿主权限，可直接验证；
 * 2. **guest 的悬浮窗**：guest 代码调 `WindowManager.addView(TYPE_APPLICATION_OVERLAY)`
 *    时用的是**容器进程的 uid**，所以只要宿主拿到这个权限，guest 的悬浮窗就能显示；
 *    这也是为什么必须在宿主侧申请，而不是在 guest 侧。
 *
 * 注意：`SYSTEM_ALERT_WINDOW` 是特殊权限，只能跳到系统设置由用户手动打开。
 */
object OverlaySupport {

    data class Status(val granted: Boolean, val note: String)

    fun status(context: Context): Status {
        val granted = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        return Status(
            granted = granted,
            note = if (granted) {
                "已授权：宿主悬浮球可用；容器内应用的悬浮窗也会随之生效"
            } else {
                "未授权：容器内应用的悬浮窗（TYPE_APPLICATION_OVERLAY）会失败"
            },
        )
    }

    /** 跳到"显示在其他应用上层"的授权页。 */
    fun requestIntent(context: Context): Intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
