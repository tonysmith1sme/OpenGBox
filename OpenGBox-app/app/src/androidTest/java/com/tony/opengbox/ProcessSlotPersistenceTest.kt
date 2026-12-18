package com.tony.opengbox

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.engine.proxy.ProcessSlotStore
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ProcessSlotPersistenceTest {
    @Test fun twoWritersKeepLegacySlotsAndObserveEachOthersUpdates() {
        val host = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-slots-" + java.util.UUID.randomUUID()
        val dir = File(host.cacheDir, name).apply { check(mkdirs()) }
        val context = object : ContextWrapper(host) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = dir
            override fun getSharedPreferences(ignored: String, mode: Int) = host.getSharedPreferences(name, mode)
        }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val prefs = context.getSharedPreferences(name, 0)
            assertTrue(prefs.edit().putString("entries", "fixture=4\nfixture@process:fixture:remote=8").commit())
            val stores = listOf(ProcessSlotStore(context), ProcessSlotStore(context))
            assertEquals(4, stores.first().indexOf("fixture"))
            // A stale legacy writer cannot replace migrated mappings.
            assertTrue(prefs.edit().putString("entries", "stale=4").commit())
            val jobs = (1..20).map { i ->
                pool.submit<Int> { stores[i % 2].assign("guest.$i", 4).index }
            }
            val indices = jobs.map { it.get(10, TimeUnit.SECONDS) }.toSet()
            assertEquals(20, indices.size)
            assertFalse(4 in indices || 8 in indices)
            assertEquals(22, stores.first().snapshot().size)
            assertEquals(stores.first().snapshot(), stores.last().snapshot())
            assertEquals(8, stores.last().indexOf("fixture@process:fixture:remote"))
            stores.last().release("guest.1")
            assertNull(stores.first().indexOf("guest.1"))
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(5, TimeUnit.SECONDS)
            host.deleteSharedPreferences(name)
            dir.deleteRecursively()
        }
    }
}
