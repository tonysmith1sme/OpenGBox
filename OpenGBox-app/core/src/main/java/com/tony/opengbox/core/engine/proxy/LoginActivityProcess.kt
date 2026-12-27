package com.tony.opengbox.core.engine.proxy

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.client.GuestApkFiles
import com.tony.opengbox.core.engine.client.GuestAppRuntime
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.systemservice.PendingIntentRoute

/** microG 华为版将登录 WebView 放在 :ui。进程由已安装的 APK 决定。 */
internal object LoginActivityProcess {
    fun matches(pkg: String, name: String?) =
        pkg == ContainerRuntime.MICROG_PACKAGE && name == ContainerRuntime.MICROG_LOGIN

    private fun normalize(declared: String?): String? {
        val pkg = ContainerRuntime.MICROG_PACKAGE
        if (declared.isNullOrBlank() || declared == pkg) return null
        val name = if (declared.startsWith(':')) pkg + declared else declared
        require(name.startsWith("$pkg:") && name.substringAfter(':').matches(Regex("[a-zA-Z0-9_.]+")))
        return name
    }

    fun fromArchive(archive: PackageInfo?): String? {
        val info = archive?.takeIf { it.packageName == ContainerRuntime.MICROG_PACKAGE }
            ?.activities?.singleOrNull {
                matches(it.packageName, it.name) && it.enabled && it.applicationInfo?.enabled == true &&
                    it.exported && it.permission.isNullOrEmpty()
            } ?: throw ActivityNotFoundException("No accessible microG login page")
        return normalize(info.processName)
    }

    private fun declared(context: Context, app: InstalledApp) = fromArchive(
        GuestApkFiles.packageInfo(context.packageManager, app, PackageManager.GET_ACTIVITIES),
    )

    /** 账号入口、应用内跳转和显式延迟请求必须使用同一个已登记的实例。 */
    fun destination(context: Context, app: InstalledApp): PendingIntentRoute.Target {
        val engine = ContainerEngine.get(context)
        require(app.packageName == ContainerRuntime.MICROG_PACKAGE && app.userId == engine.settings.currentUserId)
        val process = declared(context, app)
        val index = engine.processSlots.assignExclusive(
            app.processKeyFor(process), SlotProcesses.indexForInstance(app.instanceId),
        ) ?: throw ActivityNotFoundException("No free microG login slot")
        return PendingIntentRoute.Target(app.packageName, app.instanceId, app.userId, index,
            context.packageName, process, app.installationId)
    }

    fun route(context: Context, target: PendingIntentRoute.Target, name: String?): PendingIntentRoute.Target {
        if (!matches(target.packageName, name)) return target
        val app = ContainerEngine.get(context).registry.find(target.packageName, target.instance)
            ?.takeIf { it.userId == target.user && it.installationId == target.installation }
            ?: throw ActivityNotFoundException("Expired microG installation")
        val page = destination(context, app)
        return target.copy(index = page.index, process = page.process)
    }

    /** 槽位、用户、安装标识核对完成后再绑定，且必须早于 Application 和 WebView 初始化。 */
    fun bind(context: Context, app: InstalledApp, process: String?) {
        require(process == declared(context, app)) { "Login process changed" }
        synchronized(GuestAppRuntime) {
            require(canUse(app, process, GuestAppRuntime.processApp, GuestAppRuntime.requestedProcessName))
            GuestAppRuntime.requestedProcessName = process
        }
    }

    fun canUse(app: InstalledApp, process: String?, owner: InstalledApp?, runningProcess: String?) =
        owner == null || (owner.processKey == app.processKey &&
            owner.installationId == app.installationId && runningProcess == process)
}
