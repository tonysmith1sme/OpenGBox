package com.tony.opengbox.core.storage

import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/** Stored by the host, read by guest processes at launch. Blank follows the
 * container profile. One file per owner avoids overwriting another slot's change. */
class GuestLocaleStore(private val root: File) {
    companion object {
        fun normalize(value: String): String {
            if (value.isBlank()) return ""
            require(value.length <= 512)
            val tags = value.split(',').map { tag ->
                val locale = try {
                    Locale.Builder().setLanguageTag(tag.trim().replace('_', '-')).build()
                } catch (error: java.util.IllformedLocaleException) {
                    throw IllegalArgumentException("Invalid language tag", error)
                }
                require(locale.language.isNotBlank() && locale.language != "und")
                locale.toLanguageTag()
            }
            return tags.distinct().joinToString(",")
        }
    }

    private fun file(app: InstalledApp): File {
        require(app.userId >= 0 && app.instanceId > 0)
        require(app.packageName.matches(Regex("[A-Za-z0-9_][A-Za-z0-9._]*")))
        return File(root, "users/${app.userId}/locales/${app.instanceKey}.txt")
    }

    fun get(app: InstalledApp): String {
        val file = file(app)
        return runCatching {
            if (file.isFile && file.length() <= 512) normalize(file.readText()) else ""
        }.getOrDefault("")
    }

    fun set(app: InstalledApp, value: String) {
        val tags = normalize(value)
        val dest = file(app)
        if (tags.isEmpty()) {
            Files.deleteIfExists(dest.toPath())
            return
        }
        val dir = requireNotNull(dest.parentFile)
        dir.mkdirs()
        val temp = File.createTempFile("language-", ".tmp", dir)
        try {
            temp.writeText(tags)
            Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }
}
