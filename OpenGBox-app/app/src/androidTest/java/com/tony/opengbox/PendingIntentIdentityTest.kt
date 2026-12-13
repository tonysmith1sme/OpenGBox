package com.tony.opengbox

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import com.tony.opengbox.core.engine.systemservice.PendingIntentIdentity
import org.junit.Assert.*
import org.junit.Test

class PendingIntentIdentityTest {
    @Test fun filterIdentitySurvivesProxyReplacement() {
        val proxy = ComponentName("host.fixture", "host.fixture.Proxy")
        val base = Intent("guest.action").setComponent(ComponentName("guest.fixture", "guest.fixture.First"))
            .setDataAndType(Uri.parse("content://fixture/one"), "text/plain").addCategory("guest.category")
        fun wrapped(intent: Intent, instance: Int = 1) = PendingIntentIdentity.wrap(intent, proxy, "guest.fixture", instance)
        val first = wrapped(base)
        assertEquals(proxy, first.component)
        assertNull(first.`package`)
        assertEquals(base.action, first.action)
        assertEquals(base.data, first.data)
        assertEquals(base.type, first.type)
        assertTrue(first.categories!!.contains("guest.category"))
        assertTrue(first.filterEquals(wrapped(Intent(base).putExtra("payload", "changed"))))
        assertFalse(first.filterEquals(wrapped(Intent(base).setAction("other.action"))))
        assertFalse(first.filterEquals(wrapped(Intent(base).setDataAndType(Uri.parse("content://fixture/two"), "text/plain"))))
        assertFalse(first.filterEquals(wrapped(Intent(base).setType("image/png"))))
        assertFalse(first.filterEquals(wrapped(Intent(base).addCategory("other.category"))))
        assertFalse(first.filterEquals(wrapped(Intent(base).setComponent(ComponentName("guest.fixture", "guest.fixture.Second")))))
        assertFalse(first.filterEquals(wrapped(base, 2)))
        assertEquals("guest.fixture.First", base.component!!.className)
    }
}
