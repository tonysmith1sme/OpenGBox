package com.tony.opengbox

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import com.tony.opengbox.core.engine.systemservice.PendingIntentIdentity
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope
import org.junit.Assert.*
import org.junit.Test

class PendingIntentIdentityTest {
    @Test fun deliveredFillInPreservesCreatorExtrasAndHidesHostRouting() {
        val target = ComponentName("guest.fixture", "guest.fixture.Callback")
        val base = Intent().setComponent(target).putExtra("fixed", "creator")
            .putExtra("opengbox.extra.package", "guest payload")
        val proxy = ComponentName("host.fixture", "host.fixture.Proxy")
        val wrapper = PendingIntentIdentity.wrap(base, proxy, target.packageName, 1)
            .putExtra("opengbox.extra.package", "route")
        val fill = Intent("fixture.REPLY").apply {
            setDataAndType(Uri.parse("content://fixture/status"), "text/plain")
            sourceBounds = android.graphics.Rect(1, 2, 10, 12)
            clipData = android.content.ClipData.newPlainText("label", "reply")
            putExtra("fixed", "sender")
            putExtra("status", 23)
        }
        wrapper.fillIn(fill, 0)
        val restored = GuestIntentEnvelope.restore(wrapper, javaClass.classLoader!!)
        assertEquals(target, restored.component)
        assertEquals(fill.action, restored.action)
        assertEquals(fill.data, restored.data)
        assertEquals(fill.type, restored.type)
        assertEquals(fill.sourceBounds, restored.sourceBounds)
        assertEquals("reply", restored.clipData!!.getItemAt(0).text.toString())
        assertNull(restored.categories)
        assertEquals("creator", restored.getStringExtra("fixed"))
        assertEquals("guest payload", restored.getStringExtra("opengbox.extra.package"))
        assertEquals(23, restored.getIntExtra("status", -1))
        assertEquals(3, restored.extras!!.size())
        assertFalse(base.hasExtra("status"))
        assertEquals("route", wrapper.getStringExtra("opengbox.extra.package"))
    }

    @Test fun userCreatorAndFrameworkFillInAreIndependentOfMimeType() {
        val base = Intent("before").setDataAndType(Uri.parse("content://fixture/object"), "image/png")
            .addCategory("initial")
        val proxy = ComponentName("host.fixture", "host.fixture.Proxy")
        fun wrap(user: Int, caller: String) = PendingIntentIdentity.wrap(base, proxy, "guest.fixture", 2, user, caller)
        val first = wrap(1, "guest.creator")
        assertFalse(first.filterEquals(wrap(2, "guest.creator")))
        assertFalse(first.filterEquals(wrap(1, "other.creator")))
        assertEquals("image/png", first.type)
        first.fillIn(Intent("after").addCategory("replaced"), Intent.FILL_IN_ACTION or Intent.FILL_IN_CATEGORIES)
        val delivered = GuestIntentEnvelope.restore(first, javaClass.classLoader!!)
        assertEquals("after", delivered.action)
        assertEquals(setOf("replaced"), delivered.categories)
        assertEquals("image/png", delivered.type)
        assertEquals(base.data, delivered.data)
        assertEquals(setOf("initial"), base.categories)
    }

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
