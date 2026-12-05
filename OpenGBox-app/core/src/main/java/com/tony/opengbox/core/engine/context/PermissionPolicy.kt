package com.tony.opengbox.core.engine.context

import android.content.Context
import android.content.pm.PackageManager

/**
 * 容器内的运行时权限策略。
 *
 * 问题：guest 调 `checkSelfPermission` 时如果直接走宿主，拿到的是**宿主的授权状态** ——
 * 宿主没申请过的权限一律 `DENIED`，于是相机、定位、通知、联系人这些功能在容器里直接不可用。
 * 而 `requestPermissions` 即便弹出系统框，结果也只回到宿主 Activity，guest 收不到回调。
 *
 * 策略与 GBox 一致（`docs/04 §2.3` 的权限分流表）：
 *
 * - **默认一律 `GRANTED`** —— 容器自己掌控 guest 能访问什么，数据面靠路径重定向与
 *   服务应答来隔离，而不是靠系统权限
 * - **少数敏感权限透传宿主真实状态** —— 短信与通话这类会真的产生费用的能力，
 *   不该因为装进容器就被静默放行
 *
 * 这样 `requestPermissions` 基本不会被触发（`checkSelfPermission` 已返回授予），
 * 也就不需要再做权限回调的转发。
 */
object PermissionPolicy {

    /** 需要转问宿主的权限：会产生真实费用或涉及真实身份。 */
    private val PASSTHROUGH: Set<String> = setOf(
        "android.permission.SEND_SMS",
        "android.permission.READ_SMS",
        "android.permission.RECEIVE_SMS",
        "android.permission.RECEIVE_MMS",
        "android.permission.RECEIVE_WAP_PUSH",
        "android.permission.CALL_PHONE",
        "android.permission.READ_PHONE_STATE",
        "android.permission.READ_PHONE_NUMBERS",
        "android.permission.PROCESS_OUTGOING_CALLS",
    )

    /** 容器内不需要真实权限的「存储类」：路径已被重定向到容器私有目录。 */
    private val STORAGE_EQUIVALENTS: Set<String> = setOf(
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.WRITE_EXTERNAL_STORAGE",
        "android.permission.MANAGE_EXTERNAL_STORAGE",
        "android.permission.ACCESS_MEDIA_LOCATION",
    )

    fun isPassthrough(permission: String?): Boolean =
        permission != null && PASSTHROUGH.contains(permission)

    fun isStorageEquivalent(permission: String?): Boolean =
        permission != null && STORAGE_EQUIVALENTS.contains(permission)

    /**
     * @param base 宿主 Context，用于查真实授权状态（仅 [PASSTHROUGH] 会用到）
     * @return [PackageManager.PERMISSION_GRANTED] 或 [PackageManager.PERMISSION_DENIED]
     */
    fun check(permission: String?, base: Context): Int {
        if (permission.isNullOrEmpty()) return PackageManager.PERMISSION_DENIED
        if (isPassthrough(permission)) {
            return runCatching {
                if (base.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
                    PackageManager.PERMISSION_GRANTED
                } else {
                    PackageManager.PERMISSION_DENIED
                }
            }.getOrDefault(PackageManager.PERMISSION_DENIED)
        }
        // 其余（含存储类、相机、定位、通知、联系人、日历、麦克风…）一律视为已授予
        return PackageManager.PERMISSION_GRANTED
    }

    /** 便于日志与自检：该权限最终按哪种方式应答。 */
    fun explain(permission: String?): String = when {
        permission.isNullOrEmpty() -> "denied(空)"
        isPassthrough(permission) -> "passthrough(宿主)"
        isStorageEquivalent(permission) -> "granted(容器私有目录)"
        else -> "granted(容器内)"
    }
}
