package com.tony.opengbox.core.engine.systemservice

import com.tony.opengbox.core.engine.client.GuestApkFiles
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ComponentInfo
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.client.GuestAppInstance
import com.tony.opengbox.core.engine.client.GuestAppRuntime
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope
import com.tony.opengbox.core.engine.proxy.LoginActivityProcess
import com.tony.opengbox.core.engine.proxy.SlotProcesses

/** Only the system-facing component changes. The guest receives its own intent. */
internal object PendingIntentProxy {
    fun supports(kind: Int) = when (kind) {
        PendingIntentRoute.BROADCAST, PendingIntentRoute.ACTIVITY,
        PendingIntentRoute.SERVICE, PendingIntentRoute.FOREGROUND_SERVICE -> true
        else -> false
    }

    private fun proxyClass(kind: Int, index: Int): String = when (kind) {
        PendingIntentRoute.BROADCAST -> SlotProcesses.receiverClassName(index)
        PendingIntentRoute.ACTIVITY -> SlotProcesses.activityClassName(index)
        PendingIntentRoute.SERVICE, PendingIntentRoute.FOREGROUND_SERVICE -> SlotProcesses.serviceClassName(index)
        else -> error("Unsupported sender kind $kind")
    }

    fun wrap(original: Intent, host: String, kind: Int, target: PendingIntentRoute.Target): Intent {
        val proxy = ComponentName(host, proxyClass(kind, target.index))
        return PendingIntentIdentity.wrap(
            original, proxy, target.packageName, target.instance, target.user, target.creator,
            target.installation, target.creatorInstallation,
        ).apply {
            // The system must reach our manifest proxy even when the original
            // request is restricted to dynamic receivers in the guest process.
            if (kind == PendingIntentRoute.BROADCAST) {
                flags = flags and Intent.FLAG_RECEIVER_REGISTERED_ONLY.inv()
            }
            putExtra(PendingIntentRoute.KEY_KIND, kind)
            putExtra(PendingIntentRoute.KEY_USER, target.user)
            putExtra(PendingIntentRoute.KEY_CREATOR, target.creator)
            putExtra(PendingIntentRoute.KEY_INSTALLATION, target.installation)
            putExtra(PendingIntentRoute.KEY_CREATOR_INSTALLATION, target.creatorInstallation)
            // Populate even for the default process. A mutable sender must
            // not add a new routing key through its fill-in extras.
            putExtra(PendingIntentRoute.KEY_PROCESS, target.process.orEmpty())
            putExtra(PendingIntentRoute.KEY_PACKAGE, target.packageName)
            putExtra(PendingIntentRoute.KEY_INSTANCE, target.instance)
            putExtra(PendingIntentRoute.KEY_SLOT, target.index)
            putExtra(PendingIntentRoute.KEY_COMPONENT, original.component?.className)
            putExtra(PendingIntentRoute.KEY_FROM_PENDING_INTENT, true)
        }
    }

    class Delivery(
        val engine: ContainerEngine, val instance: GuestAppInstance, val original: Intent,
        val kind: Int, val creator: String, val process: String?, val creatorInstallation: String?,
    ) {
        val sameOwner get() = creator == instance.app.instanceKey

        fun checkAccess(info: ComponentInfo) {
            require(info.packageName == instance.app.packageName && info.enabled && info.applicationInfo.enabled)
            if (!sameOwner) {
                require(info.exported)
                val permission = when (info) {
                    is android.content.pm.ServiceInfo -> info.permission
                    is android.content.pm.ActivityInfo -> info.permission
                    else -> error("Unexpected component")
                }
                require(permission.isNullOrEmpty()) { "Protected cross-app component" }
            }
        }
    }

    /** Only called by non-exported manifest proxies. Reject stale or mismatched destinations. */
    fun decode(context: Context, envelope: Intent, proxy: Class<*>): Delivery {
        val kind = envelope.getIntExtra(PendingIntentRoute.KEY_KIND, 0)
        val index = envelope.getIntExtra(PendingIntentRoute.KEY_SLOT, 0)
        require(index in 1..SlotProcesses.COUNT && proxy.name == proxyClass(kind, index))
        val pkg = requireNotNull(envelope.getStringExtra(PendingIntentRoute.KEY_PACKAGE))
        val creator = requireNotNull(envelope.getStringExtra(PendingIntentRoute.KEY_CREATOR))
        val id = envelope.getIntExtra(PendingIntentRoute.KEY_INSTANCE, 0)
        val user = envelope.getIntExtra(PendingIntentRoute.KEY_USER, -1)
        val engine = ContainerEngine.get(context)
        require(user == engine.settings.currentUserId)
        val app = requireNotNull(engine.registry.find(pkg, id))
        val process = envelope.getStringExtra(PendingIntentRoute.KEY_PROCESS)?.takeIf { it.isNotEmpty() }
        val login = kind == PendingIntentRoute.ACTIVITY &&
            LoginActivityProcess.matches(pkg, envelope.getStringExtra(PendingIntentRoute.KEY_COMPONENT))
        require(process == null || kind == PendingIntentRoute.BROADCAST || login)
        require(user == app.userId && engine.processSlots.indexOf(app.processKeyFor(process)) == index)
        require(envelope.getStringExtra(PendingIntentRoute.KEY_INSTALLATION).orEmpty() == app.installationId) {
            "Expired target installation"
        }
        val creatorInstallation = envelope.getStringExtra(PendingIntentRoute.KEY_CREATOR_INSTALLATION)
        if (creatorInstallation != null) {
            require(engine.registry.list().any {
                it.userId == user && it.instanceKey == creator && it.installationId == creatorInstallation
            }) { "Expired creator installation" }
        }
        require(envelope.hasExtra(GuestIntentEnvelope.ORIGINAL))
        if (login) {
            LoginActivityProcess.bind(context, app, process)
        } else if (process != null) {
            val component = requireNotNull(envelope.getStringExtra(PendingIntentRoute.KEY_COMPONENT))
            val archive = GuestApkFiles.packageInfo(context.packageManager, app,
                android.content.pm.PackageManager.GET_RECEIVERS)
            require(archive?.receivers?.any {
                it.name == component && it.packageName == pkg && it.processName == process
            } == true) { "Receiver process changed" }
            require(GuestAppRuntime.processApp == null || (
                GuestAppRuntime.processApp?.processKey == app.processKey &&
                    GuestAppRuntime.requestedProcessName == process))
            GuestAppRuntime.requestedProcessName = process
        }
        engine.installFrameworkHooks()
        val instance = GuestAppRuntime.get(app, context.applicationContext)
        val original = GuestIntentEnvelope.restore(envelope, instance.loader)
        if (login) require(LoginActivityProcess.matches(pkg, original.component?.className))
        require((original.component?.packageName ?: original.`package`) == pkg)
        require(original.`package` == null || original.`package` == pkg)
        return Delivery(engine, instance, original, kind, creator, process, creatorInstallation)
    }
}
