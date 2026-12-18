package com.tony.opengbox.core.engine.context

import android.content.Context
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import com.tony.opengbox.core.engine.client.GuestStorage
import java.io.File
import java.io.RandomAccessFile
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * One process-local view per guest XML file. apply() updates memory immediately.
 * All disk edits merge under a separate file lock so two guest processes writing
 * different keys do not replace one another's changes.
 */
internal class GuestPreferences private constructor(
    private val file: File, private val directoryKey: Any?,
    private var values: MutableMap<String?, Any>,
) : SharedPreferences {
    private val listeners = WeakHashMap<OnSharedPreferenceChangeListener, Boolean>()
    @Volatile private var retired = false
    private var revision = 0L

    @Synchronized override fun getAll(): MutableMap<String?, *> =
        values.mapValuesTo(linkedMapOf()) { (_, v) -> if (v is Set<*>) v.toMutableSet() else v }

    @Synchronized override fun contains(key: String?) = values.containsKey(key)
    @Synchronized override fun getString(key: String?, defValue: String?) = values[key] as String? ?: defValue
    @Synchronized override fun getBoolean(key: String?, defValue: Boolean) = values[key] as Boolean? ?: defValue
    @Synchronized override fun getInt(key: String?, defValue: Int) = values[key] as Int? ?: defValue
    @Synchronized override fun getLong(key: String?, defValue: Long) = values[key] as Long? ?: defValue
    @Synchronized override fun getFloat(key: String?, defValue: Float) = values[key] as Float? ?: defValue
    @Suppress("UNCHECKED_CAST")
    @Synchronized override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as Set<String>?)?.toMutableSet() ?: defValues

    @Synchronized override fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener?) {
        if (listener != null) listeners[listener] = true
    }

    @Synchronized override fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener?) {
        listeners.remove(listener)
    }

    override fun edit(): SharedPreferences.Editor = Editor()

    private data class Changes(val clear: Boolean, val updates: Map<String?, Any?>) {
        fun merge(target: MutableMap<String?, Any>) {
            if (clear) target.clear()
            for ((k, v) in updates) {
                if (v == null) target.remove(k) else target[k] = v
            }
        }
    }

    private inner class Editor : SharedPreferences.Editor {
        private val edits = linkedMapOf<String?, Any?>()
        private var clear = false
        @Synchronized private fun put(k: String?, v: Any?): SharedPreferences.Editor {
            edits[k] = v
            return this
        }

        override fun putBoolean(key: String?, value: Boolean) = put(key, value)
        override fun putFloat(key: String?, value: Float) = put(key, value)
        override fun putInt(key: String?, value: Int) = put(key, value)
        override fun putLong(key: String?, value: Long) = put(key, value)
        override fun putString(key: String?, value: String?) = put(key, value)
        override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values?.toSet())
        override fun remove(key: String?) = put(key, null)
        @Synchronized override fun clear(): SharedPreferences.Editor {
            clear = true
            return this
        }
        @Synchronized private fun consume(): Changes {
            val snapshot = Changes(clear, LinkedHashMap(edits))
            clear = false
            edits.clear()
            return snapshot
        }
        override fun apply() { update(consume(), false) }
        override fun commit() = update(consume(), true)
    }

    private fun update(edit: Changes, wait: Boolean): Boolean {
        val changed = mutableListOf<String?>()
        val observers: List<OnSharedPreferenceChangeListener>
        val result: Future<Boolean>
        synchronized(this) {
            if (retired) return false
            if (edit.clear && android.os.Build.VERSION.SDK_INT >= 30) changed.add(null)
            edit.updates.forEach { (key, next) ->
                if ((if (edit.clear) null else values[key]) != next) changed.add(key)
            }
            edit.merge(values)
            val stamp = ++revision
            observers = listeners.keys.toList()
            result = disk.submit<Boolean> {
                try {
                    val saved = withFile(file) {
                        check(parentKey(file) == directoryKey)
                        val latest = PreferenceXml.read(file)
                        edit.merge(latest)
                        PreferenceXml.write(file, latest)
                        latest
                    }
                    synchronized(this) { if (revision == stamp && !retired) values = saved }
                    true
                } catch (_: Exception) { false }
            }
        }
        val success = !wait || runCatching { result.get() }.getOrDefault(false)
        if (changed.isNotEmpty() && observers.isNotEmpty()) {
            val notify = Runnable { changed.forEach { key ->
                observers.forEach { it.onSharedPreferenceChanged(this, key) }
            } }
            if (Looper.myLooper() == Looper.getMainLooper()) notify.run() else main.post(notify)
        }
        return success
    }

    /** A hot lookup still checks the directory identity. An uninstall followed
     * by recreation of the same instance number must not reuse the old view. */
    class Access(private val host: Context, private val storage: GuestStorage) {
        private val recent = java.util.concurrent.ConcurrentHashMap<String, GuestPreferences>()

        fun get(name: String, mode: Int, device: Boolean): GuestPreferences {
            val key = if (device) "de:$name" else "ce:$name"
            if (mode == Context.MODE_PRIVATE) {
                recent[key]?.let { view ->
                    if (!view.retired && view.directoryKey != null &&
                        runCatching { parentKey(view.file) }.getOrNull() == view.directoryKey) return view
                }
            }
            return open(host, storage, name, mode, device).also { recent[key] = it }
        }
    }

    companion object {
        private val cache = mutableMapOf<File, WeakReference<GuestPreferences>>()
        private val main by lazy { Handler(Looper.getMainLooper()) }
        private val disk = Executors.newSingleThreadExecutor { Thread(it, "guest-preferences") }
        private val fileLocks = Array(32) { Any() }

        private fun parentKey(file: File) = Files.readAttributes(
            requireNotNull(file.parentFile).toPath(), BasicFileAttributes::class.java,
        ).fileKey()

        private fun <T> withFile(file: File, task: () -> T): T = synchronized(fileLocks[file.hashCode() and 31]) {
            val lock = File(file.path + ".lock")
            check(listOf(file, lock, File(file.path + ".bak"), File(file.path + ".new"),
                File(file.path + ".migrated")).none { Files.isSymbolicLink(it.toPath()) })
            RandomAccessFile(lock, "rw").use { handle ->
                handle.channel.lock().use { task() }
            }
        }

        private fun migrate(file: File, source: File?) {
            if (source == null) return
            val done = File(file.path + ".migrated")
            if (done.exists()) return
            if (!file.exists() && !File(file.path + ".bak").exists() && source.isFile) {
                check(!Files.isSymbolicLink(source.toPath()))
                val original = source.inputStream().use { PreferenceXml.read(it) }
                PreferenceXml.write(file, original)
            }
            check(done.createNewFile() || done.isFile)
        }

        @Suppress("DEPRECATION")
        fun open(
            host: Context, storage: GuestStorage, name: String, mode: Int, device: Boolean,
        ): GuestPreferences = synchronized(cache) {
            if (mode and (Context.MODE_WORLD_READABLE or Context.MODE_WORLD_WRITEABLE) != 0) {
                throw SecurityException("Guest preferences must be private")
            }
            val file = storage.preference(name, device)
            val key = parentKey(file)
            cache[file]?.get()?.takeIf { it.directoryKey == key }?.let { current ->
                if (mode and Context.MODE_MULTI_PROCESS != 0) {
                    val reload = synchronized(current) {
                        val stamp = current.revision
                        disk.submit {
                            val fresh = withFile(file) { PreferenceXml.read(file) }
                            synchronized(current) {
                                if (current.revision == stamp) current.values = fresh
                            }
                        }
                    }
                    reload.get()
                }
                return current
            }
            val source = if (!device && storage.acceptsLegacy(name)) File(host.dataDir, "shared_prefs/$name.xml")
                else null
            val data = withFile(file) {
                migrate(file, source)
                PreferenceXml.read(file)
            }
            if (cache.size >= 64) cache.entries.removeAll { it.value.get() == null }
            GuestPreferences(file, key, data).also { cache[file] = WeakReference(it) }
        }

        private fun retire(file: File) {
            cache.remove(file)?.get()?.let { previous ->
                synchronized(previous) { previous.retired = true }
            }
        }

        private fun remove(file: File): Boolean {
            val marker = File(file.path + ".migrated")
            check(marker.isFile || marker.createNewFile())
            AtomicFile(file).delete()
            return !file.exists() && !File(file.path + ".bak").exists()
        }

        fun delete(storage: GuestStorage, name: String, device: Boolean): Boolean = synchronized(cache) {
            val file = storage.preference(name, device)
            retire(file)
            disk.submit<Boolean> { withFile(file) { remove(file) } }.get()
        }

        fun move(host: Context, storage: GuestStorage, name: String, from: Boolean, to: Boolean): Boolean =
            synchronized(cache) {
                if (from == to) return true
                val source = storage.preference(name, from)
                val target = storage.preference(name, to)
                // Resolve any caller-qualified legacy file before moving it.
                open(host, storage, name, Context.MODE_PRIVATE, from)
                retire(source)
                retire(target)
                val pair = listOf(source, target).sortedBy { it.path }
                disk.submit<Boolean> {
                    withFile(pair.first()) {
                        withFile(pair.last()) {
                            if (source.isFile || File(source.path + ".bak").exists()) {
                                PreferenceXml.write(target, PreferenceXml.read(source))
                                remove(source)
                            } else true
                        }
                    }
                }.get()
            }
    }
}
