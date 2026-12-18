package com.tony.opengbox.core.engine.server.virtualservice

import android.content.Context
import android.content.ComponentName
import android.content.pm.ProviderInfo
import android.content.pm.PackageManager
import android.os.Parcel
import com.tony.opengbox.core.engine.client.GuestApkFiles
import com.tony.opengbox.core.engine.gms.compat.GoogleProviderScope
import com.tony.opengbox.core.engine.model.InstalledApp

/** Lazily scan each visible installation at most once per registry snapshot.
 * A negative result only applies to that exact package set and caller view. */
object ContainerProviderIndex {
    private class Index(private val apps: List<InstalledApp>) {
        private val providers = LinkedHashMap<String, ProviderInfo>()
        private var next = 0

        private fun scan(pm: PackageManager, authority: String?) {
            while (next < apps.size && (authority == null || providers[authority] == null)) {
                val app = apps[next]
                val archive = try {
                    GuestApkFiles.packageInfo(pm, app, PackageManager.GET_PROVIDERS or
                        PackageManager.MATCH_DISABLED_COMPONENTS)
                } catch (_: Exception) { null }
                next++
                archive?.providers?.forEach { info ->
                    if (!GoogleProviderScope.mayDeclare(info.authority, app.packageName)) return@forEach
                    info.authority?.split(';')?.forEach { name ->
                        if (name.isNotBlank()) providers.putIfAbsent(name.trim(), info)
                    }
                }
            }
        }

        @Synchronized
        fun candidates(pm: PackageManager, process: String?): List<ComponentName> {
            scan(pm, null)
            return providers.values.asSequence().filter { process == null || it.processName == process }
                .map { ComponentName(it.packageName, it.name) }.distinct().toList()
        }

        @Synchronized
        fun find(pm: PackageManager, authority: String): ProviderInfo? {
            scan(pm, authority)
            val hit = providers[authority] ?: return null
            val parcel = Parcel.obtain()
            return try {
                hit.writeToParcel(parcel, 0)
                parcel.setDataPosition(0)
                ProviderInfo.CREATOR.createFromParcel(parcel)
            } finally { parcel.recycle() }
        }

        @Synchronized fun count() = providers.size
    }

    private val cache = object : LinkedHashMap<List<InstalledApp>, Index>(4, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<InstalledApp>, Index>?) = size > 4
    }

    @Volatile private var hostContext: Context? = null

    fun attach(context: Context) {
        hostContext = context
    }

    private fun index(apps: List<InstalledApp>) = synchronized(cache) { cache.getOrPut(apps) { Index(apps) } }

    fun candidates(pm: PackageManager, apps: List<InstalledApp>, process: String?) =
        index(apps).candidates(pm, process)

    fun declared(pm: PackageManager, apps: List<InstalledApp>, authority: String?): ProviderInfo? {
        if (authority.isNullOrEmpty()) return null
        return index(apps).find(pm, authority)
    }

    /** Existing runtime instances and host-owned providers can be registered dynamically. */
    fun resolve(authority: String?): ProviderInfo? {
        if (authority.isNullOrEmpty()) return null
        GuestProviderRegistry.infoOf(authority)?.let { return it }
        val ctx = hostContext ?: return null
        val engine = runCatching { com.tony.opengbox.core.ContainerEngine.get(ctx) }.getOrNull() ?: return null
        val apps = runCatching { engine.registry.list() }.getOrNull() ?: return null
        return declared(ctx.packageManager, apps, authority)?.takeIf { it.enabled }
    }

    fun cachedCount(): Int = synchronized(cache) { cache.values.toList() }.sumOf { it.count() }
}
