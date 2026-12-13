package com.tony.opengbox

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import com.tony.opengbox.core.engine.servicehook.CrossProcProtocol
import org.junit.Assert.*
import org.junit.Test

class CrossProcIntentContractTest {
    @Test fun unregisteringOneObserverPreservesOtherClient() {
        val registry = com.tony.opengbox.core.engine.servicehook.DeathWatchRegistry()
        val first = android.os.Binder()
        val second = android.os.Binder()
        val watch = com.tony.opengbox.core.engine.servicehook.DeathWatchRegistry.Watch(3, "fixture", "Service", first)
        registry.add(watch)
        registry.add(watch)
        registry.add(watch.copy(notifier = second))
        assertEquals(2, registry.size())
        assertFalse(registry.remove(3, "fixture", "Service", android.os.Binder()))
        assertTrue(registry.remove(3, "fixture", "Service", first))
        assertFalse(registry.remove(3, "fixture", "Service", first))
        val remaining = registry.takeDead(3)
        assertEquals(1, remaining.size)
        assertSame(second, remaining.single().notifier)
    }

    @Test fun uriTransportLosesPayloadThatTypedParcelPreserves() {
        val original = Intent("fixture.BIND").apply {
            putExtra("nested", Bundle().apply { putString("value", "preserved") })
            clipData = ClipData.newRawUri("fixture", Uri.parse("content://fixture/item"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val uriCopy = requireNotNull(CrossProcProtocol.decodeIntent(CrossProcProtocol.encodeIntent(original)))
        assertNull(uriCopy.getBundleExtra("nested"))
        assertNull(uriCopy.clipData)
        val parcel = Parcel.obtain()
        try {
            val notifier = android.os.Binder()
            CrossProcProtocol.writePayload(parcel, CrossProcProtocol.Request("caller", "target", "Worker", null, original, "fixture:worker"))
            parcel.writeStrongBinder(notifier)
            parcel.setDataPosition(0)
            val request = CrossProcProtocol.readRequest(parcel)
            assertEquals("caller", request.callerPackage)
            assertEquals("target", request.targetPackage)
            assertEquals("fixture:worker", request.processName)
            val copy = requireNotNull(request.intent)
            assertSame(notifier, parcel.readStrongBinder())
            assertEquals("preserved", copy.getBundleExtra("nested")!!.getString("value"))
            assertEquals(Uri.parse("content://fixture/item"), copy.clipData!!.getItemAt(0).uri)
            assertEquals(original.flags, copy.flags)
        } finally { parcel.recycle() }
    }
}
