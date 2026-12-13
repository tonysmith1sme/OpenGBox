package com.tony.opengbox.core.engine.client

import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File

internal object GuestApkFiles {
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
