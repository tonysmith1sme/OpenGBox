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
    const val WAKE_FOR_RETIREMENT = "com.tony.opengbox.internal.WAKE_FOR_RETIREMENT"
    private var held: FileLock? = null
    private var current = 0
    private lateinit var root: File
    private var observer: FileObserver? = null

    @Synchronized fun isRunningSlot(): Boolean = current != 0

    /** An uninstalled guest must not recreate preferences, databases or profiles
     * from delayed work. A slot can only exit itself, never a caller-supplied PID. */
    @Suppress("DEPRECATION")
    @Synchronized fun observeUninstall(engine: ContainerEngine, owner: InstalledApp) {
        if (current == 0 || observer != null) return
        val registry = engine.paths.registryFile(owner.userId)
        // Android may start this process solely to reject an expired sender.
        // Only an actual owner needs a process lifetime lock. Acquire it before
        // publishing any guest object and recheck the registration under the lock.
        val watcher = object : FileObserver(requireNotNull(registry.parent), FileObserver.MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path != registry.name || event and FileObserver.MOVED_TO == 0 || !registry.isFile) return
                val removed = runCatching {
                    engine.registry.find(owner.packageName, owner.instanceId)?.installationId != owner.installationId
                }.getOrDefault(false)
                if (removed) Process.killProcess(Process.myPid())
            }
        }
        val handle = RandomAccessFile(marker(root, current), "rw")
        try {
            val lock = checkNotNull(handle.channel.tryLock()) { "Guest slot $current is already running" }
            watcher.startWatching()
            val registered = engine.registry.find(owner.packageName, owner.instanceId)
            check(registered?.userId == owner.userId && registered.installationId == owner.installationId) {
                "Guest was uninstalled during startup"
            }
            held = lock
            observer = watcher
        } catch (failure: Throwable) {
            watcher.stopWatching()
            handle.close()
            throw failure
        }
    }

    @Synchronized fun start(root: File, index: Int) {
        require(index in 1..SlotProcesses.COUNT)
        check(current == 0 || current == index)
        this.root = root
        current = index
    }

    @Synchronized fun available(root: File, index: Int): Boolean {
        // Closing even a second descriptor for this file can release our own POSIX lock.
        if (index == current && held != null) return false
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
