package com.tony.opengbox.core.engine.systemservice

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope
import com.tony.opengbox.core.engine.proxy.LoginActivityProcess
import com.tony.opengbox.core.engine.proxy.ProxyActivity
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import com.tony.opengbox.core.engine.proxy.StubRegistry

/** Shared by application/service contexts and Activity start calls.
 * Only a package-scoped MAIN request can fall back to a launcher. */
internal object GuestActivityLaunch {
    fun local(intent: Intent, pm: PackageManager): Intent {
        if (intent.component != null || intent.`package` != null) return intent
        val component = (pm as? com.tony.opengbox.core.engine.gms.compat.GuestPackageManager)
            ?.uniqueLocalActivity(intent) ?: return intent
        return Intent(intent).setComponent(component)
    }

    @Suppress("DEPRECATION")
    fun wrap(
        original: Intent, context: Context, target: PendingIntentRoute.Target,
        pm: PackageManager, hosting: Boolean,
    ): Intent {
        val pkg = target.packageName
        fun missing(): Nothing = throw ActivityNotFoundException("No matching activity in $pkg")
        if (original.`package` != null && original.`package` != pkg) missing()
        if (original.component != null && original.component?.packageName != pkg) missing()
        val info = try {
            val requested = original.component
            if (requested != null) {
                pm.getActivityInfo(requested, 0)
            } else {
                val main = original.action == Intent.ACTION_MAIN && original.data == null && original.type == null
                val flags = if (main) 0 else PackageManager.MATCH_DEFAULT_ONLY
                pm.resolveActivity(original, flags)?.activityInfo ?: if (main && original.categories.isNullOrEmpty()) {
                    val launcher = pm.getLaunchIntentForPackage(pkg)?.component ?: missing()
                    pm.getActivityInfo(launcher, 0)
                } else missing()
            }
        } catch (_: PackageManager.NameNotFoundException) { missing() }
        if (info.packageName != pkg || !info.enabled || !info.applicationInfo.enabled) missing()
        val instanceKey = if (target.instance == 1) pkg else "$pkg#${target.instance}"
        if (target.creator != instanceKey && (!info.exported || !info.permission.isNullOrBlank())) {
            throw SecurityException("Restricted activity in $pkg")
        }
        val resolved = Intent(original).setClassName(pkg, info.name)
        val route = LoginActivityProcess.route(context, target, info.name)
        val host = context.packageName
        val page = if (hosting && !LoginActivityProcess.matches(pkg, info.name)) {
            ComponentName(host, StubRegistry.activityClass(route.index))
        } else SlotProcesses.componentForIndex(host, route.index)
        return Intent().apply {
            component = page
            flags = original.flags and (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_NO_ANIMATION or
                Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            putExtra(GuestIntentEnvelope.ORIGINAL, resolved)
            putExtra(ProxyActivity.EXTRA_PACKAGE, pkg)
            putExtra(ProxyActivity.EXTRA_COMPONENT, info.name)
            putExtra(ProxyActivity.EXTRA_SLOT, route.index)
            route.process?.let { putExtra(PendingIntentRoute.KEY_PROCESS, it) }
            putExtra(ProxyActivity.EXTRA_INSTANCE, target.instance)
            putExtra(PendingIntentRoute.KEY_USER, target.user)
            putExtra(PendingIntentRoute.KEY_INSTALLATION, target.installation)
            putExtra(PendingIntentRoute.KEY_CREATOR, target.creator)
        }
    }
}
