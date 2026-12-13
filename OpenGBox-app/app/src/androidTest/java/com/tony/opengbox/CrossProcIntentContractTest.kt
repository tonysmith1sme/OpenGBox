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
    @Test fun missingGuestServiceReportsNullBindingThroughBroker() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val logs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val client = com.tony.opengbox.core.engine.servicehook.CrossProcClient(context) { logs.add(it) }
        val events = java.util.concurrent.LinkedBlockingQueue<String>()
        val component = android.content.ComponentName("fixture.missing", "fixture.missing.Worker")
        val connection = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                events.add("connected")
            }
            override fun onServiceDisconnected(name: android.content.ComponentName?) { events.add("disconnected") }
            override fun onNullBinding(name: android.content.ComponentName?) {
                events.add(if (name == component) "null" else "wrong-component")
            }
        }
        try {
            assertTrue(client.bind(Intent().setComponent(component), connection, context.packageName, component.packageName))
            assertEquals("null", events.poll(20, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(logs.toString(), logs.any { it.contains("crossproc: bind fixture.missing/fixture.missing.Worker binder=false") })
        } finally { assertTrue(client.unbind(connection)) }
        assertNull(events.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS))
    }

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
