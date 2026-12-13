package com.tony.opengbox

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.engine.context.GuestReceivers
import org.junit.Assert.*
import org.junit.Test

class GuestReceiverContractTest {
    @Test fun defaultDeliveryUsesMainLooper() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registry = GuestReceivers()
        val received = java.util.concurrent.CountDownLatch(1)
        var looper: android.os.Looper? = null
        registry.register(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                looper = android.os.Looper.myLooper()
                received.countDown()
            }
        }, IntentFilter("fixture.MAIN"), context)
        assertTrue(registry.deliver(Intent("fixture.MAIN")))
        assertTrue(received.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertSame(android.os.Looper.getMainLooper(), looper)
    }
    @Test fun rejectsDeliveryToStoppedHandler() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registry = GuestReceivers()
        val thread = android.os.HandlerThread("stopped-receiver").apply { start() }
        val handler = android.os.Handler(thread.looper)
        thread.quitSafely()
        thread.join(3000)
        assertFalse(thread.isAlive)
        registry.register(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { fail("Stopped handler invoked callback") }
        }, IntentFilter("fixture.STOPPED"), context, handler)
        assertFalse(registry.deliver(Intent("fixture.STOPPED")))
    }
    @Test fun capturesIntentBeforeQueuedDelivery() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registry = GuestReceivers()
        val queued = ArrayList<Runnable>()
        var received: Intent? = null
        registry.register(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { received = intent }
        }, IntentFilter("fixture.SNAPSHOT"), context)
        val original = Intent("fixture.SNAPSHOT").putExtra("value", "before")
        assertTrue(registry.deliver(original) { queued += it })
        original.action = "fixture.CHANGED"
        original.putExtra("value", "after")
        queued.single().run()
        assertEquals("fixture.SNAPSHOT", received!!.action)
        assertEquals("before", received!!.getStringExtra("value"))
    }
    @Test fun dispatchesOnRegisteredHandlerAndDropsUnregisteredQueue() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registry = GuestReceivers()
        val thread = android.os.HandlerThread("receiver-contract").apply { start() }
        val handler = android.os.Handler(thread.looper)
        val received = java.util.concurrent.CountDownLatch(1)
        var callbackThread: Thread? = null
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                callbackThread = Thread.currentThread()
                received.countDown()
            }
        }
        try {
            registry.register(receiver, IntentFilter("fixture.THREAD"), context, handler)
            assertTrue(registry.deliver(Intent("fixture.THREAD")) { fail("Used fallback scheduler") })
            assertTrue(received.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertSame(thread, callbackThread)
            val queued = ArrayList<Runnable>()
            registry.unregister(receiver)
            registry.register(receiver, IntentFilter("fixture.QUEUED"), context)
            callbackThread = null
            assertTrue(registry.deliver(Intent("fixture.QUEUED")) { queued += it })
            registry.unregister(receiver)
            queued.single().run()
            assertNull(callbackThread)
        } finally {
            registry.unregister(receiver)
            thread.quitSafely()
            thread.join(3000)
        }
    }
    @Test fun retainsMultipleFiltersWithoutDuplicateDelivery() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registry = GuestReceivers()
        var calls = 0
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { calls++ }
        }
        registry.register(receiver, IntentFilter("fixture.FIRST"), context)
        registry.register(receiver, IntentFilter("fixture.SECOND"), context)
        registry.register(receiver, IntentFilter("fixture.FIRST"), context)
        assertTrue(registry.deliver(Intent("fixture.FIRST")) { it.run() })
        assertEquals(1, calls)
        assertTrue(registry.deliver(Intent("fixture.SECOND")) { it.run() })
        assertEquals(2, calls)
        assertTrue(registry.unregister(receiver))
        assertEquals(0, registry.count())
        assertFalse(registry.deliver(Intent("fixture.FIRST")))
    }
    @Test fun matchesFullFilterAndRejectsExplicitTargets() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registry = GuestReceivers()
        var calls = 0
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { calls++ }
        }
        val filter = IntentFilter("fixture.ACTION").apply {
            addDataType("text/plain")
            addDataScheme("content")
            addDataAuthority("fixture", null)
            addDataPath("/accepted", android.os.PatternMatcher.PATTERN_LITERAL)
            addCategory("fixture.CATEGORY")
        }
        registry.register(receiver, filter, context)
        val valid = Intent("fixture.ACTION").setDataAndType(Uri.parse("content://fixture/accepted"), "text/plain")
            .addCategory("fixture.CATEGORY").setPackage(context.packageName)
        assertTrue(registry.deliver(valid) { it.run() })
        assertEquals(1, calls)
        assertFalse(registry.deliver(Intent(valid).setType("image/png")))
        assertFalse(registry.deliver(Intent(valid).setDataAndType(Uri.parse("content://fixture/rejected"), "text/plain")))
        assertFalse(registry.deliver(Intent(valid).addCategory("fixture.OTHER")))
        assertFalse(registry.deliver(Intent(valid).setPackage("other.package")))
        assertFalse(registry.deliver(Intent(valid).setClassName(context.packageName, "fixture.ManifestReceiver")))
        assertEquals(1, calls)
        // Caller mutation after registration cannot widen the copied filter.
        filter.addCategory("fixture.OTHER")
        assertFalse(registry.deliver(Intent(valid).addCategory("fixture.OTHER")))
    }
}
