package com.tony.opengbox

import android.content.Intent
import android.os.Bundle
import android.os.Message
import android.os.Messenger
import android.os.ResultReceiver
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.proxy.ProxyActivity
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import com.tony.opengbox.core.engine.systemservice.PendingIntentRoute
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class GuestContentObserverTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = ContainerEngine.get(context)
    private val token = java.util.UUID.randomUUID().toString().replace("-", "")
    private val probe = "com.tony.opengbox.probe"

    private inner class Watch(app: InstalledApp) : java.io.Closeable {
        private val replies = LinkedBlockingQueue<Pair<Int, Bundle>>()
        val pid: Int
        private val control: Messenger

        init {
            val page = "$probe.ProbeWatchActivity"
            val index = engine.processSlots.assign(app.processKey, app.instanceId).index
            val reply = object : ResultReceiver(null) {
                override fun onReceiveResult(resultCode: Int, data: Bundle?) {
                    replies.offer(resultCode to (data ?: Bundle.EMPTY))
                }
            }.asFrameworkReceiver()
            val original = Intent().setClassName(probe, page).putExtra("token", token).putExtra("reply", reply)
            context.startActivity(Intent().apply {
                component = SlotProcesses.componentForIndex(context.packageName, index)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                putExtra(ProxyActivity.EXTRA_PACKAGE, probe)
                putExtra(ProxyActivity.EXTRA_COMPONENT, page)
                putExtra(ProxyActivity.EXTRA_SLOT, index)
                putExtra(ProxyActivity.EXTRA_INSTANCE, app.instanceId)
                putExtra(PendingIntentRoute.KEY_INSTALLATION, app.installationId)
                putExtra(GuestIntentEnvelope.ORIGINAL, original)
            })
            val init = receive(1, 16)
            pid = init.getInt("pid")
            @Suppress("DEPRECATION")
            control = requireNotNull(init.getParcelable<Messenger>("control"))
        }

        fun send(command: Int) = control.send(Message.obtain().apply { what = command })
        private fun receive(code: Int, seconds: Long = 6): Bundle {
            val (got, data) = checkNotNull(replies.poll(seconds, TimeUnit.SECONDS)) { "Missing event $code" }
            assertEquals(data.getString("error"), code, got)
            return data
        }
        fun next(): Pair<String?, Boolean> {
            val data = receive(2)
            assertEquals("content://$probe.signals/items/$token", data.getString("uri"))
            assertEquals(pid, data.getInt("pid"))
            return data.getString("role") to data.getBoolean("self")
        }
        fun assertIdle() = assertNull(replies.poll(350, TimeUnit.MILLISECONDS))
        override fun close() {
            send(3)
            receive(3)
        }
    }

    @Test fun privateChangesStayInOneInstallationAndHonorSelfNotifications() {
        val original = engine.registry.find(probe)
        if (InstrumentationRegistry.getArguments().getString("requireGuest") == "true") assertNotNull(original)
        assumeTrue(original != null)
        withProbeCopy(engine, requireNotNull(original)) { copy ->
            Watch(original).use { a ->
                Watch(copy).use { b ->
                    assertNotEquals(a.pid, b.pid)
                    a.send(1)
                    assertEquals("loud" to false, a.next())
                    a.assertIdle()
                    b.assertIdle()
                    b.send(2)
                    assertEquals(setOf("loud" to true, "quiet" to false), setOf(b.next(), b.next()))
                    a.assertIdle()
                    b.assertIdle()
                }
            }
        }
    }
}
