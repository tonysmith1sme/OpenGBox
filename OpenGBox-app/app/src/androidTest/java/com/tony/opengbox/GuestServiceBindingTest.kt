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
        val connected = LinkedBlockingQueue<IBinder>()
        override fun onServiceConnected(name: ComponentName, service: IBinder) { connected.offer(service) }
        override fun onServiceDisconnected(name: ComponentName) = Unit
    }

    private fun bind(connection: Connection, action: String, instance: Int = 1): IBinder {
        val intent = Intent(action).setComponent(worker).putExtra("reply", callback)
            .putExtra("opengbox.guestProcess", "business.payload")
        assertTrue(client.bind(intent, connection, context.packageName, pkg, instance))
        return requireNotNull(connection.connected.poll(25, TimeUnit.SECONDS)) { "No binder for $action" }
    }

    private fun expect(event: String, action: String? = null): Bundle {
        val data = requireNotNull(events.poll(6, TimeUnit.SECONDS)) { "Missing $event for $action" }
        assertEquals(event, data.getString("event"))
        assertEquals(action, data.getString("action"))
        return data
    }

    @Test fun twoInstancesOwnDistinctBindersAndPrivateDirectories() {
        val engine = ContainerEngine.get(context)
        val original = requireNotNull(engine.registry.find(pkg, 1))
        val instance = engine.registry.allocateInstanceId(pkg)
        check(!engine.paths.appDir(original.userId, pkg, instance).exists())
        check(!engine.paths.dataDir(original.userId, pkg, instance).exists())
        val outcome = kotlinx.coroutines.runBlocking { engine.installer.createInstance(original, original.userId) }
        val copy = (outcome as com.tony.opengbox.core.installer.InstallOutcome.Success).app
        check(copy.instanceId == instance && instance != original.instanceId)
        val one = Connection()
        val two = Connection()
        try {
            val first = bind(one, "original")
            val firstDir = expect("bind", "original").getString("directory")
            val second = bind(two, "copy", instance)
            val copyDir = expect("bind", "copy").getString("directory")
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
            if (engine.registry.find(pkg, instance) == copy) {
                kotlinx.coroutines.runBlocking { engine.installer.uninstall(pkg, instance, copy.userId) }
                engine.processSlots.release(copy.processKey)
            }
        }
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
