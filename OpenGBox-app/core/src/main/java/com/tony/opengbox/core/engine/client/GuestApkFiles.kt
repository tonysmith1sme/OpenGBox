package com.tony.opengbox.core.engine.client

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit

internal object GuestApkFiles {
    data class Stamp(val path: String, val id: Any?, val size: Long, val modifiedNanos: Long)

    fun stamps(app: InstalledApp): List<Stamp>? = try {
        (listOf(app.apkPath) + app.splits).map { path ->
            val attrs = Files.readAttributes(File(path).toPath(), BasicFileAttributes::class.java,
                LinkOption.NOFOLLOW_LINKS)
            if (!attrs.isRegularFile) return null
            Stamp(path, attrs.fileKey(), attrs.size(), attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS))
        }
    } catch (_: java.io.IOException) { null }

    /** Android accepts a directory for a split package. Only use a private
     * installation directory containing precisely the registered APK set.
     * The framework checks their manifest identity and links feature metadata. */
    @Suppress("DEPRECATION")
    fun packageInfo(pm: PackageManager, app: InstalledApp, flags: Int): PackageInfo? {
        if (app.splits.isEmpty()) return pm.getPackageArchiveInfo(app.apkPath, flags)
            ?.takeIf { it.packageName == app.packageName }
        val files = (listOf(app.apkPath) + app.splits).map(::File)
        val dir = files.first().parentFile ?: return null
        if (files.any { it.parentFile != dir || !it.isFile || Files.isSymbolicLink(it.toPath()) }) return null
        val apks = dir.listFiles { _, name -> name.endsWith(".apk", ignoreCase = true) } ?: return null
        if (apks.size != files.size || apks.toSet() != files.toSet()) return null
        val info = pm.getPackageArchiveInfo(dir.absolutePath, flags) ?: return null
        val names = splitNames(app)
        val parsed = info.splitNames ?: return null
        if (info.packageName != app.packageName || parsed.size != names.size ||
            parsed.toSet() != names.toSet()) return null
        // Preserve the registered name/path pairing even if the parser sorts splits.
        info.splitRevisionCodes?.let { codes ->
            if (codes.size != parsed.size) return null
            val positions = parsed.withIndex().associate { it.value to it.index }
            info.splitRevisionCodes = IntArray(names.size) { codes[positions.getValue(names[it])] }
        }
        info.splitNames = names.toTypedArray()
        info.applicationInfo?.apply {
            sourceDir = app.apkPath
            publicSourceDir = sourceDir
            splitNames = names.toTypedArray()
            splitSourceDirs = app.splits.toTypedArray()
            splitPublicSourceDirs = splitSourceDirs
        }
        return info
    }

    fun splitNames(app: InstalledApp): List<String> {
        if (app.splitNames.size == app.splits.size && app.splitNames.all { it.isNotBlank() }
            && app.splitNames.distinct().size == app.splitNames.size) return app.splitNames
        return app.splits.map { path ->
            requireNotNull(com.tony.opengbox.core.installer.ManifestLauncher.resolve(File(path)).splitName) {
                "Missing split name: ${File(path).name}"
            }
        }
    }

    fun requireComplete(app: InstalledApp): List<File> =
        (listOf(app.apkPath) + app.splits).map { path ->
            File(path).also { require(it.isFile) { "Missing installed APK: ${it.name} (${app.packageName})" } }
        }
}
