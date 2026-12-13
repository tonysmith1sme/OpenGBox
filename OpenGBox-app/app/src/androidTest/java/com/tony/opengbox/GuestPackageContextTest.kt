package com.tony.opengbox

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.engine.context.GuestContext
import org.junit.Assert.*
import org.junit.Test

class GuestPackageContextTest {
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
