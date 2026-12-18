package com.tony.opengbox.core.engine.proxy

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.tony.opengbox.core.engine.model.InstalledApp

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
        // 容器优先级：只要容器库里有这个应用，就必须在容器里跑（GBox 语义）。
        // 真机踩坑：测试包恰好也被装到了宿主，宿主优先分支把容器整条链路绕掉了。
        val registeredInContainer = runCatching {
            com.tony.opengbox.core.ContainerEngine.get(context).registry.find(app.packageName) != null
        }.getOrDefault(false)
        val hostIntent = if (registeredInContainer) null
        else runCatching { pm.getLaunchIntentForPackage(app.packageName) }.getOrNull()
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

        // 已释放映射的进程可能还在运行，不能把新应用送进旧应用的进程。
        val engine = com.tony.opengbox.core.ContainerEngine.get(context)
        val index = engine.processSlots.assignExclusive(
            app.processKey,
            SlotProcesses.indexForInstance(app.instanceId),
        ) ?: return LaunchResult.Failed("没有空闲的独立进程槽位")
        // 启动**组件桩**而不是 Slot 页：由系统的 Instrumentation.newActivity 把桩换成
        // guest 的真实类（ActivityThread 托管），这样 token/任务栈/绘制都由系统负责。
        // 双路径：托管开启 → 启动组件桩（由系统 Instrumentation.newActivity 换成 guest 类）；
        // 托管关闭 → 启动 Slot 页（容器内反射 attach，当前稳定路径）。
        val hosting = com.tony.opengbox.core.ContainerEngine.get(context).settings.activityThreadHosting
        val page = if (hosting) {
            val stubClass = StubRegistry.activityClass(index)
            android.content.ComponentName(context.packageName, stubClass)
        } else {
            SlotProcesses.componentForIndex(context.packageName, index)
        }
        val intent = Intent().apply {
            setComponent(page)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(ProxyActivity.EXTRA_PACKAGE, app.packageName)
            putExtra(ProxyActivity.EXTRA_COMPONENT, ComponentName.unflattenFromString(component)?.flattenToString() ?: component)
            putExtra(ProxyActivity.EXTRA_LABEL, app.label)
            putExtra(ProxyActivity.EXTRA_APK, app.apkPath)
            putExtra(ProxyActivity.EXTRA_SLOT, index)
            putExtra(ProxyActivity.EXTRA_INSTANCE, app.instanceId)
            putExtra(com.tony.opengbox.core.engine.systemservice.PendingIntentRoute.KEY_USER, app.userId)
            putExtra(com.tony.opengbox.core.engine.systemservice.PendingIntentRoute.KEY_INSTALLATION, app.installationId)
        }
        return runCatching {
            context.startActivity(intent)
            val processLabel = SlotProcesses.processName(index) ?: "main"
            LaunchResult.Proxied(
                buildString {
                    append(component)
                    append(" @ ")
                    append(processLabel)
                    if (app.instanceId > 1) append(" #").append(app.instanceId)
                },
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
