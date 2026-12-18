package com.tony.opengbox.core.engine.client

import java.io.File

/**
 * guest 的私有存储（M3 的 Java 层部分）。
 *
 * ```
 * files/container/users/<id>/data/<pkg>/
 * ├── files/      ← Context.getFilesDir()
 * ├── cache/      ← Context.getCacheDir()
 * ├── databases/  ← Context.getDatabasePath()
 * ├── app_<name>/ ← Context.getDir()
 * └── external/   ← Context.getExternalFilesDir()
 * ```
 *
 * 说明：这解决了"通过 Context API 访问私有目录"的隔离；
 * 应用如果**写死绝对路径**（`/data/data/<pkg>/…`），仍然需要 native IO 重定向（M3 的 native 部分，
 * 依赖 NDK + ByteHook，见 docs/09）。
 */
class GuestStorage(
    root: File, private val packageName: String, private val instanceId: Int = 1, val userId: Int = 0,
    private val legacyPreferences: Boolean = false,
) {

    /** 多开实例各自一份目录：`<pkg>` 或 `<pkg>#N`。 */
    private val dirName: String = if (instanceId <= 1) packageName else "$packageName#$instanceId"

    val base: File = com.tony.opengbox.core.storage.ContainerPaths.resolveDataDir(root, userId, dirName)
    val files: File = File(base, "files")
    val cache: File = File(base, "cache")
    val databases: File = File(base, "databases")
    val external: File = File(base, "external")
    val noBackup: File = File(base, "no_backup")
    val codeCache: File = File(base, "code_cache")
    val externalCache: File = File(external, "cache")
    val media: File = File(external, "media")
    val obb: File = File(external, "obb")

    init { require(instanceId > 0) { "Invalid instance" } }

    /** Android stream names are single path components. Never silently fold
     * invalid paths into another file, or follow links outside this instance. */
    private fun child(parent: File, name: String): File {
        require(name.isNotEmpty() && name != "." && name != ".." &&
            name.none { it == '/' || it == '\\' || it == '\u0000' }) { "Invalid private file name" }
        val child = File(parent, name)
        val path = child.toPath()
        val root = base.toPath()
        require(path.startsWith(root) && path == path.normalize()) { "Invalid private file path" }
        val expected = base.canonicalFile.toPath().resolve(root.relativize(path))
        require(!java.nio.file.Files.isSymbolicLink(path) && child.canonicalFile.toPath() == expected) {
            "Invalid private file path"
        }
        return child
    }

    fun stream(name: String): File = child(files, name).also { files.mkdirs() }

    internal fun preference(name: String, deviceProtected: Boolean): File {
        val dir = File(base, if (deviceProtected) "shared_prefs_de" else "shared_prefs")
        val file = child(dir, "$name.xml")
        listOf(".bak", ".new", ".lock", ".migrated").forEach { child(dir, file.name + it) }
        check(dir.isDirectory || dir.mkdirs()) { "Cannot create private preferences" }
        return file
    }

    internal fun acceptsLegacy(name: String): Boolean = legacyPreferences && userId == 0 && instanceId == 1 &&
        (name == packageName || name.startsWith("$packageName.") || name.startsWith("${packageName}_"))

    fun externalFiles(type: String?): File =
        (if (type.isNullOrEmpty()) external else child(external, type)).apply { mkdirs() }

    fun ensure(): GuestStorage {
        // obb / media 也要预建：外部存储重定向规则会把
        // Android/{data,obb,media}/<pkg> 映射到 external/{obb,media}，
        // 目标父目录不存在时 guest 自己的 mkdir 会失败。
        listOf(
            base, files, cache, databases, external, obb, media,
        ).forEach { it.mkdirs() }
        return this
    }

    fun dir(name: String): File {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return child(base, "app_$safe").apply { mkdirs() }
    }

    fun database(name: String): File {
        // Some SQLite helpers pass back the absolute result of getDatabasePath.
        val path = File(name)
        if (!path.isAbsolute) return child(databases, name).also { databases.mkdirs() }
        // WorkManager uses no_backup. Play also opens nested cache databases.
        // Use path components, so "pkg#2" is never accepted as part of "pkg".
        val directory = requireNotNull(path.parentFile)
        val relative = base.toPath().relativize(path.toPath())
        val top = relative.getName(0).toString()
        require(relative.nameCount >= 2 && (top == "databases" || top == "no_backup" ||
            top == "files" || top == "cache" || top.startsWith("app_"))) { "Database outside guest" }
        val target = child(directory, path.name)
        if (!target.exists() && File.separatorChar == '/') {
            // Older OpenGBox versions appended even absolute names under
            // databases/. Leave existing SQLite files and their sidecars together.
            val old = File(databases, name.removePrefix("/"))
            if (old.isFile) return child(requireNotNull(old.parentFile), old.name)
        }
        directory.mkdirs()
        return target
    }
}
