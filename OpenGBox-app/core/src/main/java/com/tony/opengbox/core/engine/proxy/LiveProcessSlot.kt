package com.tony.opengbox.core.engine.proxy

import android.content.Context
import android.os.FileObserver
import android.os.Process
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock

/**
 * Deleting a mapping does not terminate the cached Android process. Keep a lock
 * until that process exits. Its Application, static fields and guest callbacks
 * still belong to the old instance, even if a reinstall reuses the same key.
 */
internal object LiveProcessSlot {
    private var held: FileLock? = null
    private var current = 0
    private var observer: FileObserver? = null

    @Synchronized fun isRunningSlot(): Boolean = current != 0

    /** An uninstalled guest must not recreate preferences, databases or profiles
     * from delayed work. A slot can only exit itself, never a caller-supplied PID. */
    @Suppress("DEPRECATION")
    @Synchronized fun observeUninstall(engine: ContainerEngine, owner: InstalledApp) {
        if (current == 0 || observer != null) return
        val registry = engine.paths.registryFile(owner.userId)
        val watcher = object : FileObserver(requireNotNull(registry.parent), FileObserver.MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path != registry.name || event and FileObserver.MOVED_TO == 0 || !registry.isFile) return
                val removed = runCatching {
                    engine.registry.find(owner.packageName, owner.instanceId) == null
                }.getOrDefault(false)
                if (removed) Process.killProcess(Process.myPid())
            }
        }
        watcher.startWatching()
        observer = watcher
        check(engine.registry.find(owner.packageName, owner.instanceId)?.userId == owner.userId) {
            "Guest was uninstalled during startup"
        }
    }

    @Synchronized fun start(root: File, index: Int) {
        require(index in 1..SlotProcesses.COUNT)
        if (held != null) {
            check(current == index)
            return
        }
        val handle = RandomAccessFile(marker(root, index), "rw")
        try {
            held = checkNotNull(handle.channel.tryLock()) { "Guest slot $index is already running" }
            current = index
        } catch (failure: Throwable) {
            handle.close()
            throw failure
        }
    }

    @Synchronized fun available(root: File, index: Int): Boolean {
        // Closing even a second descriptor for this file can release our own POSIX lock.
        if (index == current) return false
        val marker = marker(root, index)
        if (!marker.exists()) return true
        return RandomAccessFile(marker, "rw").use { handle ->
            val lock = handle.channel.tryLock() ?: return@use false
            lock.release()
            true
        }
    }

    private fun marker(root: File, index: Int) = File(root, "opengbox-live-slot-$index")
}

/** Called in the host Application before any guest code is loaded. */
fun reserveRunningSlot(context: Context) {
    val index = SlotProcesses.currentIndex(context.packageName)
    if (index in 1..SlotProcesses.COUNT) LiveProcessSlot.start(context.noBackupFilesDir, index)
}
