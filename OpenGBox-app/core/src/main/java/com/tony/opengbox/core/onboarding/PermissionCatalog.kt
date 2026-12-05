package com.tony.opengbox.core.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.tony.opengbox.core.engine.extension.access.AccessibilitySupport
import com.tony.opengbox.core.engine.extension.overlay.OverlaySupport

/**
 * 引导流程里的"权限"环节：清单、状态判定、跳转方式。
 *
 * 只列**容器真正用得上**的权限，并且分两类处理：
 * - **运行时权限**：一次系统弹窗就能给（`GET_ACCOUNTS`、API≤32 的 `READ_EXTERNAL_STORAGE`）；
 * - **特殊权限**：只能跳系统设置页手动开（悬浮窗、安装未知应用、无障碍）。
 *
 * 为什么不在引导里强制：任何一项拒绝都不影响"能不能打开应用"，只影响对应能力
 * （读账号 / 悬浮球 / 自更新 / guest 无障碍）。所以引导只做"提示 + 一键授予 + 随时可跳过"，
 * 状态在设置页也随时能改。
 */
data class PermissionItem(
    val id: String,
    val title: String,
    /** 一句话说明"不给会怎样" —— 比抽象的权限名有用。 */
    val reason: String,
    val kind: Kind,
    /** 运行时权限的真实权限串（其它类型为空）。 */
    val permissions: List<String> = emptyList(),
) {
    enum class Kind {
        /** 系统弹窗授权（`requestPermissions`）。 */
        RUNTIME,

        /** `SYSTEM_ALERT_WINDOW`：只能去设置页开。 */
        OVERLAY,

        /** `REQUEST_INSTALL_PACKAGES`：只能去设置页开（自更新用）。 */
        INSTALL_PACKAGES,

        /** 无障碍服务：只能去设置页手动启用。 */
        ACCESSIBILITY,
    }
}

object PermissionCatalog {

    const val ID_ACCOUNTS = "accounts"
    const val ID_STORAGE = "storage"
    const val ID_OVERLAY = "overlay"
    const val ID_INSTALL = "install"
    const val ID_ACCESSIBILITY = "accessibility"

    /**
     * 引导页要展示的权限清单。
     *
     * @param sdkInt 仅用于按系统版本裁剪条目（API 33 起存储权限对 targetSdk 28 已无意义）
     */
    fun items(sdkInt: Int = Build.VERSION.SDK_INT): List<PermissionItem> = buildList {
        add(
            PermissionItem(
                id = ID_ACCOUNTS,
                title = "读取账号",
                reason = "把设备上已有的 Google 账号提供给容器内的应用，免去重复登录。",
                kind = PermissionItem.Kind.RUNTIME,
                permissions = listOf(Manifest.permission.GET_ACCOUNTS),
            ),
        )
        if (sdkInt <= 32) {
            add(
                PermissionItem(
                    id = ID_STORAGE,
                    title = "读取存储",
                    reason = "直接读取下载目录里的安装包；不给也能用文件选择器导入。",
                    kind = PermissionItem.Kind.RUNTIME,
                    permissions = listOf(Manifest.permission.READ_EXTERNAL_STORAGE),
                ),
            )
        }
        add(
            PermissionItem(
                id = ID_OVERLAY,
                title = "悬浮窗",
                reason = "显示悬浮球；容器内应用的悬浮窗也依赖它，否则会闪退。",
                kind = PermissionItem.Kind.OVERLAY,
            ),
        )
        add(
            PermissionItem(
                id = ID_INSTALL,
                title = "安装应用",
                reason = "应用内自更新要把下载好的 APK 交给系统安装器。",
                kind = PermissionItem.Kind.INSTALL_PACKAGES,
            ),
        )
        add(
            PermissionItem(
                id = ID_ACCESSIBILITY,
                title = "无障碍服务",
                reason = "让容器内的应用收到无障碍事件（自动点击类应用需要），只能手动开启。",
                kind = PermissionItem.Kind.ACCESSIBILITY,
            ),
        )
    }

    /** 需要一次系统弹窗申请的权限串（去重、保持顺序）。 */
    fun runtimePermissions(items: List<PermissionItem>): List<String> =
        items.filter { it.kind == PermissionItem.Kind.RUNTIME }
            .flatMap { it.permissions }
            .distinct()

    fun isGranted(context: Context, item: PermissionItem): Boolean = when (item.kind) {
        PermissionItem.Kind.RUNTIME -> item.permissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

        PermissionItem.Kind.OVERLAY -> OverlaySupport.status(context).granted

        PermissionItem.Kind.INSTALL_PACKAGES ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) true
            else runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

        PermissionItem.Kind.ACCESSIBILITY -> AccessibilitySupport.isEnabled(context)
    }

    /** 特殊权限的跳转 Intent（运行时权限返回 null —— 那个走弹窗）。 */
    fun settingsIntent(context: Context, item: PermissionItem): Intent? = when (item.kind) {
        PermissionItem.Kind.OVERLAY -> OverlaySupport.requestIntent(context)

        PermissionItem.Kind.INSTALL_PACKAGES -> Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        PermissionItem.Kind.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        PermissionItem.Kind.RUNTIME -> null
    }

    /** 授予进度（已授予项数）。 */
    fun grantedCount(context: Context, items: List<PermissionItem>): Int =
        items.count { isGranted(context, it) }
}
