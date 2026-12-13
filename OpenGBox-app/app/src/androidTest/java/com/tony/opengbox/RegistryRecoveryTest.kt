package com.tony.opengbox

import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.storage.AppRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RegistryRecoveryTest {
    @Test fun atomicReplacementPreservesAllRecordsOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(context.filesDir, "container/users/0/apps.json")
        val scratch = File(context.cacheDir, "registry-write-check-${System.nanoTime()}").apply { mkdirs() }
        try {
            val copy = File(scratch, "apps.json")
            source.copyTo(copy)
            val registry = AppRegistry(copy)
            val before = registry.list()
            assertTrue(before.isNotEmpty())
            val selected = before.first().copy(label = "Atomic write fixture")
            registry.upsert(selected)
            val after = AppRegistry(copy).list()
            assertEquals(before.size, after.size)
            assertEquals(selected, after.single { it.instanceKey == selected.instanceKey })
            assertEquals(before.filter { it.instanceKey != selected.instanceKey },
                after.filter { it.instanceKey != selected.instanceKey })
            assertEquals(setOf("apps.json", "apps.json.lock"), scratch.list()!!.toSet())
        } finally { scratch.deleteRecursively() }
    }
    @Test fun validateQuarantinedRegistryWithoutChangingOriginal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File(context.filesDir, "container/users/0/apps.json.broken")
        assertTrue("Quarantined registry required", source.isFile)
        val scratch = File(context.cacheDir, "registry-recovery-check-${System.nanoTime()}")
        scratch.mkdirs()
        try {
            val copy = File(scratch, "apps.json")
            source.copyTo(copy)
            val apps = AppRegistry(copy).list()
            assertTrue("Production parser rejected quarantined registry", apps.isNotEmpty())
            apps.forEach { assertTrue("Missing APK for ${it.packageName}", File(it.apkPath).isFile) }
            assertEquals(apps.size, apps.map { it.instanceKey }.distinct().size)
        } finally { scratch.deleteRecursively() }
    }
}
