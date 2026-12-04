package com.tony.opengbox.core.runtime

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.tony.opengbox.core.model.InstalledApp

/** 启动结果：把"怎么启动的"如实告诉 UI，便于诊断。 */
sealed interface LaunchResult {
    /** 该应用同时装在宿主系统上，直接用宿主入口启动。 */
    data class Host(val component: String) : LaunchResult

    /** 走容器代理（当前里程碑：`ProxyActivity` 内做 guest 类加载探测）。 */
    data class Proxied(val component: String) : LaunchResult

    data class Failed(val reason: String) : LaunchResult
}

/**
 * 容器运行时入口。
 *
 * 当前实现是**里程碑 M1**：优先走宿主已安装应用；未安装则转 `ProxyActivity` 做 guest 探测。
 * 真正的组件代理（Instrumentation/PMS Hook）在 M2 接入（见 docs/09 §2）。
 */
class ContainerRuntime(private val context: Context) {

    fun launch(app: InstalledApp): LaunchResult {
        val pm = context.packageManager

        // 1) 宿主已安装 → 直接启动（这条路径今天就能用）
        val hostIntent = runCatching { pm.getLaunchIntentForPackage(app.packageName) }.getOrNull()
        if (hostIntent != null) {
            hostIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching {
                context.startActivity(hostIntent)
                LaunchResult.Host(hostIntent.component?.flattenToShortString() ?: app.packageName)
            }.getOrElse { LaunchResult.Failed(it.message ?: "启动失败") }
        }

        // 2) 只在容器库里 → 交给对应槽位的容器页（独立进程）
        val component = app.launchComponent
            ?: return LaunchResult.Failed("该 APK 没有可启动的 Activity")

        // 多开安全：按实例号选进程（同包名不同实例必落不同进程）
        val page = SlotProcesses.componentForInstance(context.packageName, app.instanceId)
        val intent = Intent().apply {
            setComponent(page)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(ProxyActivity.EXTRA_PACKAGE, app.packageName)
            putExtra(ProxyActivity.EXTRA_COMPONENT, ComponentName.unflattenFromString(component)?.flattenToString() ?: component)
            putExtra(ProxyActivity.EXTRA_LABEL, app.label)
            putExtra(ProxyActivity.EXTRA_APK, app.apkPath)
            putExtra(ProxyActivity.EXTRA_SLOT, app.slot)
            putExtra(ProxyActivity.EXTRA_INSTANCE, app.instanceId)
        }
        return runCatching {
            context.startActivity(intent)
            LaunchResult.Proxied(
                "${component} @ ${SlotProcesses.processName(SlotProcesses.indexForInstance(app.instanceId))}" +
                    if (app.instanceId > 1) " #${app.instanceId}" else "",
            )
        }.getOrElse { LaunchResult.Failed(it.message ?: "无法启动容器代理") }
    }

    fun isHostInstalled(packageName: String): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
        }
        true
    }.getOrDefault(false)
}
