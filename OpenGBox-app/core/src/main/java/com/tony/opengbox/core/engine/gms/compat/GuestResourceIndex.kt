package com.tony.opengbox.core.engine.gms.compat

import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import android.util.DisplayMetrics
import com.tony.opengbox.core.engine.client.GuestApkFiles
import com.tony.opengbox.core.engine.model.InstalledApp

/** PackageManager views have their own resource cache. Paths always come from
 * the current installation. A caller's mutable ApplicationInfo is not a path
 * source, and a language change never mutates another caller's resources. */
internal class GuestResourceIndex(private val state: GmsPackageState) {
    private data class Entry(
        val installation: String, val updated: Long, val files: List<GuestApkFiles.Stamp>,
        val config: Configuration, val metrics: DisplayMetrics, val resources: Resources,
    )
    private val recent = object : LinkedHashMap<String, Entry>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > 8
    }

    @Throws(PackageManager.NameNotFoundException::class)
    @Synchronized
    fun resources(app: InstalledApp): Resources {
        val files = GuestApkFiles.stamps(app) ?: throw PackageManager.NameNotFoundException(app.packageName)
        val base = state.displayResources ?: Resources.getSystem()
        val config = Configuration(base.configuration)
        val metrics = DisplayMetrics().also { it.setTo(base.displayMetrics) }
        val tags = state.guestLocales?.get(app).orEmpty().ifBlank { state.fallbackLanguage }
        if (tags.isNotBlank()) {
            val locales = LocaleList.forLanguageTags(tags)
            if (!locales.isEmpty) config.setLocales(locales)
        }
        recent[app.processKey]?.let { cached ->
            if (cached.installation == app.installationId && cached.updated == app.installedAt &&
                cached.files == files && cached.config == config && cached.metrics == metrics) {
                return cached.resources
            }
        }
        val loaded = try {
            val assets = AssetManager::class.java.getDeclaredConstructor().newInstance()
            try {
                val add = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
                for (file in files) check((add.invoke(assets, file.path) as Int) != 0)
                @Suppress("DEPRECATION")
                Resources(assets, metrics, config)
            } catch (e: Exception) {
                assets.close()
                throw e
            }
        } catch (e: Exception) {
            throw PackageManager.NameNotFoundException(app.packageName).apply { initCause(e) }
        }
        recent[app.processKey] = Entry(app.installationId, app.installedAt, files, config, metrics, loaded)
        return loaded
    }
}
