package com.tony.opengbox

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import com.tony.opengbox.core.engine.systemservice.PendingIntentIdentity
import org.junit.Assert.*
import org.junit.Test

class PendingIntentIdentityTest {
    @Test fun systemTokensRespectTargetIdentityAndCancellation() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val proxy = ComponentName(context.packageName, "com.tony.opengbox.ProbeActivity")
        val action = "fixture.pending.${java.util.UUID.randomUUID()}"
        val source = Intent(action).setComponent(ComponentName("guest.fixture", "guest.fixture.First"))
        fun wrap(intent: Intent) = PendingIntentIdentity.wrap(intent, proxy, "guest.fixture", 1)
        val flags = android.app.PendingIntent.FLAG_IMMUTABLE
        val first = android.app.PendingIntent.getActivity(context, 741, wrap(source), flags)
        val second = android.app.PendingIntent.getActivity(context, 741,
            wrap(Intent(source).setComponent(ComponentName("guest.fixture", "guest.fixture.Second"))), flags)
        try {
            assertNotEquals(first, second)
            val updated = android.app.PendingIntent.getActivity(context, 741,
                wrap(Intent(source).putExtra("payload", "updated")), flags or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            assertEquals(first, updated)
            assertEquals(first, android.app.PendingIntent.getActivity(context, 741, wrap(source),
                flags or android.app.PendingIntent.FLAG_NO_CREATE))
            first.cancel()
            assertNull(android.app.PendingIntent.getActivity(context, 741, wrap(source),
                flags or android.app.PendingIntent.FLAG_NO_CREATE))
            assertEquals(second, android.app.PendingIntent.getActivity(context, 741,
                wrap(Intent(source).setComponent(ComponentName("guest.fixture", "guest.fixture.Second"))),
                flags or android.app.PendingIntent.FLAG_NO_CREATE))
        } finally { first.cancel(); second.cancel() }
    }
    @Test fun filterIdentitySurvivesProxyReplacement() {
        val proxy = ComponentName("host.fixture", "host.fixture.Proxy")
        val base = Intent("guest.action").setComponent(ComponentName("guest.fixture", "guest.fixture.First"))
            .setDataAndType(Uri.parse("content://fixture/one"), "text/plain").addCategory("guest.category")
        fun wrapped(intent: Intent, instance: Int = 1) = PendingIntentIdentity.wrap(intent, proxy, "guest.fixture", instance)
        base.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        base.clipData = android.content.ClipData.newRawUri("fixture", Uri.parse("content://fixture/granted"))
        val first = wrapped(base)
        assertEquals(base.flags, first.flags)
        assertEquals(base.clipData!!.getItemAt(0).uri, first.clipData!!.getItemAt(0).uri)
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
        assertFalse(first.filterEquals(wrapped(Intent(base).setPackage("guest.fixture"))))
        assertEquals("guest.fixture.First", base.component!!.className)
    }
}
