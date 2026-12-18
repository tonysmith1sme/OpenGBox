package com.tony.opengbox

import android.content.Intent
import android.os.Bundle
import android.os.ResultReceiver
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.proxy.ProxyActivity
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import com.tony.opengbox.core.engine.systemservice.PendingIntentRoute
import com.tony.opengbox.core.installer.InstallOutcome
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Run via tools/verify_guest_peers.ps1. The system never installs the peer APK. */
class GuestPeerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = ContainerEngine.get(context)
    private val args = InstrumentationRegistry.getArguments()
    private val token = args.getString("peerToken").orEmpty()
    private val peer = "com.tony.opengbox.testset.p$token"
    private val probe = "com.tony.opengbox.probe"

    private fun withPeer(test: (InstalledApp, InstalledApp) -> Unit) {
        assumeTrue(token.isNotEmpty())
        require(token.matches(Regex("[a-f0-9]{32}")) && engine.settings.currentUserId == 0)
        val source = File(context.cacheDir, "peer-$token.apk")
        val digest = MessageDigest.getInstance("SHA-256").digest(source.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(args.getString("peerSha"), digest)
        require(context.packageManager.getPackageArchiveInfo(source.path, 0)?.packageName == peer)
        require(engine.registry.find(peer) == null && !engine.paths.appDir(0, peer).exists() &&
            !engine.paths.dataDir(0, peer).exists())
        val original = requireNotNull(engine.registry.find(probe))
        val result = runBlocking { engine.installer.installFile(source, 0) }
        assertTrue(result.toString(), result is InstallOutcome.Success)
        val app = (result as InstallOutcome.Success).app
        try {
            assertEquals(peer, app.packageName)
            withProbeCopy(engine, original) { caller -> test(caller, app) }
        } finally {
            check(engine.registry.find(peer)?.installationId == app.installationId)
            check(runBlocking { engine.installer.uninstall(peer) })
            check(!engine.paths.dataDir(0, peer).exists())
        }
    }

    private fun request(caller: InstalledApp): Bundle {
        val page = "$probe.PeerProbe"
        val index = engine.processSlots.assign(caller.processKey, caller.instanceId).index
        val replies = LinkedBlockingQueue<Pair<Int, Bundle>>()
        val reply = object : ResultReceiver(null) {
            override fun onReceiveResult(resultCode: Int, data: Bundle?) {
                replies.offer(resultCode to (data ?: Bundle.EMPTY))
            }
        }.asFrameworkReceiver()
        val original = Intent().setClassName(probe, page).putExtra("peer", token).putExtra("reply", reply)
        context.startActivity(Intent().apply {
            component = SlotProcesses.componentForIndex(context.packageName, index)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or Intent.FLAG_ACTIVITY_NO_HISTORY
            putExtra(ProxyActivity.EXTRA_PACKAGE, probe)
            putExtra(ProxyActivity.EXTRA_COMPONENT, page)
            putExtra(ProxyActivity.EXTRA_SLOT, index)
            putExtra(ProxyActivity.EXTRA_INSTANCE, caller.instanceId)
            putExtra(PendingIntentRoute.KEY_INSTALLATION, caller.installationId)
            putExtra(GuestIntentEnvelope.ORIGINAL, original)
        })
        val received = requireNotNull(replies.poll(30, TimeUnit.SECONDS)) { "No peer result" }
        assertEquals(received.second.getString("error"), 1, received.first)
        return received.second
    }

    @Test fun onlyRequestedPublicProviderIsStartedAndAliasesShareOneInstance() = withPeer { caller, app ->
        val result = request(caller)
        val first = requireNotNull(result.getBundle("first"))
        val files = File(engine.paths.dataDir(0, peer, app.instanceId), "files")
        assertEquals(peer, first.getString("owner"))
        assertEquals(files.absolutePath, first.getString("path"))
        assertEquals(1, first.getInt("starts"))
        assertEquals(first.getInt("instance"), result.getInt("alias"))
        val started = files.list().orEmpty().filter { it.startsWith("started-") }.sorted()
        val blocked = listOf("private", "disabled", "protected", "paths", "worker").filter { result.getBoolean(it) }
        assertTrue("Unexpected read: $blocked, initialized: $started", blocked.isEmpty())
        assertEquals(listOf("started-Public"), started)
    }
}
