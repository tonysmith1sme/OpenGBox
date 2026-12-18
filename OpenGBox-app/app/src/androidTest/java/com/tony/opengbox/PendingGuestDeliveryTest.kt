package com.tony.opengbox

import android.app.PendingIntent
import android.app.AlarmManager
import android.content.Intent
import android.os.Bundle
import android.os.ResultReceiver
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.systemservice.GuestAlarmRegistry
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope
import com.tony.opengbox.core.engine.proxy.ProxyActivity
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Requires the matching :probe-guest debug APK installed inside OpenGBox. */
class PendingGuestDeliveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val pkg = "com.tony.opengbox.probe"

    @Test fun mutableService() = send("service")
    @Test fun immutableService() = send("service", immutable = true)
    @Test fun foregroundService() = send("foreground")
    @Test fun coldServiceRetainsItsCreatorCopy() = cold("service")
    @Test fun coldBroadcastRetainsItsCreatorCopy() = cold("broadcast")
    @Test fun coldActivityRetainsItsCreatorCopy() = cold("activity")

    private fun cold(kind: String) {
        val engine = ContainerEngine.get(context)
        withProbeCopy(engine, requireNotNull(engine.registry.find(pkg))) { copy ->
            send(kind, instance = copy.instanceId, cold = true)
        }
    }
    @Test fun manifestBroadcast() = send("broadcast")
    @Test fun asyncManifestBroadcast() = send("async")
    @Test fun mutableActivity() = send("activity")
    @Test fun immutableActivity() = send("activity", immutable = true)
    @Test fun recreateWithGuestOnlyParcelable() = send("recreate")
    @Test fun packageOnlyActivity() = send("implicitActivity", true)
    @Test fun packageOnlyAlias() = send("alias", true)
    @Test fun packageOnlyService() = send("implicitService", true)
    @Test fun packageOnlyBroadcast() = send("implicitBroadcast", true)
    @Test fun packageOnlyBroadcastRunsInItsDeclaredProcess() {
        val engine = ContainerEngine.get(context)
        val app = requireNotNull(engine.registry.find(pkg))
        val key = app.processKeyFor("$pkg:probeReceiver")
        val previous = engine.processSlots.indexOf(key)
        try {
            send("implicitBackground", true)
            val reserved = requireNotNull(engine.processSlots.indexOf(key))
            assertNotEquals(engine.processSlots.indexOf(app.processKey), reserved)
        } finally {
            if (previous == null) engine.processSlots.release(key)
        }
    }
    @Test fun directPackageBroadcast() = send("direct", true)
    @Test fun applicationContextPreservesActivityPayload() = send("screenContext")
    @Test fun contextOpensTheSoleLocalHandlerWithoutAnExplicitPackage() = send("screenContextUnscoped")
    @Test fun activityOpensTheSoleLocalHandlerWithoutAnExplicitPackage() = send("screenActivityUnscoped")
    @Test fun textChooserTransfersOnlyTheSelectedPageInItsOwnCopy() = share("screenShare")
    @Test fun applicationCanOpenTheTextChooser() = share("screenContextShare")
    @Test fun cancellingTextChooserDoesNotSendAnything() = share("screenShareCancel")
    @Test fun pickedGuestReadsOnlyTheGrantedImage() = withTestImages(context) { share("screenShareImage") }
    @Test fun multipleImagesKeepClipOrderAndContent() = withTestImages(context) { share("screenContextShareImages") }
    @Test fun selectionAfterImageRevocationDoesNotSendAnything() = withTestImages(context) {
        share("screenShareRevokedImage")
    }

    private fun share(kind: String) {
        val engine = ContainerEngine.get(context)
        val source = requireNotNull(engine.registry.find(pkg))
        withProbeCopy(engine, source) { copy -> send(kind, instance = copy.instanceId) }
    }

    private fun chooseSyntheticPage(monitor: android.app.Instrumentation.ActivityMonitor, kind: String) {
        val runner = InstrumentationRegistry.getInstrumentation()
        val page = requireNotNull(runner.waitForMonitorWithTimeout(monitor, 12000)) { "No local chooser" }
        runner.waitForIdleSync()
        if (kind.contains("Revoked")) releaseTestImages(context)
        runner.runOnMainSync {
            val field = page.javaClass.getDeclaredField("dialog").apply { isAccessible = true }
            val dialog = field.get(page) as android.app.AlertDialog
            assertTrue(dialog.isShowing)
            val list = dialog.listView
            assertEquals(1, list.count)
            val item = list.adapter.getView(0, null, list)
            assertEquals("OpenGBox fixture", item.findViewById<android.widget.TextView>(android.R.id.text1).text)
            assertTrue(item.findViewById<android.widget.TextView>(android.R.id.text2).text.startsWith(pkg))
            if (kind.endsWith("Cancel")) {
                assertTrue(dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick())
            } else {
                assertTrue(list.performItemClick(item, 0, list.adapter.getItemId(0)))
            }
        }
        runner.waitForIdleSync()
    }
    @Test fun activityResolvesAPackageScopedAlias() = send("screenActivityAlias")
    @Test fun missingPackageLinksDoNotLaunchAnUnrelatedScreen() {
        send("screenContextMissing")
        send("screenActivityMissing")
    }
    @Test fun applicationContextLaunchesAStack() = send("screenContextStack")
    @Test fun activityLaunchesAStack() = send("screenActivityStack")
    @Test fun oneShotPendingStackReturnsThroughBothActivities() = send("screenPendingStack")
    @Test fun activityResultReturnsAParcelableAndClip() = send("resultOk")
    @Test fun cancellationReturnsNoInventedData() = send("resultCancelled")
    @Test fun activityResultSurvivesChildRecreation() = send("resultRecreate")
    @Test fun activityResultGoesToTheOriginatingClone() {
        val engine = ContainerEngine.get(context)
        withProbeCopy(engine, requireNotNull(engine.registry.find(pkg))) {
            send("resultOk", instance = it.instanceId)
        }
    }
    @Test fun mutableTokenAcceptsItsFirstRealCategory() = send("category")
    @Test fun immutableTokenIgnoresNewCategories() = send("category", immutable = true)
    @Test fun creatorCategoriesRequireExplicitReplacement() {
        send("categoryDefault")
        send("categoryReplace")
    }
    @Test fun launchingFromACloneKeepsThePrivateDirectoryAndActivityClassLoader() {
        val engine = ContainerEngine.get(context)
        withProbeCopy(engine, requireNotNull(engine.registry.find(pkg))) {
            send("screenContextAlias", instance = it.instanceId)
            send("screenActivity", instance = it.instanceId)
        }
    }
    @Test fun guestReceivesSuccessfulInstallResult() = send("install")
    @Test fun guestReceivesFailedInstallResult() = send("invalidInstall")
    @Test fun reinstallOfTemporaryCopyPreservesItsDataAndOriginalRegistration() {
        val engine = ContainerEngine.get(context)
        val original = requireNotNull(engine.registry.find(pkg))
        val store = engine.gmsPackageState().forCaller(original)
        val pm = com.tony.opengbox.core.engine.gms.compat.GuestPackageManager(context.packageManager, store)
        val initial = store.containerApps.filter { it.packageName == pkg }.map { it.virtualUid }.toSet()
        var copyUid = -1
        withProbeCopy(engine, original, allowSelfUpdate = true) { copy ->
            copyUid = copy.virtualUid
            assertFalse(copyUid in initial)
            assertArrayEquals(arrayOf(pkg), pm.getPackagesForUid(copyUid))
            val self = engine.gmsPackageState().forCaller(copy)
            assertEquals(copy, self.installed(pkg))
            val data = engine.paths.dataDir(copy.userId, pkg, copy.instanceId)
            val marker = java.io.File(data, "files/update-marker")
            marker.parentFile!!.mkdirs()
            marker.writeText("keep")
            send("invalidInstall", instance = copy.instanceId)
            assertEquals(copy, engine.registry.find(pkg, copy.instanceId))
            assertEquals("keep", marker.readText())
            send("install", instance = copy.instanceId)
            val updated = requireNotNull(engine.registry.find(pkg, copy.instanceId))
            assertTrue(updated.installedAt > copy.installedAt)
            assertTrue(copy.installationId.isNotBlank())
            assertNotEquals(original.installationId, copy.installationId)
            val current = com.tony.opengbox.core.engine.gms.compat.GuestPackageManager(context.packageManager, self)
                .getPackageInfo(pkg, 0)
            assertEquals(copy.installedAt, current.firstInstallTime)
            assertEquals(updated.installedAt, current.lastUpdateTime)
            // The install was published by a different Android process.
            assertEquals(updated, self.installed(pkg))
            assertEquals(original, store.installed(pkg))
            assertEquals(copy, updated.copy(installedAt = copy.installedAt))
            assertEquals(original, engine.registry.find(pkg))
            assertEquals("keep", marker.readText())
        }
        assertFalse(pm.getPackagesForUid(copyUid)?.contains(pkg) == true)
        assertEquals(original, store.installed(pkg))
    }
    @Test fun guestLaunchSenderOpensInfoActivity() {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 33)
        send("launch")
    }

    private data class HeldToken(
        val token: PendingIntent, val results: LinkedBlockingQueue<Pair<Int, Bundle>>, val creatorPid: Int,
    )

    @Test fun cancellingAnAlarmDoesNotLoseTheOtherCopysColdBroadcast() {
        val engine = ContainerEngine.get(context)
        val original = requireNotNull(engine.registry.find(pkg))
        val request = java.util.Random().nextInt(Int.MAX_VALUE)
        val manager = context.getSystemService(android.app.AlarmManager::class.java)
        withProbeCopy(engine, original) { copy ->
            val held = mutableListOf<HeldToken>()
            try {
                send("alarm", immutable = true, instance = copy.instanceId, cold = true, request = request,
                    capture = { held += it })
                send("alarmCancel", immutable = true, request = request, capture = { held += it })
                val fired = held.first()
                val cancelled = held.last()
                assertNotEquals(fired.token, cancelled.token)
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    assertEquals(1, GuestAlarmRegistry.count(context, copy))
                }
                val received = requireNotNull(fired.results.poll(90, TimeUnit.SECONDS)) { "No AlarmManager delivery" }
                assertEquals(received.second.getString("error"), 2, received.first)
                with(received.second) {
                    assertEquals("broadcast", getString("kind"))
                    assertEquals("$pkg.PendingGuestReceiver", getString("component"))
                    assertEquals("fixture://pending/$request", getString("data"))
                    assertEquals("creator", getString("fixed"))
                    assertFalse(getBoolean("hostExtras"))
                    assertNotEquals(fired.creatorPid, getInt("pid"))
                    assertEquals(java.io.File(engine.paths.dataDir(copy.userId, pkg, copy.instanceId), "files").absolutePath,
                        getString("directory"))
                }
                assertNull(cancelled.results.poll(1500, TimeUnit.MILLISECONDS))
                assertTrue(fired.results.isEmpty())
            } finally {
                held.forEach { manager.cancel(it.token); it.token.cancel() }
            }
        }
    }

    private fun alarmManager(app: InstalledApp): AlarmManager {
        val guest = com.tony.opengbox.core.engine.context.GuestContext(context, pkg, app.instanceId,
            context.classLoader, context.resources, alarmOwner = app)
        val local = requireNotNull(guest.getSystemService(AlarmManager::class.java))
        assertNotSame(context.getSystemService(AlarmManager::class.java), local)
        assertSame(local, guest.getSystemService(android.content.Context.ALARM_SERVICE))
        return local
    }

    @Test fun reinstallingACopyRetiresAlarmsAndIsolatesOldManagers() {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 34)
        val engine = ContainerEngine.get(context)
        val original = requireNotNull(engine.registry.find(pkg))
        val handler = android.os.Handler(context.mainLooper)
        val retired = java.util.concurrent.CountDownLatch(1)
        val survivor = java.util.concurrent.CountDownLatch(1)
        val old = AlarmManager.OnAlarmListener { retired.countDown() }
        val fresh = AlarmManager.OnAlarmListener { survivor.countDown() }
        lateinit var first: InstalledApp
        lateinit var stale: AlarmManager
        withProbeCopy(engine, original) { copy ->
            first = copy
            stale = alarmManager(copy)
            stale.set(AlarmManager.ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime() + 3000L,
                "old-probe", old, handler)
            assertEquals(1, GuestAlarmRegistry.count(context, copy))
        }
        try {
            assertEquals(0, GuestAlarmRegistry.count(context, first))
            withProbeCopy(engine, original) { copy ->
                assertEquals(first.instanceId, copy.instanceId)
                assertNotEquals(first.installationId, copy.installationId)
                val manager = alarmManager(copy)
                try {
                    manager.set(AlarmManager.ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime() + 3000L,
                        "new-probe", fresh, handler)
                    stale.cancelAll()
                    assertEquals(1, GuestAlarmRegistry.count(context, copy))
                    assertTrue("New alarm did not arrive", survivor.await(90, TimeUnit.SECONDS))
                    assertFalse(retired.await(400, TimeUnit.MILLISECONDS))
                } finally { manager.cancel(fresh) }
            }
        } finally { stale.cancel(old) }
    }

    @Test fun bulkAlarmCancellationStaysWithinAnInstallation() {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 34)
        val engine = ContainerEngine.get(context)
        val original = requireNotNull(engine.registry.find(pkg))
        val registry = GuestAlarmRegistry
        val request = java.util.Random().nextInt(Int.MAX_VALUE)
        val held = mutableListOf<HeldToken>()
        withProbeCopy(engine, original) { copy ->
            val clone = alarmManager(copy)
            val primary = alarmManager(original)
            val fired = java.util.concurrent.CountDownLatch(1)
            val cancelled = java.util.concurrent.CountDownLatch(1)
            val listener = android.app.AlarmManager.OnAlarmListener { fired.countDown() }
            val other = android.app.AlarmManager.OnAlarmListener { cancelled.countDown() }
            val handler = android.os.Handler(context.mainLooper)
            try {
                // This alarm is scheduled in a remote slot. Its cancellation
                // and both listeners use distinct managers in this process.
                send("alarm", immutable = true, instance = copy.instanceId, request = request,
                    capture = { held += it })
                assertEquals(1, registry.count(context, copy))
                val trigger = android.os.SystemClock.elapsedRealtime() + 3000L
                primary.set(android.app.AlarmManager.ELAPSED_REALTIME, trigger, "probe-first", listener, handler)
                clone.set(android.app.AlarmManager.ELAPSED_REALTIME, trigger, "probe-second", other, handler)
                assertEquals(2, registry.count(context, copy))
                val before = registry.count(context, original)
                assertTrue(before > 0)
                clone.cancelAll()
                assertEquals(0, registry.count(context, copy))
                assertEquals(before, registry.count(context, original))
                assertTrue("Other installation lost its listener", fired.await(90, TimeUnit.SECONDS))
                assertFalse(cancelled.await(500, TimeUnit.MILLISECONDS))
                assertNull(held.single().results.poll(500, TimeUnit.MILLISECONDS))
            } finally {
                primary.cancel(listener)
                clone.cancel(other)
                held.forEach { clone.cancel(it.token); it.token.cancel() }
            }
        }
    }

    @Test fun reusingAnInstanceNumberDoesNotReviveItsOldToken() {
        val engine = ContainerEngine.get(context)
        val original = requireNotNull(engine.registry.find(pkg))
        val request = java.util.Random().nextInt(Int.MAX_VALUE)
        var instance = 0
        var slot: Int? = null
        val held = mutableListOf<HeldToken>()
        try {
            withProbeCopy(engine, original) { first ->
                instance = first.instanceId
                send("broadcast", instance = instance, request = request, capture = { held += it })
                slot = requireNotNull(engine.processSlots.indexOf(first.processKey))
            }
            val old = held.single()
            // A rejected send between installations must not strand a blank
            // slot process with the previous index permanently reserved.
            val finished = java.util.concurrent.CountDownLatch(1)
            try {
                old.token.send(context, 0, Intent(), { _, _, _, _, _ -> finished.countDown() }, null)
                assertTrue(finished.await(8, TimeUnit.SECONDS))
            } catch (_: PendingIntent.CanceledException) { }
            assertNull(old.results.poll(350, TimeUnit.MILLISECONDS))
            withProbeCopy(engine, original) { second ->
                assertEquals(instance, second.instanceId)
                send("broadcast", instance = instance, request = request, capture = { held += it })
                assertEquals(slot, engine.processSlots.indexOf(second.processKey))
                val fresh = held.last()
                assertNotEquals("Old token was updated for a different install", old.token, fresh.token)
                try { old.token.send(context, 0, Intent().putExtra("status", 19)) }
                catch (_: PendingIntent.CanceledException) { /* A cancelled sender is safe too. */ }
                fresh.token.send(context, 0, Intent().putExtra("status", 23))
                val delivery = requireNotNull(fresh.results.poll(10, TimeUnit.SECONDS))
                assertEquals(2, delivery.first)
                assertEquals(23, delivery.second.getInt("status"))
                assertNull(old.results.poll(600, TimeUnit.MILLISECONDS))
                assertTrue(fresh.results.isEmpty())
            }
        } finally { held.forEach { it.token.cancel() } }
    }

    @Suppress("DEPRECATION")
    private fun send(kind: String, immutable: Boolean = false, instance: Int = 1, cold: Boolean = false,
                     request: Int = java.util.Random().nextInt(Int.MAX_VALUE), capture: ((HeldToken) -> Unit)? = null) {
        val engine = ContainerEngine.get(context)
        val fixture = engine.registry.find(pkg, instance)
        val cls = "$pkg.PendingGuestActivity"
        val available = fixture != null && context.packageManager.getPackageArchiveInfo(
            fixture.apkPath, android.content.pm.PackageManager.GET_ACTIVITIES,
        )?.activities?.any { it.name == cls } == true
        if (InstrumentationRegistry.getArguments().getString("requireGuest") == "true") {
            assertTrue("Import the current :probe-guest APK into OpenGBox", available)
        }
        assumeTrue("No pending guest fixture installed", available)
        val app = requireNotNull(fixture)
        val index = engine.processSlots.assign(app.processKey, app.instanceId).index
        val results = LinkedBlockingQueue<Pair<Int, Bundle>>()
        val receiver = object : ResultReceiver(null) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                results.offer(resultCode to (resultData ?: Bundle.EMPTY))
            }
        }
        val reply = receiver.asFrameworkReceiver()
        val guest = Intent().setClassName(pkg, cls).putExtra("reply", reply)
            .putExtra("request", request).putExtra("kind", kind).putExtra("immutable", immutable)
        val files = java.io.File(engine.paths.dataDir(app.userId, pkg, instance), "files")
        if (cold) {
            require(instance > 1)
            files.mkdirs()
            check(java.io.File(files, "cold-$request").createNewFile())
            guest.putExtra("cold", true)
        }
        val monitor = if (kind.contains("Share")) InstrumentationRegistry.getInstrumentation().addMonitor(
            com.tony.opengbox.core.engine.systemservice.GuestChooserActivity::class.java.name, null, false,
        ) else null
        context.startActivity(Intent().apply {
            component = SlotProcesses.componentForIndex(context.packageName, index)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            if (!kind.startsWith("result")) addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY)
            putExtra(ProxyActivity.EXTRA_PACKAGE, pkg)
            putExtra(ProxyActivity.EXTRA_COMPONENT, cls)
            putExtra(ProxyActivity.EXTRA_SLOT, index)
            putExtra(com.tony.opengbox.core.engine.systemservice.PendingIntentRoute.KEY_INSTALLATION, app.installationId)
            putExtra(ProxyActivity.EXTRA_INSTANCE, app.instanceId)
            putExtra(GuestIntentEnvelope.ORIGINAL, guest)
        })
        if (monitor != null) {
            try { chooseSyntheticPage(monitor, kind) }
            finally { InstrumentationRegistry.getInstrumentation().removeMonitor(monitor) }
            if (kind.endsWith("Cancel") || kind.contains("Revoked")) {
                assertNull(results.poll(1200, TimeUnit.MILLISECONDS))
                return
            }
        }
        val created = requireNotNull(results.poll(20, TimeUnit.SECONDS)) { "Guest failed to create $kind" }
        if (kind.startsWith("result")) {
            assertEquals(created.second.getString("error"), 9, created.first)
            with(created.second) {
                assertEquals(0x7b21, getInt("request"))
                assertEquals(java.io.File(engine.paths.dataDir(app.userId, pkg, instance), "files").absolutePath,
                    getString("directory"))
                if (kind == "resultCancelled") {
                    assertEquals(android.app.Activity.RESULT_CANCELED, getInt("code"))
                    assertTrue(getBoolean("missing"))
                } else {
                    assertEquals(android.app.Activity.RESULT_OK, getInt("code"))
                    assertEquals(if (kind == "resultRecreate") "saved-$request" else "result-$request", getString("payload"))
                    assertEquals("picked-$request", getString("clip"))
                    assertEquals("fixture://result/$request", getString("data"))
                    assertEquals("text/plain", getString("type"))
                }
            }
            return
        }
        if (kind.startsWith("screen")) {
            if (kind.endsWith("Missing")) {
                assertEquals(created.second.getString("error"), 7, created.first)
                return
            }
            fun checkPage(result: Pair<Int, Bundle>, alias: Boolean) {
                assertEquals(result.second.getString("error"), 2, result.first)
                with(result.second) {
                    assertEquals(if (alias) "$pkg.AliasEntry" else "$pkg.StateGuestActivity", getString("component"))
                    val sharing = kind.contains("Share")
                    val multiple = kind.endsWith("Images")
                    val image = multiple || kind.endsWith("Image")
                    assertEquals(when {
                        multiple -> Intent.ACTION_SEND_MULTIPLE
                        sharing -> Intent.ACTION_SEND
                        alias -> "fixture.ALIAS"
                        else -> "fixture.IMPLICIT"
                    }, getString("action"))
                    assertEquals("guest-$request", getString("marker"))
                    if (!image) assertEquals("clip-$request", getString("clip"))
                    assertEquals("creator", getString("fixed"))
                    if (image) {
                        assertEquals("image/png", getString("type"))
                        assertNull(getString("data"))
                        assertNull(getString("shared"))
                        val colors = intArrayOf(android.graphics.Color.BLUE, android.graphics.Color.GREEN)
                        assertArrayEquals(getString("imageError"), colors.copyOf(if (multiple) 2 else 1), getIntArray("colors"))
                    } else if (sharing) {
                        assertEquals("text/x-opengbox-fixture", getString("type"))
                        assertEquals("fixture-$request", getString("shared"))
                        assertNull(getString("data"))
                    } else {
                        assertEquals("text/plain", getString("type"))
                        assertEquals("fixture://pending/$request", getString("data"))
                    }
                    assertEquals(java.io.File(engine.paths.dataDir(app.userId, pkg, instance), "files").absolutePath,
                        getString("directory"))
                    assertFalse(getBoolean("hostExtras"))
                }
            }
            val stack = kind.endsWith("Stack")
            val first = if (kind == "screenPendingStack") {
                assertEquals(created.second.getString("error"), 8, created.first)
                val token = requireNotNull(created.second.getParcelable<PendingIntent>("token"))
                token.send(context, 0, Intent().putExtra("fixed", "sender"))
                try {
                    token.send()
                    fail("One-shot callback was still active")
                } catch (_: PendingIntent.CanceledException) { }
                requireNotNull(results.poll(12, TimeUnit.SECONDS)) { "Missing pending activity stack" }
            } else created
            checkPage(first, kind.endsWith("Alias") || stack)
            if (stack) checkPage(requireNotNull(results.poll(12, TimeUnit.SECONDS)) { "Back stack lost its parent" }, false)
            return
        }
        if (kind == "launch") {
            assertEquals(created.second.getString("error"), 5, created.first)
            val sender = requireNotNull(created.second.getParcelable<android.content.IntentSender>("sender"))
            sender.sendIntent(context, 0, Intent().putExtra("injected", true), null, null)
            val launched = requireNotNull(results.poll(12, TimeUnit.SECONDS)) { "Missing INFO activity" }
            assertEquals(6, launched.first)
            with(launched.second) {
                assertEquals("$pkg.LaunchProbeActivity", getString("component"))
                assertEquals(Intent.ACTION_MAIN, getString("action"))
                assertTrue(getBoolean("info"))
                assertFalse(getBoolean("injected"))
            }
            return
        }
        if (kind == "install" || kind == "invalidInstall") {
            assertEquals(created.second.getString("error"), 3, created.first)
            val id = created.second.getInt("session")
            val virtual = com.tony.opengbox.core.installer.IsolatedPackageInstaller.create(
                context.packageManager.packageInstaller, pkg, app.userId, app.instanceId,
            )
            try {
                val delivery = requireNotNull(results.poll(45, TimeUnit.SECONDS)) { "Missing install result $id" }
                assertEquals(delivery.second.getString("error"), 4, delivery.first)
                val success = kind == "install"
                with(delivery.second) {
                    assertEquals(id, getInt("session"))
                    assertEquals(if (success) android.content.pm.PackageInstaller.STATUS_SUCCESS
                        else android.content.pm.PackageInstaller.STATUS_FAILURE_INVALID, getInt("status"))
                    assertEquals(if (success) 1 else -2, getInt("legacy"))
                    assertEquals(pkg, getString("package"))
                    assertTrue(getBoolean("message"))
                    assertFalse(getBoolean("active"))
                }
                assertNull(virtual.getSessionInfo(id))
                assertFalse(context.packageManager.packageInstaller.mySessions.any { it.sessionId == id })
                assertTrue(java.io.File(app.apkPath).isFile)
            } finally {
                virtual.abandonSession(id)
            }
            return
        }
        if (kind == "direct") {
            assertEquals(2, created.first)
            assertEquals("broadcast", created.second.getString("kind"))
            assertEquals("$pkg.PendingGuestReceiver", created.second.getString("component"))
            assertEquals("fixture.IMPLICIT", created.second.getString("action"))
            assertFalse(created.second.getBoolean("hostExtras"))
            return
        }
        assertEquals(created.second.getString("error"), 1, created.first)
        val token = requireNotNull(created.second.getParcelable<PendingIntent>("token"))
        var retained = false
        try {
            if (cold) {
                val lifetime = requireNotNull(created.second.getBinder("lifetime"))
                val dead = java.util.concurrent.CountDownLatch(1)
                assertNotEquals(android.os.Process.myPid(), created.second.getInt("creatorPid"))
                val watcher = android.os.IBinder.DeathRecipient { dead.countDown() }
                try {
                    lifetime.linkToDeath(watcher, 0)
                } catch (_: android.os.DeadObjectException) { dead.countDown() }
                assertTrue("Creator did not exit", dead.await(8, TimeUnit.SECONDS))
                assertFalse(lifetime.isBinderAlive)
                assertEquals(index, engine.processSlots.indexOf(app.processKey))
                assertTrue(results.isEmpty())
            }
            if (capture != null) {
                capture(HeldToken(token, results, created.second.getInt("creatorPid")))
                retained = true
                return
            }
            val fill = Intent("fixture.SENT").putExtra("fixed", "sender").putExtra("status", 17)
            if (kind.startsWith("category")) fill.addCategory("fixture.ADDED")
            token.send(context, 42, fill)
            val received = requireNotNull(results.poll(12, TimeUnit.SECONDS)) { "No $kind delivery" }
            assertEquals(2, received.first)
            with(received.second) {
                if (cold) {
                    assertTrue(getInt("pid") > 0)
                    assertNotEquals(created.second.getInt("creatorPid"), getInt("pid"))
                    assertEquals(files.absolutePath, getString("directory"))
                }
                if (kind in listOf("activity", "implicitActivity", "alias", "recreate")) {
                    assertEquals(if (kind == "recreate") kind else "activity", getString("kind"))
                    assertEquals(if (kind == "alias") "$pkg.AliasEntry" else "$pkg.StateGuestActivity", getString("component"))
                    if (kind == "recreate") {
                        assertEquals("saved-$request", getString("created"))
                        assertEquals("saved-$request", getString("restored"))
                        assertEquals("create,start,restore,postCreate,resume", getString("lifecycle"))
                    } else {
                        assertEquals("create,start,postCreate,resume", getString("lifecycle"))
                    }
                } else if (kind == "implicitBackground") {
                    assertEquals("background", getString("kind"))
                    assertEquals("$pkg.WorkerGuestReceiver", getString("component"))
                    assertNotEquals(created.second.getInt("creatorPid"), getInt("pid"))
                    assertEquals(42, getInt("resultCode"))
                    assertEquals(engine.paths.dataDir(app.userId, pkg, app.instanceId).absolutePath, getString("directory"))
                    if (android.os.Build.VERSION.SDK_INT >= 28) assertEquals("$pkg:probeReceiver", getString("process"))
                } else if (kind in listOf("broadcast", "async", "implicitBroadcast") || kind.startsWith("category")) {
                    assertEquals(if (kind == "async") kind else "broadcast", getString("kind"))
                    assertEquals("$pkg.PendingGuestReceiver", getString("component"))
                    assertEquals(42, getInt("resultCode"))
                    if (kind.startsWith("category")) {
                        val expected = when {
                            immutable -> emptyList()
                            kind == "categoryDefault" -> listOf("fixture.EXISTING")
                            else -> listOf("fixture.ADDED")
                        }
                        assertEquals(expected, getStringArrayList("categories"))
                    }
                } else {
                    assertEquals("service", getString("kind"))
                    assertEquals("$pkg.PendingGuestService", getString("component"))
                }
                assertEquals("creator", getString("fixed"))
                assertEquals(if (immutable) -1 else 17, getInt("status"))
                val action = when {
                    kind == "alias" -> "fixture.ALIAS"
                    kind == "implicitBackground" -> "fixture.BACKGROUND"
                    kind.startsWith("implicit") -> "fixture.IMPLICIT"
                    immutable -> null
                    else -> "fixture.SENT"
                }
                assertEquals(action, getString("action"))
                assertEquals("text/plain", getString("type"))
                assertEquals("fixture://pending/$request", getString("data"))
                assertFalse(getBoolean("hostExtras"))
            }
        } finally {
            if (!retained) token.cancel()
        }
    }
}

/** Do not make the guest loader resolve a class from the instrumentation APK. */
internal fun ResultReceiver.asFrameworkReceiver(): ResultReceiver {
    val parcel = android.os.Parcel.obtain()
    return try {
        writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        ResultReceiver.CREATOR.createFromParcel(parcel)
    } finally { parcel.recycle() }
}
