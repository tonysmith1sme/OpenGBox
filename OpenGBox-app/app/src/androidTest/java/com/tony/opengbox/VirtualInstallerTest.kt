package com.tony.opengbox

import android.content.pm.PackageInstaller
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.installer.IsolatedPackageInstaller
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VirtualInstallerTest {
    @Test fun reinstallsSelectedGuestFromItsOwnFilesWithoutLosingData() {
        val pkg = InstrumentationRegistry.getArguments().getString("reinstallPackage") ?: return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = com.tony.opengbox.core.ContainerEngine.get(context)
        val original = requireNotNull(engine.registry.find(pkg))
        val data = engine.paths.dataDir(original.userId, pkg, original.instanceId)
        val sentinel = java.io.File(data, "files/install-regression-sentinel").apply {
            parentFile!!.mkdirs(); writeText("preserve")
        }
        try {
            val result = kotlinx.coroutines.runBlocking {
                engine.installer.installSession(java.io.File(original.apkPath), original.splits.map { java.io.File(it) })
            }
            assertTrue(result.toString(), result is com.tony.opengbox.core.installer.InstallOutcome.Success)
            val restored = requireNotNull(engine.registry.find(pkg))
            assertTrue(java.io.File(restored.apkPath).isFile)
            assertEquals(original.splits.size, restored.splits.size)
            assertTrue(restored.splits.all { java.io.File(it).isFile })
            assertEquals(restored.splits.size, restored.splitNames.size)
            assertEquals(original.virtualUid, restored.virtualUid)
            assertEquals(original.slot, restored.slot)
            assertEquals("preserve", sentinel.readText())
        } finally { sentinel.delete() }
    }
    @Test fun repairsSelectedGuestSplits() {
        val args = InstrumentationRegistry.getArguments()
        val pkg = args.getString("repairPackage") ?: return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = com.tony.opengbox.core.ContainerEngine.get(context)
        val app = requireNotNull(engine.registry.find(pkg))
        val splits = requireNotNull(args.getString("repairSplits")).split(",").map { java.io.File(context.cacheDir, it) }
        val stagedBase = java.io.File(context.cacheDir, "repair-base.apk")
        java.io.File(app.apkPath).copyTo(stagedBase, overwrite = true)
        val result = kotlinx.coroutines.runBlocking { engine.installer.installSession(stagedBase, splits) }
        assertTrue(result.toString(), result is com.tony.opengbox.core.installer.InstallOutcome.Success)
        assertEquals(splits.size, engine.registry.find(pkg)!!.splits.size)
    }
    @Test fun onlyAnUnlockedInterruptedSessionIsReconciled() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IsolatedPackageInstaller.initialize(context)
        val engine = com.tony.opengbox.core.ContainerEngine.get(context)
        val probe = requireNotNull(engine.registry.find("com.tony.opengbox.probe"))
        val virtual = IsolatedPackageInstaller.create(context.packageManager.packageInstaller, "fixture.recovery", 0)
        for (committed in listOf(false, true)) {
            val id = virtual.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
            val folder = java.io.File(context.filesDir, "container/install-sessions/$id")
            val record = java.io.File(folder, "session.json")
            val payload = java.io.File(folder, "payload").apply { writeText("test") }
            try {
                val meta = org.json.JSONObject(record.readText())
                    .put("state", "sealed").put("package", probe.packageName)
                    .put("targetInstance", probe.instanceId)
                    .put("targetStamp", if (committed) probe.installedAt else probe.installedAt - 1)
                record.writeText(meta.toString())
                java.io.RandomAccessFile(java.io.File(folder, "session.json.lock"), "rw").use { lock ->
                    lock.channel.lock().use {
                        val busy = requireNotNull(virtual.getSessionInfo(id))
                        assertTrue(busy.isSealed)
                        assertTrue(busy.isActive)
                        try { virtual.abandonSession(id); fail("Live commit abandoned") }
                        catch (_: IllegalStateException) {}
                        assertTrue(payload.isFile)
                    }
                }
                assertNull(virtual.getSessionInfo(id))
                assertTrue(virtual.mySessions.none { it.sessionId == id })
                val finished = org.json.JSONObject(record.readText())
                assertEquals(if (committed) "installed" else "failed", finished.getString("state"))
                assertEquals(if (committed) PackageInstaller.STATUS_SUCCESS else PackageInstaller.STATUS_FAILURE_ABORTED,
                    finished.getInt("status"))
                assertFalse(payload.exists())
                assertEquals(probe, engine.registry.find(probe.packageName))
            } finally { virtual.abandonSession(id) }
        }
    }

    @Test fun interruptedPayloadCannotBeCommittedOrResumedFromUnknownBytes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IsolatedPackageInstaller.initialize(context)
        val virtual = IsolatedPackageInstaller.create(context.packageManager.packageInstaller, "fixture.streams", 0)
        val id = virtual.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        val sender = android.app.PendingIntent.getBroadcast(context, id,
            android.content.Intent("fixture.INTERRUPTED").setPackage(context.packageName),
            android.app.PendingIntent.FLAG_IMMUTABLE)
        val folder = java.io.File(context.filesDir, "container/install-sessions/$id")
        try {
            val record = java.io.File(folder, "session.json")
            java.io.File(folder, "payload").writeText("unfinished")
            record.writeText(org.json.JSONObject(record.readText())
                .put("incomplete", org.json.JSONObject().put("payload", true)).toString())
            virtual.openSession(id).use { session ->
                try { session.commit(sender.intentSender); fail("Interrupted file was accepted") }
                catch (_: IllegalStateException) {}
                try { session.openWrite("payload", 2, -1).close(); fail("Interrupted file resumed") }
                catch (_: IllegalStateException) {}
                session.openWrite("payload", 0, -1).use { first ->
                    session.openWrite("second", 0, -1).use { second ->
                        first.write(1)
                        second.write(2)
                        session.fsync(second)
                    }
                    try { session.openWrite("payload", 0, -1).close(); fail("Duplicate writer opened") }
                    catch (_: IllegalStateException) {}
                }
                assertEquals(setOf("payload", "second"), session.names.toSet())
                assertArrayEquals(byteArrayOf(1), session.openRead("payload").use { it.readBytes() })
                session.openWrite("payload", 1, -1).use { it.write(3) }
                assertArrayEquals(byteArrayOf(1, 3), session.openRead("payload").use { it.readBytes() })
            }
        } finally {
            sender.cancel()
            virtual.abandonSession(id)
        }
    }

    @Test fun rejectsOpenWritersAndSealsBeforeAsyncCommit() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IsolatedPackageInstaller.initialize(context)
        val virtual = IsolatedPackageInstaller.create(context.packageManager.packageInstaller)
        val id = virtual.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        val pending = android.app.PendingIntent.getBroadcast(context, id,
            android.content.Intent("com.tony.opengbox.TEST_INSTALL").setPackage(context.packageName),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_MUTABLE)
        fun rejected(action: () -> Unit) {
            var denied = false
            try { action() } catch (expected: Exception) { denied = true }
            assertTrue("Operation must be rejected", denied)
        }
        try {
            virtual.openSession(id).use { session ->
                session.openWrite("arbitrary-name", 0, -1).use { output ->
                    rejected { session.commit(pending.intentSender) }
                    assertFalse(virtual.getSessionInfo(id)!!.isSealed)
                    session.setStagingProgress(0.5f)
                    assertEquals(0.4f, virtual.getSessionInfo(id)!!.progress, 0.001f)
                    output.write(byteArrayOf(1, 2, 3))
                    session.fsync(output)
                }
                // Invalid payload deliberately exercises terminal failure without
                // installing or modifying any guest package.
                pending.cancel() // Terminal state must survive result delivery failure.
                session.commit(pending.intentSender)
                // A very fast failure may already have removed the sealed session.
                virtual.getSessionInfo(id)?.let { assertTrue(it.isSealed) }
                rejected { session.openWrite("late", 0, -1).close() }
                rejected { session.commit(pending.intentSender) }
            }
            val metadata = java.io.File(context.filesDir, "container/install-sessions/$id/session.json")
            val deadline = android.os.SystemClock.elapsedRealtime() + 5000
            while (org.json.JSONObject(metadata.readText()).optString("state") == "sealed" &&
                android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(20)
            val terminal = org.json.JSONObject(metadata.readText())
            assertEquals("failed", terminal.getString("state"))
            assertEquals(PackageInstaller.STATUS_FAILURE_INVALID, terminal.getInt("status"))
            assertEquals(-2, terminal.getInt("legacyStatus"))
            assertNull(virtual.getSessionInfo(id))
            assertTrue(virtual.mySessions.none { it.sessionId == id })
            assertTrue(virtual.allSessions.none { it.sessionId == id })
            try { virtual.openSession(id).close(); fail("Terminal session reopened") }
            catch (expected: IllegalStateException) {}
        } finally {
            pending.cancel()
            virtual.abandonSession(id)
        }
    }
    @Test fun abandoningAnOpenWriterDoesNotRestoreTheSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IsolatedPackageInstaller.initialize(context)
        val virtual = IsolatedPackageInstaller.create(context.packageManager.packageInstaller)
        val id = virtual.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        virtual.openSession(id).use { session ->
            val output = session.openWrite("payload", 0, -1)
            session.abandon()
            runCatching { output.close() }
            assertNull(virtual.getSessionInfo(id))
            assertFalse(java.io.File(context.filesDir, "container/install-sessions/$id").exists())
        }
    }
    @Test fun sessionViewsRespectInstallerAndVirtualUser() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IsolatedPackageInstaller.initialize(context)
        val host = context.packageManager.packageInstaller
        val owner = IsolatedPackageInstaller.create(host, "fixture.owner", 0)
        val peer = IsolatedPackageInstaller.create(host, "fixture.peer", 0)
        val otherUser = IsolatedPackageInstaller.create(host, "fixture.owner", 1)
        val copy = IsolatedPackageInstaller.create(host, "fixture.owner", 0, 2)
        val id = owner.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName("fixture.target")
            setSize(1234567L)
        })
        try {
            val info = requireNotNull(owner.getSessionInfo(id))
            assertEquals("fixture.owner", info.installerPackageName)
            assertEquals("fixture.target", info.appPackageName)
            assertEquals(1234567L, info.size)
            assertNull(copy.getSessionInfo(id))
            assertTrue(copy.allSessions.none { it.sessionId == id })
            assertTrue(copy.mySessions.none { it.sessionId == id })
            assertTrue(owner.mySessions.any { it.sessionId == id })
            assertTrue(peer.mySessions.none { it.sessionId == id })
            assertNotNull(peer.getSessionInfo(id))
            assertNull(otherUser.getSessionInfo(id))
            assertTrue(otherUser.allSessions.none { it.sessionId == id })
            for (unauthorized in listOf(peer, otherUser, copy)) {
                var denied = false
                try { unauthorized.openSession(id).close() } catch (expected: Exception) { denied = true }
                assertTrue("Non-owner must not open session", denied)
                denied = false
                try { unauthorized.abandonSession(id) } catch (expected: Exception) { denied = true }
                assertTrue("Non-owner must not abandon session", denied)
            }
        } finally { owner.abandonSession(id) }
    }
    @Test fun callbacksFollowCreationAndAbandonWithinVirtualUser() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IsolatedPackageInstaller.initialize(context)
        val host = context.packageManager.packageInstaller
        val owner = IsolatedPackageInstaller.create(host, "fixture.callbacks", 0)
        val other = IsolatedPackageInstaller.create(host, "fixture.callbacks", 1)
        val copy = IsolatedPackageInstaller.create(host, "fixture.callbacks", 0, 2)
        val events = java.util.concurrent.LinkedBlockingQueue<String>()
        val foreign = java.util.concurrent.LinkedBlockingQueue<String>()
        fun listener(queue: java.util.concurrent.LinkedBlockingQueue<String>) = object : PackageInstaller.SessionCallback() {
            override fun onCreated(id: Int) { queue.add("created:$id") }
            override fun onFinished(id: Int, success: Boolean) { queue.add("finished:$id:$success") }
            override fun onBadgingChanged(id: Int) {}
            override fun onActiveChanged(id: Int, active: Boolean) {}
            override fun onProgressChanged(id: Int, progress: Float) {}
        }
        val local = listener(events)
        val remote = listener(foreign)
        val sibling = listener(foreign)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        owner.registerSessionCallback(local, handler)
        other.registerSessionCallback(remote, handler)
        copy.registerSessionCallback(sibling, handler)
        try {
            val id = owner.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
            try {
                assertEquals("created:$id", events.poll(3, java.util.concurrent.TimeUnit.SECONDS))
            } finally { owner.abandonSession(id) }
            assertEquals("finished:$id:false", events.poll(3, java.util.concurrent.TimeUnit.SECONDS))
            assertNull(foreign.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS))
        } finally {
            owner.unregisterSessionCallback(local)
            other.unregisterSessionCallback(remote)
            copy.unregisterSessionCallback(sibling)
        }
    }
    @Test fun abandonedIdsAreNotReusedByAnotherFacade() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IsolatedPackageInstaller.initialize(context)
        val host = context.packageManager.packageInstaller
        val first = IsolatedPackageInstaller.create(host)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val oldId = first.createSession(params)
        val oldHandle = first.openSession(oldId)
        first.abandonSession(oldId)
        val second = IsolatedPackageInstaller.create(host)
        val newId = second.createSession(params)
        try {
            assertTrue(newId > oldId)
            oldHandle.close()
            assertNotNull(second.getSessionInfo(newId))
            assertFalse(second.getSessionInfo(newId)!!.isActive)
        } finally { second.abandonSession(newId) }
    }
    @Test fun createsAndAbandonsOnlyPrivateSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IsolatedPackageInstaller.initialize(context)
        val host = context.packageManager.packageInstaller
        val before = host.mySessions.map { it.sessionId }.toSet()
        val virtual = IsolatedPackageInstaller.create(host)
        assertNotSame("Host cached installer must remain separate", host, virtual)
        val another = IsolatedPackageInstaller.create(host)
        assertNotSame(virtual, another)
        assertSame(host, context.packageManager.packageInstaller)
        assertEquals(before, host.mySessions.map { it.sessionId }.toSet())
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName("fixture.example.invalid")
        val id = virtual.createSession(params)
        try {
            assertEquals("fixture.example.invalid", virtual.getSessionInfo(id)?.appPackageName)
            assertFalse(virtual.getSessionInfo(id)!!.isActive)
            virtual.openSession(id).use { session ->
                assertTrue(virtual.getSessionInfo(id)!!.isActive)
                val second = virtual.openSession(id)
                second.close()
                second.close()
                assertTrue(virtual.getSessionInfo(id)!!.isActive)
                assertTrue(session.names.isEmpty())
                for (name in listOf("session.json", "session.json.bak", "session.json.new")) {
                    var denied = false
                    try { session.openWrite(name, 0, 1).close() }
                    catch (expected: Exception) { denied = true }
                    assertTrue("Metadata write must be denied: $name", denied)
                    denied = false
                    try { session.openRead(name).close() }
                    catch (expected: Exception) { denied = true }
                    assertTrue("Metadata read must be denied: $name", denied)
                }
                assertTrue(session.names.none { it.startsWith("session.json") })
                val payload = ByteArray(32768) { (it % 251).toByte() }
                session.openWrite("base.apk", 0, payload.size.toLong()).use { output ->
                    output.write(payload)
                    session.fsync(output)
                }
                session.openRead("base.apk").use { input ->
                    assertArrayEquals(payload, input.readBytes())
                }
                // Opening/closing a real public Session exercises the hidden
                // transport without creating an OS install session.
            }
            assertFalse(virtual.getSessionInfo(id)!!.isActive)
            assertTrue(java.io.File(context.filesDir, "container/install-sessions/$id/session.json").isFile)
        } finally { virtual.abandonSession(id) }
        assertNull(virtual.getSessionInfo(id))
    }
}
