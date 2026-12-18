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
    @Test fun notifierRejectsRemoteExceptionReply() {
        val failing = object : android.os.Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                data.enforceInterface(CrossProcProtocol.NOTIFIER_DESCRIPTOR)
                reply!!.writeException(SecurityException("fixture rejection"))
                return true
            }
        }
        assertFalse(com.tony.opengbox.core.engine.servicehook.DeathNotifierCalls.notifyDied(failing, "fixture", null))
        var notified = false
        val success = com.tony.opengbox.core.engine.servicehook.DeathNotifierBinder { pkg, cls ->
            assertEquals("fixture", pkg)
            assertNull(cls)
            notified = true
        }
        assertTrue(com.tony.opengbox.core.engine.servicehook.DeathNotifierCalls.notifyDied(success, "fixture", null))
        assertTrue(notified)
        val failedCallback = com.tony.opengbox.core.engine.servicehook.DeathNotifierBinder { _, _ ->
            throw IllegalStateException("fixture callback failed")
        }
        assertFalse(com.tony.opengbox.core.engine.servicehook.DeathNotifierCalls.notifyDied(failedCallback, "fixture", null))
    }
    @Test fun closedBrokerRejectsTransactions() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val broker = com.tony.opengbox.core.engine.servicehook.CrossProcessBroker(context)
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            assertTrue(broker.transact(CrossProcProtocol.CODE_PING, data, reply, 0))
            reply.setDataPosition(0)
            reply.readException()
            assertEquals(1, reply.readInt())
            broker.close()
            broker.close()
            assertEquals(0, broker.watcherCount())
            try {
                broker.transact(CrossProcProtocol.CODE_PING, data, reply, 0)
                fail("Closed Broker accepted ping")
            } catch (expected: IllegalStateException) {
                assertEquals("Broker is closed", expected.message)
            }
        } finally {
            broker.close()
            data.recycle()
            reply.recycle()
        }
    }
    @Test fun successfulConnectorHandleClosesOnce() {
        val base = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val component = android.content.ComponentName("fixture", "fixture.Service")
        val unbound = java.util.concurrent.atomic.AtomicInteger()
        val binder = android.os.Binder()
        val context = object : android.content.ContextWrapper(base) {
            override fun bindService(intent: Intent, conn: android.content.ServiceConnection, flags: Int): Boolean {
                conn.onServiceConnected(component, binder)
                return true
            }
            override fun unbindService(conn: android.content.ServiceConnection) { unbound.incrementAndGet() }
        }
        val result = com.tony.opengbox.core.engine.servicehook.SelfServiceConnector(context).bindAndWait(component)
        assertSame(binder, result.binder)
        assertEquals(0, unbound.get())
        result.close()
        result.close()
        assertEquals(1, unbound.get())
    }
    @Test fun connectorCleansTerminalAndInterruptedWaits() {
        val base = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val component = android.content.ComponentName("fixture", "fixture.Service")
        for (event in listOf("null", "died", "disconnected", "interrupt")) {
            val unbound = java.util.concurrent.atomic.AtomicInteger()
            val bound = java.util.concurrent.CountDownLatch(1)
            val context = object : android.content.ContextWrapper(base) {
                override fun bindService(intent: Intent, conn: android.content.ServiceConnection, flags: Int): Boolean {
                    if (event == "null") conn.onNullBinding(component)
                    if (event == "died") conn.onBindingDied(component)
                    if (event == "disconnected") conn.onServiceDisconnected(component)
                    bound.countDown()
                    return true
                }
                override fun unbindService(conn: android.content.ServiceConnection) { unbound.incrementAndGet() }
            }
            val outcome = java.util.concurrent.atomic.AtomicReference<com.tony.opengbox.core.engine.servicehook.SelfServiceConnector.Result>()
            val interrupted = java.util.concurrent.atomic.AtomicBoolean()
            val worker = Thread {
                outcome.set(com.tony.opengbox.core.engine.servicehook.SelfServiceConnector(context).bindAndWait(component, 10000))
                interrupted.set(Thread.currentThread().isInterrupted)
            }
            worker.start()
            assertTrue(bound.await(3, java.util.concurrent.TimeUnit.SECONDS))
            if (event == "interrupt") worker.interrupt()
            worker.join(3000)
            assertFalse("Wait must finish: " + event, worker.isAlive)
            assertNotNull(outcome.get())
            assertNull(outcome.get().binder)
            assertEquals(1, unbound.get())
            assertEquals(event == "interrupt", interrupted.get())
        }
    }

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
            CrossProcProtocol.writePayload(parcel, CrossProcProtocol.Request(
                "caller", "target", "Worker", null, original, "fixture:worker", notifier,
                targetUserId = 7, targetInstanceId = 3, callerInstanceId = 2,
                foreground = true, installationId = "fixture-scope",
            ))
            parcel.writeStrongBinder(notifier)
            parcel.setDataPosition(0)
            val request = CrossProcProtocol.readRequest(parcel)
            assertEquals("caller", request.callerPackage)
            assertEquals("target", request.targetPackage)
            assertEquals("fixture:worker", request.processName)
            assertEquals(7, request.targetUserId)
            assertEquals(3, request.targetInstanceId)
            assertEquals(2, request.callerInstanceId)
            assertEquals("fixture-scope", request.installationId)
            assertTrue(request.foreground)
            assertSame(notifier, request.bindingToken)
            val copy = requireNotNull(request.intent)
            assertSame(notifier, parcel.readStrongBinder())
            assertEquals("preserved", copy.getBundleExtra("nested")!!.getString("value"))
            assertEquals(Uri.parse("content://fixture/item"), copy.clipData!!.getItemAt(0).uri)
            assertEquals(original.flags, copy.flags)
        } finally { parcel.recycle() }
    }
}
