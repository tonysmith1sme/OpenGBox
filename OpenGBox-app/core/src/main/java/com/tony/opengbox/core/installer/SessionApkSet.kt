package com.tony.opengbox.core.installer

import java.io.File

/** Assemble an update by manifest split name, never by staging filename.
 * Retained entries stay in their old order. Resolve the entire dependency
 * graph once the incoming replacements and removals have both been applied. */
internal object SessionApkSet {
    data class Item(val file: File, val manifest: ManifestLauncher.Result = ManifestLauncher.resolve(file))

    fun requireName(name: String) {
        require(name.length in 1..255 && name.matches(Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*")) &&
            !name.contains("..")) { "Invalid split name" }
    }

    fun plan(
        pkg: String,
        incoming: List<Item>,
        inherited: List<Item>?,
        removed: Set<String>,
    ): List<File> {
        require(pkg.isNotBlank())
        require(incoming.isNotEmpty() || removed.isNotEmpty()) { "No APK or split removal" }
        require(removed.isEmpty() || inherited != null) { "Removing splits requires an inherit session" }
        fun index(items: List<Item>): LinkedHashMap<String, Item> {
            val entries = linkedMapOf<String, Item>()
            for (item in items) {
                require(item.manifest.packageName == pkg) { "APK package does not match session" }
                val name = item.manifest.splitName.orEmpty()
                if (name.isNotEmpty()) requireName(name)
                require(entries.put(name, item) == null) { "Duplicate base or split" }
            }
            return entries
        }

        val selected = index(inherited.orEmpty())
        val changed = index(incoming)
        for (name in removed) {
            requireName(name)
            require(name !in changed && selected.remove(name) != null) { "Missing or conflicting split removal" }
        }
        selected.putAll(changed)
        val base = requireNotNull(selected.remove("")) { "Session has no base APK" }
        val version = requireNotNull(base.manifest.versionCode) { "Missing base version" }
        val problem = ApkSetIdentity.validate(pkg, version, selected.values.map { it.manifest })
        require(problem == null) { problem.orEmpty() }
        return listOf(base.file) + selected.values.map { it.file }
    }
}
