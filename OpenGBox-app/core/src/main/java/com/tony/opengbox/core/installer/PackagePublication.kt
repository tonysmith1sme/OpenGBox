package com.tony.opengbox.core.installer

import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.storage.AppRegistry
import com.tony.opengbox.core.storage.ContainerPaths
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * The registry rename is the commit point. Stage everything on the destination
 * volume before changing any live file. A later process can undo an interrupted
 * publish by comparing the journal's generation with the registry. No recovery
 * path takes a directory name or absolute path from the journal.
 */
internal class PackagePublication(
    private val paths: ContainerPaths,
    private val registry: AppRegistry,
    val userId: Int,
    private val verify: (InstalledApp, InstalledApp?, List<File>) -> List<String> = ApkSetVerifier::verify,
) {
    private val user = paths.userDir(userId)
    private val work = File(user, ".package-update")
    private val journal = File(work, "journal.json")
    private val guard = locks.computeIfAbsent(user.canonicalPath) { Any() }

    init {
        require(userId >= 0)
        if (work.exists()) exclusive { /* finish recovery before using this registry */ }
    }

    /** Allocation, publication, cloning and removal use the same stable lock. */
    fun <T> exclusive(block: Scope.() -> T): T = synchronized(guard) {
        check(user.isDirectory || user.mkdirs())
        RandomAccessFile(File(user, ".package-update.lock"), "rw").use { lock ->
            lock.channel.lock().use {
                recover()
                try {
                    Scope().block()
                } finally {
                    recover()
                }
            }
        }
    }

    inner class Scope {
        fun publish(
            desired: InstalledApp,
            base: File,
            splits: List<File>,
            obb: List<File> = emptyList(),
            icon: ((File) -> Unit)? = null,
            register: (InstalledApp) -> Unit = registry::upsert,
        ): InstalledApp {
            require(desired.userId == userId && desired.instanceId in 1..AppRegistry.MAX_INSTANCES)
            val pkg = paths.sanitize(desired.packageName)
            val id = desired.instanceId
            val previous = registry.find(pkg, id)
            val stamp = maxOf(System.currentTimeMillis(), Math.addExact(previous?.installedAt ?: 0L, 1L))
            val appDir = paths.appDir(userId, pkg, id)
            val stage = File(work, "app")
            check(stage.mkdirs())
            copy(base, File(stage, "base.apk"))
            val splitPaths = splits.mapIndexed { i, file ->
                val name = "split-$i.apk"
                copy(file, File(stage, name))
                File(appDir, name).absolutePath
            }
            val staged = listOf(File(stage, "base.apk")) + splitPaths.map { File(stage, File(it).name) }
            val signers = verify(desired, previous, staged)
            val iconPath = icon?.let { write ->
                val file = File(stage, "icon.png")
                write(file)
                check(file.isFile && file.length() > 0)
                File(appDir, file.name).absolutePath
            }
            // Desired may be a copy of the source instance. Only an existing
            // destination registration can carry over its installation identity.
            val app = desired.copy(installedAt = stamp, firstInstalledAt = previous?.firstInstalledAt ?: stamp,
                installationId = previous?.installationId ?: java.util.UUID.randomUUID().toString(),
                apkPath = File(appDir, "base.apk").absolutePath,
                iconPath = iconPath, splits = splitPaths, signatures = signers)
            val changes = JSONArray()
            if (obb.isNotEmpty()) {
                val expansions = File(work, "obb")
                check(expansions.mkdir())
                for (file in obb) {
                    require(validName("obb", file.name))
                    copy(file, File(expansions, file.name))
                }
                plan(changes, pkg, id, "obb")
            }
            plan(changes, pkg, id, "app")
            val record = JSONObject().put("package", pkg).put("instance", id)
                .put("stamp", stamp).put("changes", changes)
            val temp = File(work, "journal.tmp")
            temp.outputStream().use { out ->
                out.write(record.toString().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            move(temp, journal)
            for (i in 0 until changes.length()) {
                val change = changes.getJSONObject(i)
                val current = destination(pkg, id, change)
                val staged = File(work, change.getString("group") + "/" + current.name)
                if (change.getBoolean("existed")) {
                    val backup = File(work, "backup-$i")
                    // Leave the old file available to readers until replacement.
                    if (staged.exists()) {
                        try {
                            Files.createLink(backup.toPath(), current.toPath())
                        } catch (_: java.io.IOException) {
                            move(current, backup)
                        } catch (_: UnsupportedOperationException) {
                            move(current, backup)
                        }
                    } else move(current, backup)
                }
                if (staged.exists()) move(staged, current)
            }
            register(app)
            return app
        }
    }

    private fun directory(pkg: String, id: Int, group: String): File {
        val dir = when (group) {
            "app" -> paths.appDir(userId, pkg, id)
            "obb" -> File(paths.dataDir(userId, pkg, id), "external/obb")
            else -> error("Unknown artifact group")
        }
        // Expansion directories are writable by the guest. Refuse symlink redirects.
        check(dir.canonicalFile == File(paths.root.canonicalFile, dir.relativeTo(paths.root).path))
        return dir
    }

    private fun validName(group: String, name: String) = when (group) {
        "app" -> name == "base.apk" || name == "icon.png" || split.matches(name)
        "obb" -> name.length in 5..255 && name.endsWith(".obb", ignoreCase = true) &&
            '/' !in name && '\\' !in name && '\u0000' !in name
        else -> false
    }

    private fun plan(changes: JSONArray, pkg: String, id: Int, group: String) {
        val live = directory(pkg, id, group)
        check(live.isDirectory || live.mkdirs())
        val old = requireNotNull(live.list()).filter { validName(group, it) }
        val incoming = requireNotNull(File(work, group).list()).toList()
        // Publish the base last. Ignore unrelated files in both app and OBB directories.
        for (name in (old + incoming).distinct().sortedBy { it == "base.apk" }) {
            val current = File(live, name)
            check(validName(group, name) && !Files.isSymbolicLink(current.toPath()))
            check(!current.exists() || current.isFile)
            changes.put(JSONObject().put("group", group).put("name", name).put("existed", current.isFile))
        }
    }

    private fun destination(pkg: String, id: Int, change: JSONObject): File {
        val group = change.getString("group")
        val name = change.getString("name")
        require(validName(group, name))
        return File(directory(pkg, id, group), name)
    }

    private fun recover() {
        if (!work.exists()) return
        check(work.isDirectory && !Files.isSymbolicLink(work.toPath()))
        if (journal.exists()) {
            val record = JSONObject(journal.readText())
            val pkg = paths.sanitize(record.getString("package"))
            val id = record.getInt("instance")
            require(id in 1..AppRegistry.MAX_INSTANCES)
            if (registry.find(pkg, id)?.installedAt != record.getLong("stamp")) {
                val changes = record.getJSONArray("changes")
                for (i in changes.length() - 1 downTo 0) {
                    val change = changes.getJSONObject(i)
                    val current = destination(pkg, id, change)
                    val backup = File(work, "backup-$i")
                    if (backup.isFile) {
                        move(backup, current)
                    } else if (!change.getBoolean("existed")) {
                        val staged = File(work, change.getString("group") + "/" + current.name)
                        if (!staged.exists() && current.exists()) move(current, staged)
                    }
                }
            }
            // Removing the journal first makes interrupted cleanup restartable.
            Files.delete(journal.toPath())
        }
        Files.walk(work.toPath()).use { files ->
            files.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        }
    }

    private fun copy(source: File, target: File) {
        check(source.isFile && target.createNewFile()) { "Missing or duplicate artifact: ${target.name}" }
        source.inputStream().use { input ->
            target.outputStream().use { output ->
                check(input.copyTo(output) == source.length())
                output.fd.sync()
            }
        }
    }

    private fun move(source: File, target: File) {
        Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    companion object {
        private val locks = ConcurrentHashMap<String, Any>()
        private val split = Regex("split-[0-9]+\\.apk")
    }
}
