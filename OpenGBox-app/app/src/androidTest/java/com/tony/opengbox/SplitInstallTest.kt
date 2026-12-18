package com.tony.opengbox

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.installer.InstallOutcome
import com.tony.opengbox.core.installer.IsolatedPackageInstaller
import java.io.File
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Only the disposable, no-code APKs created by tools/verify_split_installs.ps1. */
class SplitInstallTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = ContainerEngine.get(context)
    private val token = InstrumentationRegistry.getArguments().getString("splitTest").orEmpty()
    private val pkg = "com.tony.opengbox.testset.f$token"
    private val dir = File(context.cacheDir, "split-test-$token")
    private val installer by lazy {
        IsolatedPackageInstaller.initialize(context)
        IsolatedPackageInstaller.create(context.packageManager.packageInstaller, "fixture.store", 0)
    }
    private fun part(name: String) = File(dir, "$name.apk")
    private fun installed() = requireNotNull(engine.registry.find(pkg))
    private fun bytes(app: InstalledApp, name: String) = File(app.splits[app.splitNames.indexOf(name)]).readBytes()
    private fun bundle(app: InstalledApp) = (listOf(app.apkPath) + app.splits).map { File(it).readBytes().toList() }

    @Suppress("DEPRECATION")
    private fun withImported(test: (InstalledApp) -> Unit) {
        assumeTrue(token.matches(Regex("[a-f0-9]{32}")))
        require(engine.settings.currentUserId == 0)
        require(engine.registry.find(pkg) == null && !engine.paths.appDir(0, pkg).exists() &&
            !engine.paths.dataDir(0, pkg).exists())
        val info = context.packageManager.getApplicationInfo(pkg, 0)
        require(info.splitSourceDirs?.size == 1)
        val result = runBlocking { engine.installer.importFromHost(info.sourceDir, expectedPackage = pkg) }
        assertTrue(result.toString(), result is InstallOutcome.Success)
        val app = (result as InstallOutcome.Success).app
        try {
            assertEquals(pkg, app.packageName)
            assertEquals(listOf("maps"), app.splitNames)
            assertArrayEquals(part("maps").readBytes(), bytes(app, "maps"))
            assertEquals(1, app.signatures.size)
            assertNotEquals(info.sourceDir, app.apkPath)
            test(app)
            assertEquals(1, context.packageManager.getApplicationInfo(pkg, 0).splitSourceDirs!!.size)
        } finally {
            check(engine.registry.find(pkg)?.virtualUid == app.virtualUid)
            check(runBlocking { engine.installer.uninstall(pkg) })
        }
    }

    private fun change(
        files: List<String>, remove: List<String> = emptyList(), inherit: Boolean = true,
        expected: Int = PackageInstaller.STATUS_SUCCESS,
    ) {
        val mode = if (inherit) PackageInstaller.SessionParams.MODE_INHERIT_EXISTING
            else PackageInstaller.SessionParams.MODE_FULL_INSTALL
        val params = PackageInstaller.SessionParams(mode).apply { setAppPackageName(pkg) }
        val id = installer.createSession(params)
        val action = "fixture.install." + UUID.randomUUID()
        val results = LinkedBlockingQueue<Intent>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) { results.offer(intent) }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val reply = PendingIntent.getBroadcast(context, id, Intent(action).setPackage(context.packageName), flags)
        try {
            installer.openSession(id).use { session ->
                files.forEachIndexed { i, file ->
                    val input = part(file)
                    session.openWrite("renamed-$i.apk", 0, input.length()).use { output ->
                        input.inputStream().use { it.copyTo(output) }
                        session.fsync(output)
                    }
                }
                remove.forEach { session.removeSplit(it) }
            }
            // A new handle must observe both the bytes and the removal list.
            installer.openSession(id).use { it.commit(reply.intentSender) }
            val delivered = requireNotNull(results.poll(20, TimeUnit.SECONDS)) { "Missing install result for $id" }
            assertEquals(id, delivered.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))
            assertEquals(pkg, delivered.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME))
            assertEquals(delivered.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
                expected, delivered.getIntExtra(PackageInstaller.EXTRA_STATUS, -1))
            assertNull(installer.getSessionInfo(id))
        } finally {
            if (installer.getSessionInfo(id) != null) runCatching { installer.abandonSession(id) }
            reply.cancel()
            context.unregisterReceiver(receiver)
        }
    }

    @Test fun importAddReplaceAndRemoveModulesWithoutReplacingTheBase() = withImported { app ->
        val base = File(app.apkPath).readBytes()
        val marker = File(engine.paths.dataDir(0, pkg), "marker")
        marker.parentFile!!.mkdirs()
        marker.writeText("preserve")
        val live = engine.gmsPackageState()
        change(listOf("camera", "texts"))
        val expanded = installed()
        assertEquals(expanded, live.installed(pkg))
        assertEquals(setOf("maps", "camera", "config.texts"), expanded.splitNames.toSet())
        change(listOf("maps2"))
        assertArrayEquals(part("maps2").readBytes(), bytes(installed(), "maps"))
        change(emptyList(), listOf("maps", "config.texts"))
        val reduced = installed()
        assertEquals(listOf("camera"), reduced.splitNames)
        assertArrayEquals(part("camera").readBytes(), bytes(reduced, "camera"))
        assertArrayEquals(base, File(reduced.apkPath).readBytes())
        assertEquals(app.virtualUid, reduced.virtualUid)
        assertEquals(app.slot, reduced.slot)
        assertEquals("preserve", marker.readText())
        assertTrue(reduced.installedAt > expanded.installedAt)
        assertFalse(expanded.splits.drop(1).any { File(it).exists() })
    }

    @Test fun rejectIncompatibleUpdatesWithoutChangingAnyPublishedFile() = withImported {
        change(listOf("texts"))
        val before = installed()
        val bytes = bundle(before)
        change(emptyList(), listOf("maps"), expected = PackageInstaller.STATUS_FAILURE_INVALID)
        change(listOf("maps2"), listOf("maps"), expected = PackageInstaller.STATUS_FAILURE_INVALID)
        change(listOf("newversion"), expected = PackageInstaller.STATUS_FAILURE_INVALID)
        change(listOf("wrong"), expected = PackageInstaller.STATUS_FAILURE_INVALID)
        change(listOf("wrongbase"), inherit = false, expected = PackageInstaller.STATUS_FAILURE_CONFLICT)
        assertEquals(before, installed())
        assertEquals(bytes, bundle(installed()))
    }
}
