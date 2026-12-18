package com.tony.opengbox.core.engine.gms.compat

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.tony.opengbox.core.engine.gms.compat.GuestManifestQuery.Kind

/** Merge the caller's installed view with the device's own visible packages.
 * A system copy of a registered package cannot supply stale components. */
internal object GuestIntentCandidates {
    private val rank = compareByDescending<ResolveInfo> { it.priority }
        .thenByDescending { it.preferredOrder }.thenByDescending { it.isDefault }
        .thenByDescending { it.match }

    private fun ResolveInfo.pkg() = (activityInfo ?: serviceInfo ?: providerInfo)?.packageName

    @JvmStatic
    fun query(
        guest: PackageManager, base: PackageManager, state: GmsPackageState,
        intent: Intent, flags: Int, kind: Kind, resolve: Boolean,
    ): List<ResolveInfo>? {
        val selected = if (intent.component == null) intent.selector ?: intent else intent
        if (selected.component != null || selected.`package` != null) {
            return GuestManifestQuery.query(guest, base, state, intent, flags, kind)
        }
        val packages = state.visibleApps.mapTo(linkedSetOf()) { it.packageName }
        if (resolve) {
            // Keep system defaults (including its chooser) when one exists.
            val preferred = when (kind) {
                Kind.ACTIVITY -> base.resolveActivity(intent, flags)
                Kind.SERVICE -> base.resolveService(intent, flags)
                else -> null
            }
            if (preferred != null && preferred.pkg() !in packages) return listOf(preferred)
        }
        val system = when (kind) {
            Kind.ACTIVITY -> base.queryIntentActivities(intent, flags)
            Kind.RECEIVER -> base.queryBroadcastReceivers(intent, flags)
            Kind.SERVICE -> base.queryIntentServices(intent, flags)
            Kind.PROVIDER -> base.queryIntentContentProviders(intent, flags)
        }
        val result = system.orEmpty().filterTo(mutableListOf()) { it.pkg() !in packages }
        if (flags and PackageManager.MATCH_SYSTEM_ONLY == 0) {
            for (pkg in packages) {
                val target = Intent(selected).setPackage(pkg)
                result += GuestManifestQuery.query(guest, base, state, target, flags, kind).orEmpty()
            }
            if (kind == Kind.SERVICE && result.none { it.pkg() == GmsPackageState.GMS_PACKAGE }) {
                result += GmsResolver.syntheticServices(state, selected)
            }
        }
        return result.sortedWith(rank)
    }

    /** An unqualified intent may return to its own guest if it is the only
     * handler. Never displace a system app or choose among competing apps. */
    fun uniqueLocalActivity(
        guest: PackageManager, base: PackageManager, state: GmsPackageState, intent: Intent,
    ): ComponentName? {
        val pkg = state.callerPackage ?: return null
        if (intent.component != null || intent.`package` != null || intent.selector != null ||
            intent.action.isNullOrBlank() || intent.action == Intent.ACTION_CHOOSER ||
            intent.action == Intent.ACTION_MAIN) return null
        val flags = PackageManager.MATCH_DEFAULT_ONLY
        val own = GuestManifestQuery.query(guest, base, state, Intent(intent).setPackage(pkg), flags, Kind.ACTIVITY)
            ?.singleOrNull()?.activityInfo ?: return null
        if (base.resolveActivity(intent, flags) != null) return null
        val matches = query(guest, base, state, intent, flags, Kind.ACTIVITY, false)
        if (matches?.singleOrNull()?.activityInfo?.packageName != pkg) return null
        return ComponentName(pkg, own.name)
    }
}
