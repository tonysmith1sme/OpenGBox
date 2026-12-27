package com.tony.opengbox

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import com.tony.opengbox.core.engine.client.GuestStorage
import java.io.File
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.engine.context.GuestContext
import org.junit.Assert.*
import org.junit.Test

class GuestPackageContextTest {
    @Test fun repeatedViewLookupsReadTheArchiveOncePerLoadedContext() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        var reads = 0
        val base = object : ContextWrapper(target) {
            override fun getPackageManager(): PackageManager {
                reads++
                return super.getPackageManager()
            }
        }
        val root = File(target.cacheDir, "context-test-" + java.util.UUID.randomUUID())
        fun guest(id: Int) = GuestContext(
            base, target.packageName, id, target.classLoader, target.resources,
            storage = GuestStorage(root, target.packageName, id),
        )
        try {
            val first = guest(1)
            val info = first.applicationInfo
            repeat(2000) {
                assertSame(info, first.applicationInfo)
                assertEquals(info.sourceDir, first.packageCodePath)
                assertEquals(info.publicSourceDir, first.packageResourcePath)
            }
            assertEquals(1, reads)
            val second = guest(2)
            assertNotSame(info, second.applicationInfo)
            assertEquals(2, reads)
            assertEquals(first.dataDir.absolutePath, info.dataDir)
            assertEquals(second.dataDir.absolutePath, second.applicationInfo.dataDir)
            assertNotEquals(first.dataDir, second.dataDir)
            assertNotEquals(target.dataDir, first.dataDir)
            assertEquals(target.dataDir.absolutePath, target.applicationInfo.dataDir)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun guestThemeUsesGuestResourcesAndLeavesHostThemeAlone() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val host = instrumentation.targetContext
        val other = instrumentation.context
        val guest = GuestContext(host, other.packageName, guestClassLoader = other.classLoader,
            guestResources = other.resources)
        val original = host.theme
        assertNotSame(original, guest.theme)
        assertSame(other.resources, guest.theme.resources)
        guest.setTheme(android.R.style.Theme_Material)
        assertSame(original, host.theme)
        assertSame(other.resources, guest.theme.resources)
    }

    @Test fun selfLookupKeepsGuestViewAndSystemLookupDelegates() {
        val host = InstrumentationRegistry.getInstrumentation().targetContext
        val guest = GuestContext(host, "example.virtual.app", guestClassLoader = host.classLoader,
            guestResources = host.resources)
        for (flags in intArrayOf(0, Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY)) {
            val derived = guest.createPackageContext("example.virtual.app", flags)
            assertEquals("example.virtual.app", derived.packageName)
            assertSame(guest.resources, derived.resources)
            assertSame(guest.classLoader, derived.classLoader)
        }
        assertEquals(host.createPackageContext("android", 0).packageName,
            guest.createPackageContext("android", 0).packageName)
        try {
            guest.createPackageContext("example.missing.package.for.test", 0)
            fail("Missing package must throw")
        } catch (expected: android.content.pm.PackageManager.NameNotFoundException) { }
    }
}
