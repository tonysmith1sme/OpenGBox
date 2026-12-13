package com.tony.opengbox.core.engine.client

import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File

internal object GuestApkFiles {
    fun requireComplete(app: InstalledApp): List<File> =
        (listOf(app.apkPath) + app.splits).map { path ->
            File(path).also { require(it.isFile) { "Missing installed APK: ${it.name} (${app.packageName})" } }
        }
}
