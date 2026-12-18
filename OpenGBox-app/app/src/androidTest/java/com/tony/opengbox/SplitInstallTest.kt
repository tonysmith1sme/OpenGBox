package com.tony.opengbox

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.systemservice.ContainerIntentDispatcher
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

    @Suppress("DEPRECATION")
    @Test fun featureComponentsAreRefreshedInTheSamePackageManager() = withImported { app ->
        val live = engine.gmsPackageState()
        val pm: PackageManager = GuestPackageManager(context.packageManager, live.forCaller(app))
        val external = GuestPackageManager(context.packageManager, live)
        val dispatcher = ContainerIntentDispatcher(context, { engine.services })
        fun name(entry: String) = ComponentName(pkg, "$pkg.$entry")
        fun matches() = pm.queryIntentActivities(Intent("fixture.MAPS").setPackage(pkg),
            PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.name }
        fun absent(entry: String) {
            try {
                pm.getActivityInfo(name(entry), 0)
                fail("Unexpected activity $entry")
            } catch (_: PackageManager.NameNotFoundException) { }
        }
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or
            PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
        val framework = context.packageManager.getPackageInfo(pkg, flags)
        val cluster = requireNotNull(context.packageManager.getPackageArchiveInfo(File(app.apkPath).parent!!, flags))
        assertEquals(framework.activities.orEmpty().map { it.name }.toSet(), cluster.activities.orEmpty().map { it.name }.toSet())
        val info = pm.getPackageInfo(pkg, flags)
        assertEquals(framework.activities.orEmpty().map { it.name }.toSet(), info.activities.orEmpty().map { it.name }.toSet())
        assertEquals(setOf("maps"), info.splitNames.orEmpty().toSet())
        assertEquals("maps", pm.getActivityInfo(name("MapsEntry"), 0).splitName)
        val entry = pm.queryIntentActivities(Intent("fixture.MAPS").setPackage(pkg), 0).single()
        fun unqualifiedMaps() = pm.queryIntentActivities(Intent("fixture.MAPS"), 0)
            .filter { it.activityInfo.packageName == pkg }.map { it.activityInfo.name }
        assertEquals(listOf("$pkg.MapsEntry"), unqualifiedMaps())
        assertEquals(android.R.string.ok, entry.labelRes)
        assertEquals(android.R.drawable.ic_menu_mapmode, entry.icon)
        assertNull(entry.nonLocalizedLabel)
        assertEquals(ContainerIntentDispatcher.Kind.ACTIVITY, dispatcher.kindOf(app, ".MapsEntry"))
        assertEquals(ContainerIntentDispatcher.Kind.SERVICE, dispatcher.kindOf(app, ".MapsService"))
        assertEquals(ContainerIntentDispatcher.Kind.RECEIVER, dispatcher.kindOf(app, ".MapsReceiver"))
        assertEquals("$pkg:maps", pm.getServiceInfo(name("MapsService"), 0).processName)
        assertEquals("$pkg:maps", pm.getReceiverInfo(name("MapsReceiver"), 0).processName)
        assertEquals("$pkg.maps", pm.getProviderInfo(name("MapsProvider"), 0).authority)
        val authority = "$pkg.maps"
        val provider = requireNotNull(pm.resolveContentProvider(authority, 0))
        assertEquals("$pkg.MapsProvider", provider.name)
        provider.name = "caller-mutated"
        assertEquals("$pkg.MapsProvider", pm.resolveContentProvider(authority, 0)?.name)
        assertNull(external.resolveContentProvider(authority, 0))
        assertNull(pm.resolveContentProvider("$pkg.camera", 0))
        val request = Intent("fixture.PROVIDER").setPackage(pkg)
        val unscoped = Intent("fixture.PROVIDER")
        val query = pm.queryIntentContentProviders(request, PackageManager.GET_RESOLVED_FILTER).single()
        assertEquals("Fixture MapsEntry", query.nonLocalizedLabel)
        assertEquals(17, query.priority)
        assertTrue(query.isDefault)
        assertTrue(query.filter.hasAction("fixture.PROVIDER"))
        assertEquals(authority, query.providerInfo.authority)
        query.providerInfo.name = "caller-mutated"
        query.filter.addAction("caller-mutated")
        val again = pm.queryIntentContentProviders(request, PackageManager.GET_RESOLVED_FILTER).single()
        assertEquals("$pkg.MapsProvider", again.providerInfo.name)
        assertFalse(again.filter.hasAction("caller-mutated"))
        assertEquals("$pkg.MapsProvider", pm.queryIntentContentProviders(unscoped, 0).single().providerInfo.name)
        assertNull(unscoped.`package`)
        assertTrue(external.queryIntentContentProviders(request, 0).isEmpty())
        assertTrue(external.queryIntentContentProviders(unscoped, 0).none { it.providerInfo.packageName == pkg })
        val uid = pm.getApplicationInfo(pkg, 0).uid
        val process = "$pkg:maps"
        assertEquals(authority, pm.queryContentProviders(process, uid, 0).single().authority)
        assertTrue(pm.queryContentProviders(process, uid + 1, 0).isEmpty())
        assertTrue(external.queryContentProviders(process, uid, 0).isEmpty())
        assertEquals(listOf(authority), pm.queryContentProviders(null, 0, 0)
            .filter { it.packageName == pkg }.map { it.authority })
        if (Build.VERSION.SDK_INT >= 33) {
            assertEquals(authority, pm.queryContentProviders(process, uid, PackageManager.ComponentInfoFlags.of(0)).single().authority)
            assertEquals(authority, pm.queryIntentContentProviders(request, PackageManager.ResolveInfoFlags.of(0))
                .single().providerInfo.authority)
        }
        assertEquals(listOf("$pkg.MapsEntry"), matches())
        val service = Intent("fixture.SERVICE").setPackage(pkg)
        assertEquals("$pkg.MapsService", pm.queryIntentServices(service, 0).single().serviceInfo.name)
        assertEquals(name("MapsService"), engine.services.resolveForDispatch(service, pkg))
        assertNull(engine.services.resolveForDispatch(Intent("fixture.OTHER").setPackage(pkg), pkg))
        assertNull(engine.services.resolveForDispatch(service, context.packageName))
        assertTrue(external.queryIntentServices(service, 0).isEmpty())
        val receiver = Intent("fixture.RECEIVER").setPackage(pkg)
        assertEquals("$pkg.MapsReceiver", pm.queryBroadcastReceivers(receiver, 0).single().activityInfo.name)
        assertTrue(external.queryBroadcastReceivers(receiver, 0).isEmpty())
        absent("CameraEntry")
        val stray = File(File(app.apkPath).parentFile, "unregistered-$token.apk")
        check(!stray.exists())
        try {
            part("camera").copyTo(stray)
            val newView: PackageManager = GuestPackageManager(context.packageManager, live.forCaller(app))
            assertTrue(newView.getPackageInfo(pkg, flags).activities.orEmpty().none {
                it.name == "$pkg.CameraEntry"
            })
            assertTrue(pm.queryIntentActivities(Intent().setComponent(name("CameraEntry")), 0).isEmpty())
        } finally {
            check(stray.delete())
        }
        change(listOf("camera", "texts"))
        assertEquals("camera", pm.getActivityInfo(name("CameraEntry"), 0).splitName)
        val expanded = pm.getPackageInfo(pkg, flags)
        assertEquals(app.installedAt, expanded.firstInstallTime)
        assertEquals(installed().installedAt, expanded.lastUpdateTime)
        assertTrue(expanded.lastUpdateTime > expanded.firstInstallTime)
        assertEquals(app.installationId, installed().installationId)
        assertEquals("$pkg.CameraProvider", pm.resolveContentProvider("$pkg.camera", 0)?.name)
        assertArrayEquals(expanded.applicationInfo!!.splitNames, expanded.splitNames)
        assertArrayEquals(installed().splits.toTypedArray(), expanded.applicationInfo!!.splitSourceDirs)
        change(listOf("maps2"))
        absent("MapsEntry")
        assertEquals("maps", pm.getActivityInfo(name("ReplacementEntry"), 0).splitName)
        assertEquals(listOf("$pkg.ReplacementEntry"), matches())
        assertEquals(listOf("$pkg.ReplacementEntry"), unqualifiedMaps())
        assertEquals("Fixture ReplacementEntry", pm.queryIntentContentProviders(request, 0).single().nonLocalizedLabel)
        change(emptyList(), listOf("maps", "config.texts"))
        absent("ReplacementEntry")
        assertEquals(ContainerIntentDispatcher.Kind.UNKNOWN, dispatcher.kindOf(installed(), ".MapsEntry"))
        assertEquals(ContainerIntentDispatcher.Kind.UNKNOWN, dispatcher.kindOf(installed(), ".MapsService"))
        assertTrue(matches().isEmpty())
        assertTrue(unqualifiedMaps().isEmpty())
        assertTrue(pm.queryIntentServices(service, 0).isEmpty())
        assertNull(engine.services.resolveForDispatch(service, pkg))
        assertTrue(pm.queryBroadcastReceivers(receiver, 0).isEmpty())
        val after = pm.getPackageInfo(pkg, flags)
        assertEquals(setOf("camera"), after.splitNames.orEmpty().toSet())
        assertEquals(listOf("$pkg.CameraProvider"), after.providers.orEmpty().map { it.name })
        assertNull(pm.resolveContentProvider(authority, 0))
        assertTrue(pm.queryIntentContentProviders(request, 0).isEmpty())
        assertTrue(pm.queryIntentContentProviders(unscoped, 0).none { it.providerInfo.packageName == pkg })
        assertTrue(pm.queryContentProviders(process, uid, 0).isEmpty())
        assertEquals(listOf("$pkg.camera"), pm.queryContentProviders(null, 0, 0)
            .filter { it.packageName == pkg }.map { it.authority })
        if (Build.VERSION.SDK_INT >= 33) {
            val typed = PackageManager.ComponentInfoFlags.of(0L)
            assertNull(pm.resolveContentProvider(authority, typed))
            assertEquals("$pkg.CameraProvider", pm.resolveContentProvider("$pkg.camera", typed)?.name)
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
