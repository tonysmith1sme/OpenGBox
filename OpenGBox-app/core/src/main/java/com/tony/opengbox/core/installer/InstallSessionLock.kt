package com.tony.opengbox.core.installer

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException

/**
 * The session bridge and the commit worker run on different threads. Keep
 * exactly one fd per session in this process until the last lease closes.
 * Android releases the file lock automatically if the process is killed.
 */
internal object InstallSessionLock {
    private class Owner(val descriptor: RandomAccessFile, var refs: Int = 0)
    private val held = mutableMapOf<String, Owner>()

    fun take(folder: File) = checkNotNull(tryTake(folder)) { "Session busy in another process" }

    fun tryTake(folder: File): Closeable? = synchronized(held) {
        val key = folder.canonicalPath
        val owner = held[key] ?: run {
            val handle = RandomAccessFile(File(folder, "session.json.lock"), "rw")
            val acquired = try {
                handle.channel.tryLock() != null
            } catch (_: OverlappingFileLockException) {
                false
            } catch (t: Throwable) {
                handle.close()
                throw t
            }
            if (!acquired) {
                handle.close()
                return null
            }
            Owner(handle).also { held[key] = it }
        }
        owner.refs++
        var released = false
        Closeable {
            synchronized(held) {
                if (!released) {
                    released = true
                    if (--owner.refs == 0) {
                        held.remove(key)
                        owner.descriptor.close()
                    }
                }
            }
        }
    }
}
