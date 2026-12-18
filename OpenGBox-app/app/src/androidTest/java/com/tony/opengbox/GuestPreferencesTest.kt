package com.tony.opengbox

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.engine.client.GuestStorage
import com.tony.opengbox.core.engine.context.GuestContext
import java.io.File
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

@Suppress("DEPRECATION")
class GuestPreferencesTest {
    private val host = InstrumentationRegistry.getInstrumentation().targetContext
    private val unique = "prefs-" + UUID.randomUUID()
    private val packageName = "fixture.preferences"
    private val root = File(host.cacheDir, unique)
    private fun guest(id: Int = 1, user: Int = 0, legacy: Boolean = false, pkg: String = packageName) =
        GuestContext(host, pkg, id, host.classLoader, host.resources,
            storage = GuestStorage(root, pkg, id, user, legacy))

    @After fun cleanup() { root.deleteRecursively() }

    @Test fun repeatedAccessReturnsOnlyTheActivePreferenceView() {
        val context = guest()
        val first = context.getSharedPreferences(unique, 0)
        val start = android.os.SystemClock.elapsedRealtimeNanos()
        repeat(2000) { assertSame(first, context.getSharedPreferences(unique, 0)) }
        val elapsed = android.os.SystemClock.elapsedRealtimeNanos() - start
        android.util.Log.i("GuestPrefBenchmark", "warm-opens=2000 elapsed-us=${elapsed / 1000}")
        assertTrue(guest().deleteSharedPreferences(unique))
        assertNotSame(first, context.getSharedPreferences(unique, 0))
    }

    @Test fun eachOwnerHasPrivateTypedFilesAndIndependentDelete() {
        val contexts = listOf(guest(), guest(2), guest(1, 8), guest(pkg = "fixture.other"))
        for ((i, context) in contexts.withIndex()) {
            val prefs = context.getSharedPreferences(unique, 0)
            assertTrue(prefs.all.isEmpty())
            val set = mutableSetOf("x<&", "中国", "")
            assertTrue(prefs.edit().putString("text", "☀$i<&>\n").putInt("i", i)
                .putBoolean("flag", true).putLong("max", Long.MAX_VALUE).putFloat("f", 3.75f)
                .putStringSet("set", set).commit())
            set.clear()
            val file = File(context.dataDir, "shared_prefs/$unique.xml")
            assertTrue(file.isFile)
            val loaded = context.getSharedPreferences(unique, Context.MODE_MULTI_PROCESS)
            assertSame(prefs, loaded)
            assertEquals("☀$i<&>\n", loaded.getString("text", null))
            assertEquals(i, loaded.getInt("i", -1))
            assertTrue(loaded.getBoolean("flag", false))
            assertEquals(Long.MAX_VALUE, loaded.getLong("max", 0))
            assertEquals(3.75f, loaded.getFloat("f", 0f), 0f)
            assertEquals(setOf("x<&", "中国", ""), loaded.getStringSet("set", null))
            loaded.getStringSet("set", null)!!.clear()
            assertEquals(3, loaded.getStringSet("set", null)!!.size)
            try { prefs.getString("i", null); fail("Type mismatch ignored") }
            catch (_: ClassCastException) {}
        }
        assertFalse(File(host.dataDir, "shared_prefs/$unique.xml").exists())
        val old = contexts[1].getSharedPreferences(unique, 0)
        assertTrue(contexts[1].deleteSharedPreferences(unique))
        assertFalse(old.edit().putInt("i", -2).commit())
        assertTrue(guest(2).getSharedPreferences(unique, 0).all.isEmpty())
        assertEquals(0, guest().getSharedPreferences(unique, 0).getInt("i", -1))
        assertEquals(2, guest(1, 8).getSharedPreferences(unique, 0).getInt("i", -1))
    }

