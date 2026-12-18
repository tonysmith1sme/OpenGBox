package com.tony.opengbox.core.engine.gms.compat

import android.content.pm.*
import android.os.Parcel
import android.os.Parcelable
import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * Per PackageManager, keep immutable snapshots of the base archive. Parsing an
 * entire APK for each ActivityInfo request turns a component scan quadratic.
 * Only the requested component crosses the cache boundary, as a parcel copy.
 * Enabled overrides and caller identity are applied to the copy by the caller.
 */
internal class GuestArchiveIndex {
    private data class Key(
        val owner: String, val installedAt: Long, val path: String, val id: Any?,
        val size: Long, val modified: Long, val flags: Int,
    )
    private class Entries(info: PackageInfo) {
        val activities = info.activities.orEmpty().associateBy { it.name }
        val receivers = info.receivers.orEmpty().associateBy { it.name }
        val services = info.services.orEmpty().associateBy { it.name }
        val providers = info.providers.orEmpty().associateBy { it.name }
    }
    private class Recent<T> : LinkedHashMap<Key, T>(8, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, T>?) = size > 8
    }
    private val archives = Recent<Entries>()
    private val applications = Recent<ApplicationInfo>()

    private fun key(app: InstalledApp, flags: Int): Key? = try {
        val file = File(app.apkPath)
        val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        Key(app.processKey, app.installedAt, app.apkPath, attrs.fileKey(),
            attrs.size(), attrs.lastModifiedTime().toMillis(), flags)
    } catch (_: java.io.IOException) { null }

    private fun <T : Parcelable> copy(value: T, creator: Parcelable.Creator<T>): T {
        val parcel = Parcel.obtain()
        return try {
            value.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            creator.createFromParcel(parcel)
        } finally { parcel.recycle() }
    }

    fun application(base: PackageManager, state: GmsPackageState, app: InstalledApp, flags: Int): ApplicationInfo {
        val key = key(app, flags)
            ?: return GmsResolver.getApplicationInfo(base, state, app.packageName, flags)
        val snapshot = synchronized(applications) { applications[key] }
            ?: GmsResolver.getApplicationInfo(base, state, app.packageName, flags).also {
                synchronized(applications) { applications[key] = it }
            }
        return copy(snapshot, ApplicationInfo.CREATOR)
    }

    @Throws(PackageManager.NameNotFoundException::class)
    fun component(
        base: PackageManager, app: InstalledApp, name: String, flags: Int, kind: Int,
    ): ComponentInfo {
        val options = flags or kind or PackageManager.MATCH_DISABLED_COMPONENTS
        val key = key(app, options)
        val index = key?.let { synchronized(archives) { archives[it] } }
            ?: base.getPackageArchiveInfo(app.apkPath, options)?.let { info ->
                Entries(info).also { if (key != null) synchronized(archives) { archives[key] = it } }
            }
        return when (kind) {
            PackageManager.GET_ACTIVITIES -> index?.activities?.get(name)?.let { copy(it, ActivityInfo.CREATOR) }
            PackageManager.GET_RECEIVERS -> index?.receivers?.get(name)?.let { copy(it, ActivityInfo.CREATOR) }
            PackageManager.GET_SERVICES -> index?.services?.get(name)?.let { copy(it, ServiceInfo.CREATOR) }
            PackageManager.GET_PROVIDERS -> index?.providers?.get(name)?.let { copy(it, ProviderInfo.CREATOR) }
            else -> null
        } ?: throw PackageManager.NameNotFoundException("${app.packageName}/$name")
    }
}
