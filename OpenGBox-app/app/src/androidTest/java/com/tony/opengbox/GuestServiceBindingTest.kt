package com.tony.opengbox

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.ResultReceiver
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.servicehook.CrossProcClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class GuestServiceBindingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val client = CrossProcClient.of(context)
    private val pkg = "com.tony.opengbox.probe"
    private val worker = ComponentName(pkg, "$pkg.BindingGuestService")
    private val events = LinkedBlockingQueue<Bundle>()
    private val callback = object : ResultReceiver(null) {
        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
            events.offer(requireNotNull(resultData))
        }
    }.asFrameworkReceiver()

    @Before fun checkGuest() {
        val app = ContainerEngine.get(context).registry.find(pkg)
        val available = app != null && context.packageManager.getPackageArchiveInfo(
            app.apkPath, android.content.pm.PackageManager.GET_SERVICES,
        )?.services?.any { it.name == worker.className } == true
        if (InstrumentationRegistry.getArguments().getString("requireGuest") == "true") {
            assertTrue("Import current :probe-guest", available)
        }
        assumeTrue(available)
    }

    private class Connection : ServiceConnection {
        val connected = LinkedBlockingQueue<Pair<ComponentName, IBinder?>>()
        override fun onServiceConnected(name: ComponentName, service: IBinder) { connected.offer(name to service) }
        override fun onNullBinding(name: ComponentName) { connected.offer(name to null) }
        override fun onServiceDisconnected(name: ComponentName) = Unit
    }

    private fun bind(connection: Connection, action: String, instance: Int = 1): IBinder {
        val intent = Intent(action).setComponent(worker).putExtra("reply", callback)
            .putExtra("opengbox.guestProcess", "business.payload")
        // The private service belongs to the guest. Exercise the broker as
        // the guest's own remote process, just as GuestContext.bindService does.
        assertTrue(client.bind(intent, connection, pkg, pkg, instance))
        val (name, binder) = requireNotNull(connection.connected.poll(25, TimeUnit.SECONDS)) { "No reply for $action" }
        assertEquals(worker, name)
        return requireNotNull(binder) { "Null binding for $action" }
    }

    @Test fun foreignCallerCannotBindThePrivateWorkerThroughTheBroker() {
        val engine = ContainerEngine.get(context)
        withProbeCopy(engine, requireNotNull(engine.registry.find(pkg))) { copy ->
            val before = engine.processSlots.indexOf(copy.processKey)
            expectDenied(copy.instanceId)
            assertEquals(before, engine.processSlots.indexOf(copy.processKey))
        }
    }

    private fun expectDenied(instance: Int) {
        val conn = Connection()
        val intent = Intent("fixture.DENIED").setComponent(worker).putExtra("reply", callback)
        try {
            assertTrue(client.bind(intent, conn, context.packageName, pkg, instance))
            val (name, binder) = requireNotNull(conn.connected.poll(25, TimeUnit.SECONDS))
            assertEquals(worker, name)
            assertNull(binder)
            assertTrue(events.isEmpty())
        } finally { assertTrue(client.unbind(conn)) }
    }

    @Test fun staleOrWrongProcessRequestsCannotReserveASlot() {
        val engine = ContainerEngine.get(context)
        withProbeCopy(engine, requireNotNull(engine.registry.find(pkg))) { copy ->
            val other = "$pkg:unrelated"
            val wrong = copy.processKeyFor(other)
            for (name in listOf(null, other)) {
                val conn = Connection()
                val stamp = if (name == null) copy.installationId + "-stale" else copy.installationId
                try {
                    val intent = Intent("fixture.DENIED").setComponent(worker).putExtra("reply", callback)
                    assertTrue(client.bind(intent, conn, pkg, pkg, copy.instanceId, copy.userId, name,
                        installationId = stamp))
                    val (component, binder) = requireNotNull(conn.connected.poll(12, TimeUnit.SECONDS))
                    assertEquals(worker, component)
                    assertNull(binder)
                } finally { assertTrue(client.unbind(conn)) }
            }
            assertNull(engine.processSlots.indexOf(wrong))
            assertNull(engine.processSlots.indexOf(copy.processKey))
            assertTrue(events.isEmpty())
        }
    }

    private fun expect(event: String, action: String? = null): Bundle {
        val data = requireNotNull(events.poll(6, TimeUnit.SECONDS)) { "Missing $event for $action" }
        assertEquals(event, data.getString("event"))
        assertEquals(action, data.getString("action"))
        return data
    }

    @Suppress("DEPRECATION")
    @Test fun preferencesMergeEditsFromAnotherProcess() {
        val engine = ContainerEngine.get(context)
        val original = requireNotNull(engine.registry.find(pkg))
        withProbeCopy(engine, original) { copy ->
            val name = "prefs-" + java.util.UUID.randomUUID()
            val owner = com.tony.opengbox.core.engine.context.GuestContext(
                context, pkg, copy.instanceId, context.classLoader, context.resources,
                storage = com.tony.opengbox.core.engine.client.GuestStorage(
                    engine.paths.root, pkg, copy.instanceId, copy.userId),
            )
            val prefs = owner.getSharedPreferences(name, 0)
            val connection = Connection()
            val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                val binder = bind(connection, name, copy.instanceId)
                expect("bind", name)
                val peer = pool.submit<Int> {
                    val data = android.os.Parcel.obtain()
                    val reply = android.os.Parcel.obtain()
                    try {
                        assertTrue(binder.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0))
                        reply.readException()
                        reply.readInt()
                    } finally {
                        reply.recycle()
                        data.recycle()
                    }
                }
                repeat(12) { assertTrue(prefs.edit().putInt("local.$it", it).commit()) }
                assertNotEquals(android.os.Process.myPid(), peer.get(15, TimeUnit.SECONDS))
                val refreshed = owner.getSharedPreferences(name, android.content.Context.MODE_MULTI_PROCESS)
                repeat(12) {
                    assertEquals(it, refreshed.getInt("local.$it", -1))
                    assertEquals(it, refreshed.getInt("remote.$it", -1))
                }
                assertTrue(client.unbind(connection))
                expect("unbind", name)
                expect("destroy")
            } finally {
                client.unbind(connection)
                pool.shutdownNow()
            }
        }
    }

    @Test fun registeredReceiversWithIdenticalFiltersStayInsideTheirInstance() {
        val engine = ContainerEngine.get(context)
        val original = requireNotNull(engine.registry.find(pkg))
        withProbeCopy(engine, original) { copy ->
            val key = "broadcast-" + java.util.UUID.randomUUID()
            val one = Connection()
            val two = Connection()
            try {
                val first = bind(one, key)
                val firstDir = expect("bind", key).getString("directory")
                val second = bind(two, key, copy.instanceId)
                val secondDir = expect("bind", key).getString("directory")
                assertNotEquals(firstDir, secondDir)
                fun send(peer: IBinder, directory: String?, value: Int) {
                    val data = android.os.Parcel.obtain()
                    val reply = android.os.Parcel.obtain()
                    val pid = try {
                        data.writeInt(value)
                        assertTrue(peer.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0))
                        reply.readException()
                        reply.readInt()
                    } finally {
                        reply.recycle()
                        data.recycle()
                    }
                    val event = expect("local", key)
                    assertEquals(directory, event.getString("directory"))
                    assertEquals(pkg, event.getString("target"))
                    assertEquals("text/plain", event.getString("type"))
                    assertEquals("fixture://dynamic/$value", event.getString("data"))
                    assertFalse(event.getBoolean("routing"))
                    assertEquals(pid, event.getInt("pid"))
                    assertEquals(value, event.getInt("sequence"))
                    assertNull("Another instance got the same broadcast", events.poll(350, TimeUnit.MILLISECONDS))
                }
                send(first, firstDir, 0)
                send(second, secondDir, 1)
                send(second, secondDir, 2)
                send(first, firstDir, 2)
                assertTrue(client.unbind(one))
                expect("unbind", key)
                expect("destroy")
                send(second, secondDir, 0)
                assertTrue(client.unbind(two))
                expect("unbind", key)
                expect("destroy")
            } finally {
                client.unbind(one)
                client.unbind(two)
            }
        }
    }

    @Test fun twoInstancesOwnDistinctBindersAndPrivateDirectories() {
        val engine = ContainerEngine.get(context)
        val original = requireNotNull(engine.registry.find(pkg, 1))
        withProbeCopy(engine, original) { copy ->
            val instance = copy.instanceId
            val before = engine.guestLocales.get(original)
            val hostLocales = context.resources.configuration.locales
            val tags = if (before.startsWith("zh-Hant-TW")) "fr-CA,en-US" else "zh-Hant-TW,en-US"
            engine.guestLocales.set(copy, tags)
            val one = Connection()
            val two = Connection()
            try {
                val first = bind(one, "original")
                val firstDir = expect("bind", "original").getString("directory")
                val second = bind(two, "copy", instance)
                val result = expect("bind", "copy")
                val copyDir = result.getString("directory")
                assertEquals(tags, result.getString("locales"))
                assertEquals(before, engine.guestLocales.get(original))
                assertEquals(hostLocales, context.resources.configuration.locales)
                assertNotEquals(first, second)
                assertNotEquals(firstDir, copyDir)
                assertEquals(java.io.File(engine.paths.dataDir(copy.userId, pkg, instance), "files").absolutePath, copyDir)
                assertNotEquals(engine.processSlots.indexOf(original.processKey), engine.processSlots.indexOf(copy.processKey))
                assertNull(engine.processSlots.indexOf("${copy.processKey}@process:business.payload"))
                assertTrue(client.unbind(two))
                expect("unbind", "copy")
                assertEquals(copyDir, expect("destroy").getString("directory"))
                assertTrue(first.pingBinder())
                assertTrue(client.unbind(one))
                expect("unbind", "original")
                assertEquals(firstDir, expect("destroy").getString("directory"))
            } finally {
                client.unbind(one)
                client.unbind(two)
            }
        }
    }

    @Test fun waitingOnOneGuestDoesNotBlockAnother() = withBlockedProbeBind(context) {
        val fast = Connection()
        val quick = Intent("fixture.independent").setComponent(worker).putExtra("reply", callback)
        try {
            assertTrue(client.bind(quick, fast, pkg, pkg, 1))
            val ready = requireNotNull(fast.connected.poll(6, TimeUnit.SECONDS)) {
                "Independent instance blocked behind delayed onBind"
            }
            assertNotNull(ready.second)
            expect("bind", "fixture.independent")
            assertTrue(client.unbind(fast))
            expect("unbind", "fixture.independent")
            expect("destroy")
        } finally { client.unbind(fast) }
    }

    @Test fun separateFiltersRebindWithoutRecreatingTheService() {
        val one = Connection()
        val two = Connection()
        val later = Connection()
        try {
            val first = bind(one, "a")
            expect("bind", "a")
            val other = bind(two, "b")
            expect("bind", "b")
            assertEquals("fixture.a", first.interfaceDescriptor)
            assertEquals("fixture.b", other.interfaceDescriptor)
            assertNotEquals(first, other)
            assertTrue(client.unbind(one))
            expect("unbind", "a")
            assertEquals(first, bind(later, "a"))
            expect("rebind", "a")
            assertTrue(client.unbind(two))
            expect("unbind", "b")
            assertTrue(client.unbind(later))
            expect("unbind", "a")
            expect("destroy")
        } finally {
            listOf(one, two, later).forEach { client.unbind(it) }
        }
    }

    @Test fun onlyFinalUnbindReleasesSharedService() {
        val one = Connection()
        val two = Connection()
        val three = Connection()
        try {
            val first = bind(one, "shared")
            expect("bind", "shared")
            assertEquals(first, bind(two, "shared"))
            assertTrue(client.unbind(one))
            assertFalse(client.unbind(one))
            // The single client queue processes the first unbind before this bind.
            assertEquals(first, bind(three, "shared"))
            assertTrue(client.unbind(two))
            assertTrue(client.unbind(three))
            expect("unbind", "shared")
            expect("destroy")
            assertTrue(events.isEmpty())
        } finally {
            listOf(one, two, three).forEach { client.unbind(it) }
        }
    }
}
