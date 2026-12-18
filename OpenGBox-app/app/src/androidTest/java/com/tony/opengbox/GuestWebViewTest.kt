package com.tony.opengbox

import android.content.*
import android.os.*
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.servicehook.CrossProcClient
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class GuestWebViewTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = ContainerEngine.get(context)
    private val pkg = "com.tony.opengbox.probe"
    private val client = CrossProcClient.of(context)
    private val bindings = mutableListOf<ServiceConnection>()

    private fun read(app: InstalledApp, process: String?, marker: String, expected: String, restart: Boolean = false): Int {
        val result = LinkedBlockingQueue<Bundle>()
        val reply = object : ResultReceiver(null) {
            override fun onReceiveResult(code: Int, data: Bundle) { result.offer(data) }
        }.asFrameworkReceiver()
        val name = if (process == null) "WebViewGuestService" else "RemoteWebViewGuestService"
        val intent = Intent("probe.$marker").setClassName(pkg, "$pkg.$name")
            .putExtra("marker", marker).putExtra("reply", reply)
        if (restart) {
            require(app.instanceId > 1 && process == "$pkg:webview")
            val dir = java.io.File(engine.paths.dataDir(app.userId, pkg, app.instanceId), "files")
            dir.mkdirs()
            check(java.io.File(dir, "restart-web-$marker").createNewFile())
            intent.putExtra("restart", true)
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) = Unit
            override fun onServiceDisconnected(name: ComponentName) {
                result.offer(Bundle().apply { putString("error", "disconnected") })
            }
            override fun onNullBinding(name: ComponentName) {
                result.offer(Bundle().apply { putString("error", "unavailable") })
            }
        }
        bindings += conn
        assertTrue(client.bind(intent, conn, pkg, pkg, app.instanceId, app.userId, process))
        val actual = requireNotNull(result.poll(20, TimeUnit.SECONDS)) { "No WebView reply in $name" }
        assertNull(actual.getString("error"))
        assertEquals(engine.paths.dataDir(app.userId, pkg, app.instanceId).absolutePath, actual.getString("directory"))
        if (Build.VERSION.SDK_INT >= 28) assertEquals(process ?: pkg, actual.getString("process"))
        assertEquals("\"$expected/$marker/ready\"", actual.getString("value"))
        if (restart) {
            val lifetime = requireNotNull(actual.getBinder("lifetime"))
            val dead = CountDownLatch(1)
            try {
                lifetime.linkToDeath({ dead.countDown() }, 0)
            } catch (_: DeadObjectException) { dead.countDown() }
            assertTrue("WebView process did not exit", dead.await(9, TimeUnit.SECONDS))
            assertFalse(lifetime.isBinderAlive)
            client.unbind(conn)
            bindings.remove(conn)
        }
        return actual.getInt("pid")
    }

    private fun marker() = UUID.randomUUID().toString().replace("-", "")

    private fun checkPair(first: InstalledApp, second: InstalledApp, remote: String?) {
        try {
            val a = marker()
            val b = marker()
            val firstPid = read(first, null, a, "empty")
            val secondPid = read(second, remote, b, "empty")
            assertNotEquals(firstPid, secondPid)
            assertEquals(firstPid, read(first, null, marker(), a))
            assertEquals(secondPid, read(second, remote, marker(), b))
        } finally {
            bindings.asReversed().forEach { client.unbind(it) }
        }
    }

    @Test fun offlinePagesInSeparateCopiesHaveIndependentLocalStorage() {
        val original = requireNotNull(engine.registry.find(pkg))
        withProbeCopy(engine, original) { one ->
            withProbeCopy(engine, original) { two -> checkPair(one, two, null) }
        }
    }

    @Test fun secondaryProcessMayOpenWebViewWhilePrimaryIsAlive() {
        withProbeCopy(engine, requireNotNull(engine.registry.find(pkg))) { one ->
            checkPair(one, one, "$pkg:webview")
        }
    }

    @Test fun singleViewDoesNotLoseItsRenderer() {
        withProbeCopy(engine, requireNotNull(engine.registry.find(pkg))) { one ->
            try {
                val a = marker()
                val pid = read(one, null, a, "empty")
                SystemClock.sleep(4000)
                assertEquals(pid, read(one, null, marker(), a))
            } finally { bindings.asReversed().forEach { client.unbind(it) } }
        }
    }

    @Test fun secondaryProfileSurvivesAColdProcessRestart() {
        withProbeCopy(engine, requireNotNull(engine.registry.find(pkg))) { one ->
            try {
                val a = marker()
                val b = marker()
                val remote = "$pkg:webview"
                val primary = read(one, null, a, "empty")
                val old = read(one, remote, b, "empty", restart = true)
                val fresh = read(one, remote, marker(), b)
                assertNotEquals(old, fresh)
                assertNotEquals(primary, fresh)
                assertEquals(primary, read(one, null, marker(), a))
            } finally { bindings.asReversed().forEach { client.unbind(it) } }
        }
    }
}
