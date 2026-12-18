package com.tony.opengbox.core.engine.extension.access

import com.tony.opengbox.core.engine.client.GuestApkFiles
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import com.tony.opengbox.core.engine.model.InstalledApp

/**
 * guest 无障碍服务的识别与事件过滤（纯逻辑为主，可 JVM 单测）。
 *
 * 现实约束（必须先说清）：Android 的 `AccessibilityService` **只能由系统绑定**，
 * 而容器里的应用没进 PackageManager，系统永远看不到它们。
 * 所以"把 guest 的无障碍服务跑起来"只能是**宿主代跑**：
 *
 * ```
 * 宿主 AccessibilityBridgeService（系统绑定的是它）
 *      └─ 收到 AccessibilityEvent
 *           └─ AccessibilityRouter 按 guest 自己的配置过滤
 *                └─ GuestAccessibilityHost 里实例化的 guest AccessibilityService.onAccessibilityEvent(...)
 * ```
 *
 * 这条链路里，**事件是真实的**（来自系统），但 guest 服务拿到的"能力"是受限的：
 * `getRootInActiveWindow()` / `performGlobalAction()` 依赖系统侧的 service connection，
 * 代跑实例没有，因此这类调用会返回 null / false（见 [GuestAccessibilityHost]）。
 */
data class AccessibilityConfig(
    val eventTypes: Int = 0,
    val feedbackType: Int = 0,
    val flags: Int = 0,
    val packageNames: List<String> = emptyList(),
    val notificationTimeout: Long = 0L,
) {
    companion object {
        /** 与 `android:accessibilityEventTypes="typeAllMask"` 等价的默认值。 */
        const val MASK_ALL = 0xFFFFFFFF.toInt()
    }
}

/** 按 guest 自己声明的配置过滤事件（纯函数）。 */
object AccessibilityFilter {

    /**
     * @param config guest 在 `accessibility-service` XML 里声明的配置
     * @param eventType `AccessibilityEvent.eventType`
     * @param sourcePackage 事件来源包名
     */
    fun accepts(config: AccessibilityConfig, eventType: Int, sourcePackage: String?): Boolean {
        val types = if (config.eventTypes == 0) AccessibilityConfig.MASK_ALL else config.eventTypes
        if (types and eventType == 0) return false

        if (config.packageNames.isNotEmpty()) {
            val source = sourcePackage ?: return false
            // 允许通配：com.foo.* 匹配 com.foo.bar
            val matched = config.packageNames.any { declared ->
                when {
                    declared == "*" -> true
                    declared.endsWith(".*") -> source.startsWith(declared.removeSuffix("*"))
                    else -> declared == source
                }
            }
            if (!matched) return false
        }
        return true
    }
}

/** 扫描容器应用里声明的无障碍服务（用包管理器解析归档 APK 的清单）。 */
class AccessibilityRegistry(private val context: Context) {

    data class Entry(
        val app: InstalledApp,
        val className: String,
        /** manifest 里声明的 meta-data 资源 id（读取配置用；0 表示没声明）。 */
        val configResId: Int,
        val configAssetPackagePath: String,
    ) {
        val key: String get() = "${app.instanceKey}/$className"
    }

    fun scan(app: InstalledApp): List<Entry> {
        val infos = runCatching {
            GuestApkFiles.packageInfo(context.packageManager, app,
                PackageManager.GET_SERVICES or PackageManager.GET_META_DATA,
            )?.services?.toList().orEmpty()
        }.getOrDefault(emptyList())

        return infos.filter { isAccessibilityService(it) }.mapNotNull { info ->
            val className = info.name ?: return@mapNotNull null
            val resId = info.metaData?.getInt(META_DATA_KEY, 0) ?: 0
            Entry(
                app = app,
                className = className,
                configResId = resId,
                configAssetPackagePath = app.apkPath,
            )
        }
    }

    fun serviceDeclaresAccessibility(info: ServiceInfo): Boolean = isAccessibilityService(info)

    private fun isAccessibilityService(info: ServiceInfo): Boolean {
        // 唯一可靠的判据：声明了 BIND_ACCESSIBILITY_SERVICE 权限
        return info.permission == PERMISSION
    }

    companion object {
        const val PERMISSION = "android.permission.BIND_ACCESSIBILITY_SERVICE"
        const val META_DATA_KEY = "android.accessibilityservice"
    }
}
