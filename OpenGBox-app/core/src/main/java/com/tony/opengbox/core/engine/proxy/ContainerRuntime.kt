package com.tony.opengbox.core.engine.proxy

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.systemservice.PendingIntentRoute

/** 启动结果：把"怎么启动的"如实告诉 UI，便于诊断。 */
sealed interface LaunchResult {
    /** 该应用同时装在宿主系统上，直接用宿主入口启动。 */
    data class Host(val component: String) : LaunchResult

    /** 请求已交给容器代理。实际页面创建结果由代理页记录。 */
    data class Proxied(val component: String) : LaunchResult

    data class Failed(val reason: String) : LaunchResult
}

/** 首页和账号设置共用进程槽位与安装实例校验。 */
class ContainerRuntime(private val context: Context) {

    /** 在 microG 声明的进程中启动登录页。 */
    internal fun microGLoginIntent(): Intent? {
        val engine = ContainerEngine.get(context)
        val app = engine.registry.find(MICROG_PACKAGE, 1) ?: return null
        if (app.userId != engine.settings.currentUserId) return null
        val page = LoginActivityProcess.destination(context, app)
        val target = ComponentName(app.packageName, MICROG_LOGIN)
        // 登录是显式页面请求，不带桌面启动的 action 或 category。
        return pageIntent(app, page.index, Intent().setComponent(target), hosting = false).apply {
            putExtra(PendingIntentRoute.KEY_PROCESS, page.process.orEmpty())
        }
    }

    private fun pageIntent(app: InstalledApp, index: Int, original: Intent, hosting: Boolean): Intent {
        val target = requireNotNull(original.component)
        require(target.packageName == app.packageName)
        val page = if (hosting) ComponentName(context.packageName, StubRegistry.activityClass(index))
            else SlotProcesses.componentForIndex(context.packageName, index)
        return Intent().apply {
            component = page
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(GuestIntentEnvelope.ORIGINAL, original)
            putExtra(ProxyActivity.EXTRA_PACKAGE, app.packageName)
            putExtra(ProxyActivity.EXTRA_COMPONENT, target.flattenToString())
            putExtra(ProxyActivity.EXTRA_LABEL, app.label)
            putExtra(ProxyActivity.EXTRA_APK, app.apkPath)
            putExtra(ProxyActivity.EXTRA_SLOT, index)
            putExtra(ProxyActivity.EXTRA_INSTANCE, app.instanceId)
            putExtra(PendingIntentRoute.KEY_USER, app.userId)
            putExtra(PendingIntentRoute.KEY_INSTALLATION, app.installationId)
        }
    }

    internal companion object {
        const val MICROG_PACKAGE = "com.google.android.gms"
        const val MICROG_LOGIN = "org.microg.gms.auth.login.LoginActivity"
    }

    fun launch(app: InstalledApp): LaunchResult {
        val pm = context.packageManager

        // 容器内应用优先，避免系统里同包名的版本接到启动请求。
        val registeredInContainer = runCatching {
            ContainerEngine.get(context).registry.find(app.packageName) != null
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
        val engine = ContainerEngine.get(context)
        val index = engine.processSlots.assignExclusive(
            app.processKey,
            SlotProcesses.indexForInstance(app.instanceId),
        ) ?: return LaunchResult.Failed("没有空闲的独立进程槽位")
        return runCatching {
            val target = ComponentName.unflattenFromString(component)
                ?: ComponentName.createRelative(app.packageName, component)
            val original = Intent.makeMainActivity(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val intent = pageIntent(app, index, original, engine.settings.activityThreadHosting)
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
