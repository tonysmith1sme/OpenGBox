package com.tony.opengbox.core.engine.gms.compat

import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.ResolveInfo
import com.tony.opengbox.core.engine.server.virtualservice.ContainerProviderIndex

/** Keep the device's visibility rules for system packages and prefer the registered
 * APK set for container packages, including after removing a feature split. */
internal object GuestProviderQuery {
    @JvmStatic
    fun byProcess(
        guest: PackageManager, base: PackageManager, state: GmsPackageState,
        process: String?, uid: Int, flags: Int,
    ): List<ProviderInfo> {
        val apps = state.visibleApps
        val packages = apps.mapTo(hashSetOf()) { it.packageName }
        val candidates = ContainerProviderIndex.candidates(base, apps, process)
        val result = candidates.mapNotNullTo(mutableListOf()) { name ->
            val info = try {
                guest.getProviderInfo(name, flags)
            } catch (_: PackageManager.NameNotFoundException) { return@mapNotNullTo null }
            if (!info.exported && info.packageName != state.callerPackage) return@mapNotNullTo null
            if (process != null && (info.applicationInfo.uid != uid || info.processName != process)) {
                return@mapNotNullTo null
            }
            info
        }
        base.queryContentProviders(process, uid, flags).orEmpty()
            .filterTo(result) { it.packageName !in packages }
        return result.sortedByDescending { it.initOrder }
    }

    @JvmStatic
    fun byIntent(
        guest: PackageManager, base: PackageManager, state: GmsPackageState,
        intent: Intent, flags: Int,
    ): List<ResolveInfo> {
        val selected = if (intent.component == null) intent.selector ?: intent else intent
        val kind = GuestManifestQuery.Kind.PROVIDER
        if (selected.component != null || selected.`package` != null) {
            return GuestManifestQuery.query(guest, base, state, intent, flags, kind)
                ?: base.queryIntentContentProviders(intent, flags)
        }
        val packages = state.visibleApps.mapTo(linkedSetOf()) { it.packageName }
        val result = mutableListOf<ResolveInfo>()
        for (pkg in packages) {
            val target = Intent(selected).setPackage(pkg)
            result += GuestManifestQuery.query(guest, base, state, target, flags, kind).orEmpty()
        }
        base.queryIntentContentProviders(intent, flags).orEmpty()
            .filterTo(result) { it.providerInfo?.packageName !in packages }
        return result.sortedWith(compareByDescending<ResolveInfo> { it.priority }
            .thenByDescending { it.preferredOrder }.thenByDescending { it.isDefault }
            .thenByDescending { it.match })
    }
}
