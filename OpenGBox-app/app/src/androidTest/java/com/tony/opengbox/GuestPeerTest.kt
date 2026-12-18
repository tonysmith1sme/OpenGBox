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

    private fun request(caller: InstalledApp, kind: String? = null, allow: Boolean = true,
                        worker: Boolean = false, watch: Boolean = false): Bundle {
        val page = "$probe.PeerProbe"
        val index = engine.processSlots.assign(caller.processKey, caller.instanceId).index
        val replies = LinkedBlockingQueue<Pair<Int, Bundle>>()
        val reply = object : ResultReceiver(null) {
            override fun onReceiveResult(resultCode: Int, data: Bundle?) {
                replies.offer(resultCode to (data ?: Bundle.EMPTY))
            }
        }.asFrameworkReceiver()
        val original = Intent().setClassName(probe, page).putExtra("peer", token).putExtra("reply", reply)
        if (kind != null) original.putExtra("kind", kind)
        if (worker) original.putExtra("worker", true)
        if (watch) original.putExtra("watch", true)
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
        fun receive(seconds: Long = 16L): Pair<Int, Bundle> =
            requireNotNull(replies.poll(seconds, TimeUnit.SECONDS)) { "No peer result for $kind" }
        if (kind == null) {
            val received = receive()
            assertEquals(received.second.getString("error"), 1, received.first)
            return received.second
        }
        val hello = receive()
        assertEquals(4, hello.first)
        val sender = hello.second.getInt("pid")
        if (kind == "Lifecycle") {
            val events = arrayListOf<Bundle>()
            var started: Bundle? = null
            var stopped: Bundle? = null
            while (events.size < 5 || started == null || stopped == null) {
                val (code, data) = receive()
                when (code) {
                    10 -> started = data
                    11 -> events.add(data)
                    12 -> {
                        assertTrue("Worker service stop was not delivered", data.getBoolean("stopped"))
                        stopped = data
                    }
                    else -> fail("Service lifecycle error $code")
                }
            }
            assertEquals(emptyList<String>(), started.getStringArrayList("denied"))
            assertTrue(started.getBoolean("names") && stopped.getBoolean("name"))
            assertEquals(listOf("start", "start", "bind", "unbind", "destroy"), events.map { it.getString("step") })
            assertEquals(listOf("one", "two"), events.take(2).map { it.getString("marker") })
            assertTrue(events[0].getInt("id") > 0 && events[1].getInt("id") > events[0].getInt("id"))
            val first = events.first()
            assertNotEquals(sender, first.getInt("pid"))
            for (event in events) {
                assertTrue(event.getBoolean("main"))
                assertEquals(first.getInt("pid"), event.getInt("pid"))
                assertEquals(first.getInt("identity"), event.getInt("identity"))
                assertEquals(File(engine.paths.dataDir(0, peer), "files").absolutePath, event.getString("path"))
                if (android.os.Build.VERSION.SDK_INT >= 28) assertEquals("$peer:worker", event.getString("process"))
            }
            return first
        }
        var response = receive()
        if (response.first == 3) {
            if (!allow) {
                assertNull("Restricted $kind was delivered", replies.poll(900, TimeUnit.MILLISECONDS))
                return Bundle.EMPTY
            }
            response = receive()
        }
        if (!allow) {
            assertEquals("Restricted $kind", 0, response.first)
            return Bundle.EMPTY
        }
        assertEquals(response.second.getString("error") ?: kind, 1, response.first)
        with(response.second) {
            assertEquals(peer, getString("owner"))
            assertEquals(File(engine.paths.dataDir(0, peer), "files").absolutePath, getString("path"))
            assertEquals(if (kind == "Notice") "Receiver" else kind, getString("name"))
            assertEquals("$sender-$kind", getString("marker"))
            assertNotEquals(sender, getInt("pid"))
        }
        return response.second
    }

    private fun verifyComponent(kind: String) = withPeer { caller, _ ->
        for (prefix in listOf("Private", "Protected", "Disabled")) request(caller, prefix + kind, allow = false)
        request(caller, kind)
        if (kind == "Receiver") request(caller, "Notice")
    }

    @Test fun iconsLabelsAndXmlFollowTheRegisteredApkAndItsLanguage() = withPeer { caller, app ->
        val pm: android.content.pm.PackageManager = com.tony.opengbox.core.engine.gms.compat.GuestPackageManager(
            context.packageManager, engine.gmsPackageState().forCaller(caller),
        )
        val target = android.content.ComponentName(peer, "com.tony.opengbox.peer.Peer\$Page")
        val intent = Intent().setComponent(target)
        val blue = 0xff1565c0.toInt()
        val green = 0xff2e7d32.toInt()
        fun colorOf(icon: android.graphics.drawable.Drawable?): Int {
            assertTrue("Expected color resource, found $icon", icon is android.graphics.drawable.ColorDrawable)
            return (icon as android.graphics.drawable.ColorDrawable).color
        }
        val original = context.resources.configuration.locales.toLanguageTags()
        val info = pm.getApplicationInfo(peer, android.content.pm.PackageManager.GET_META_DATA)
        val page = pm.getActivityInfo(target, 0)
        assertNotEquals(0, info.icon)
        assertNotEquals(0, info.labelRes)
        assertNotEquals(0, page.icon)
        val listing = requireNotNull(pm.getPackageInfo(peer, 0).applicationInfo)
        assertEquals(info.icon, listing.icon)
        assertEquals(info.labelRes, listing.labelRes)
        try {
            engine.guestLocales.set(app, "en-US")
            assertEquals(blue, colorOf(pm.getApplicationIcon(peer)))
            assertEquals(blue, colorOf(pm.getApplicationIcon(info)))
            assertEquals(blue, colorOf(info.loadIcon(pm)))
            assertEquals(blue, colorOf(pm.getApplicationBanner(peer)))
            assertEquals(blue, colorOf(pm.getApplicationLogo(info)))
            assertEquals(green, colorOf(pm.getActivityIcon(intent)))
            assertEquals(green, colorOf(pm.getActivityIcon(target)))
            assertEquals(green, colorOf(page.loadIcon(pm)))
            assertEquals(green, colorOf(pm.getActivityBanner(target)))
            assertEquals(green, colorOf(pm.getActivityLogo(intent)))
            assertEquals("Peer Library", pm.getApplicationLabel(info).toString())
            assertEquals("Reading list", page.loadLabel(pm).toString())
            val meta = info.metaData.getInt("fixture.catalog")
            assertTrue(meta != 0)
            requireNotNull(pm.getXml(peer, meta, null)).use { parser ->
                var event = parser.next()
                while (event == org.xmlpull.v1.XmlPullParser.START_DOCUMENT) event = parser.next()
                assertEquals(org.xmlpull.v1.XmlPullParser.START_TAG, event)
                assertEquals("fixture", parser.name)
                assertEquals("peer-bookmarks", parser.getAttributeValue(null, "kind"))
            }
            val wrong = android.content.pm.ApplicationInfo(info).apply {
                sourceDir = caller.apkPath
                publicSourceDir = caller.apkPath
            }
            val english = pm.getResourcesForApplication(peer)
            assertSame(english.assets, pm.getResourcesForApplication(wrong).assets)
            assertEquals("Peer Library", pm.getText(peer, info.labelRes, wrong).toString())
            assertEquals(blue, colorOf(pm.getDrawable(peer, info.icon, wrong)))
            assertNull(pm.getXml(peer, 0, wrong))
            assertNull(pm.getText(peer, 0, null))
            assertNull(pm.getDrawable(peer, 0, wrong))
            engine.guestLocales.set(app, "fr-FR")
            val french = pm.getResourcesForActivity(target)
            assertNotSame(english.assets, french.assets)
            assertEquals("fr", french.configuration.locales[0].language)
            assertEquals("Bibliothèque", pm.getApplicationLabel(info).toString())
            assertEquals("À lire", page.loadLabel(pm).toString())
            assertEquals("Peer Library", english.getString(info.labelRes))
            assertEquals(original, context.resources.configuration.locales.toLanguageTags())
            assertEquals(context.getString(android.R.string.ok),
                pm.getResourcesForApplication("android").getString(android.R.string.ok))
            try {
                pm.getResourcesForActivity(android.content.ComponentName(peer, "$peer.Missing"))
                fail("Missing guest activity returned resources")
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) { /* expected */ }
        } finally { engine.guestLocales.set(app, "") }
    }

    @Test fun crossPackagePagesRespectVisibility() = verifyComponent("Page")
    @Test fun startedAndBoundServiceSharesWorkerUntilStopAndFinalUnbind() = withPeer { caller, app ->
        request(caller, "Lifecycle")
        assertNotNull(engine.processSlots.indexOf(app.processKeyFor("$peer:worker")))
        assertNull(engine.processSlots.indexOf(app.processKey))
    }
    @Test fun idleCallerCanBeRemovedAfterItsPageFinishes() = withPeer { caller, _ ->
        val result = request(caller)
        assertNotNull(result.getBundle("first"))
        // Give Android time to cache a process without a visible activity.
        // withProbeCopy will require all lifetime locks to be released.
        android.os.SystemClock.sleep(17_000)
    }
    @Test fun crossPackageBindingExchangesMessagesOnlyWithPublicServices() = verifyComponent("Endpoint")
    @Test fun explicitAndPackageScopedBroadcastsReachOnlyPublicReceivers() = verifyComponent("Receiver")

    @Test fun contentObserversSeeOriginalPathsAndStopAfterUnregister() = withPeer { caller, _ ->
        val result = request(caller, watch = true)
        val events = requireNotNull(result.getStringArrayList("events"))
        val base = "content://$peer.worker/items"
        assertEquals(listOf("tree:false:$base/a%20b?n=1", "tree:false:$base", "exact:false:$base").sorted(),
            events.take(3).sorted())
        assertEquals(listOf("exact:false:$base"), events.drop(3))
    }

    @Test fun secondaryProviderReturnsCallsAndCursorsFromItsDeclaredProcess() = withPeer { caller, app ->
        val result = request(caller, worker = true)
        val files = File(engine.paths.dataDir(0, peer, app.instanceId), "files")
        assertEquals(peer, result.getString("owner"))
        assertEquals(files.absolutePath, result.getString("path"))
        assertEquals(1, result.getInt("starts"))
        assertEquals(result.getInt("instance"), result.getInt("alias"))
        assertNotEquals(result.getInt("callerPid"), result.getInt("pid"))
        assertEquals(listOf("blue", "green"), result.getStringArrayList("items"))
        if (android.os.Build.VERSION.SDK_INT >= 28) assertEquals("$peer:worker", result.getString("process"))
        assertNotNull(engine.processSlots.indexOf(app.processKeyFor("$peer:worker")))
        assertNull(engine.processSlots.indexOf(app.processKey))
        assertEquals(listOf("started-Worker"), files.list().orEmpty().filter { it.startsWith("started-") })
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
        val blocked = listOf("private", "disabled", "protected", "paths").filter { result.getBoolean(it) }
        assertTrue("Unexpected read: $blocked, initialized: $started", blocked.isEmpty())
        assertEquals(listOf("started-Public"), started)
    }
}