    @Test fun applyListenersAndOrderedWrites() {
        val context = guest()
        val prefs = context.getSharedPreferences(unique, 0)
        val changes = LinkedBlockingQueue<Pair<String?, Boolean>>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            changes.offer(key to (Looper.myLooper() == Looper.getMainLooper()))
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            prefs.edit().putInt("number", 5).apply()
            assertEquals(5, prefs.getInt("number", 0))
            assertEquals("number" to true, changes.poll(5, TimeUnit.SECONDS))
            assertTrue(prefs.edit().putInt("number", 5).commit())
            prefs.edit().putString("a", "b").clear().apply()
            if (android.os.Build.VERSION.SDK_INT >= 30) assertEquals(null to true, changes.poll(5, TimeUnit.SECONDS))
            assertEquals("a" to true, changes.poll(5, TimeUnit.SECONDS))
            assertTrue(prefs.edit().putString("a", null).commit())
            assertEquals("a" to true, changes.poll(5, TimeUnit.SECONDS))
        } finally { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        repeat(12) { prefs.edit().putInt("number", it).apply() }
        assertTrue(prefs.edit().putBoolean("synced", true).commit())
        val refresh = context.getSharedPreferences(unique, Context.MODE_MULTI_PROCESS)
        assertEquals(11, refresh.getInt("number", -1))
        assertFalse(refresh.contains("a"))
        assertTrue(refresh.getBoolean("synced", false))
        assertTrue(changes.isEmpty())
    }

    @Test fun deviceProtectedMoveCannotReadHostOrAnotherInstance() {
        val owner = guest()
        val device = owner.createDeviceProtectedStorageContext()
        assertTrue(owner.getSharedPreferences(unique, 0).edit().putInt("sentinel", 42).commit())
        assertTrue(device.getSharedPreferences(unique, 0).all.isEmpty())
        assertFalse(device.moveSharedPreferencesFrom(host, unique))
        assertFalse(device.moveSharedPreferencesFrom(guest(2), unique))
        assertTrue(device.moveSharedPreferencesFrom(owner, unique))
        assertTrue(owner.getSharedPreferences(unique, 0).all.isEmpty())
        assertEquals(42, device.getSharedPreferences(unique, 0).getInt("sentinel", 0))
        assertTrue(owner.moveSharedPreferencesFrom(device, unique))
        assertEquals(42, owner.getSharedPreferences(unique, 0).getInt("sentinel", 0))
        assertTrue(device.getSharedPreferences(unique, 0).all.isEmpty())
    }

    @Test fun legacyQualifiedFileImportsOnceOnlyForOriginalApp() {
        val qualified = "$packageName.$unique"
        try {
            for (name in listOf(qualified, unique)) {
                assertTrue(host.getSharedPreferences(name, 0).edit().putString("old", "kept").commit())
            }
            for (c in listOf(guest(2, legacy = true), guest(1, 7, legacy = true),
                guest(legacy = true, pkg = "fixture.other"))) {
                assertTrue(c.getSharedPreferences(qualified, 0).all.isEmpty())
            }
            val original = guest(legacy = true)
            assertTrue(original.getSharedPreferences(unique, 0).all.isEmpty())
            val imported = original.getSharedPreferences(qualified, 0)
            assertEquals("kept", imported.getString("old", null))
            assertTrue(imported.edit().putString("old", "changed").commit())
            assertTrue(original.deleteSharedPreferences(qualified))
            assertTrue(original.getSharedPreferences(qualified, 0).all.isEmpty())
            assertEquals("kept", host.getSharedPreferences(qualified, 0).getString("old", null))
        } finally {
            host.deleteSharedPreferences(qualified)
            host.deleteSharedPreferences(unique)
        }
    }

    @Test fun pathsAndPublicModesAreRejected() {
        val owner = guest()
        for (name in listOf("../escape", "/tmp/escape", "x\\y", "x\u0000y")) {
            assertTrue(runCatching { owner.getSharedPreferences(name, 0) }.isFailure)
            assertTrue(runCatching { owner.deleteSharedPreferences(name) }.isFailure)
        }
        for (flag in listOf(Context.MODE_WORLD_READABLE, Context.MODE_WORLD_WRITEABLE)) {
            assertTrue(runCatching { owner.getSharedPreferences(unique, flag) }.exceptionOrNull() is SecurityException)
        }
    }
}
