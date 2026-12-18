package com.tony.opengbox.core.engine.gms.compat

import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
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
        base.queryContentProviders(process, uid, flags).orEmpty().filterTo(result) { provider ->
            provider.packageName !in packages && !GoogleProviderScope.shadowsDevice(provider.authority, state)
        }
        return result.sortedByDescending { it.initOrder }
    }
}
