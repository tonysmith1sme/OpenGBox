package com.tony.opengbox

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.gms.compat.GmsPackageState
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class GuestManifestQueryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = ContainerEngine.get(context)
    private val pkg = "com.tony.opengbox.probe"
    private val app = requireNotNull(engine.registry.find(pkg))
    private val state = GmsPackageState(listOf(app), engine.gmsProfile()).forCaller(app)
    private val scratch = File(context.cacheDir, "filters-" + UUID.randomUUID())
    private val pm: PackageManager = GuestPackageManager(context.packageManager, state, app.virtualUid, scratch)
    private fun target() = Intent("fixture.IMPLICIT").setPackage(pkg)
        .setDataAndType(Uri.parse("fixture://pending/42"), "text/plain")

    @After fun cleanup() { scratch.deleteRecursively() }

    @Test fun serviceDispatchMatchesTheEntireDeclaredFilterAndCaller() {
        val expected = ComponentName(pkg, "$pkg.PendingGuestService")
        val host = engine.services
        assertEquals(expected, host.resolveForDispatch(target(), pkg))
        assertEquals(expected, host.resolveForDispatch(Intent().setComponent(expected), pkg))
        assertNull(host.resolveForDispatch(target().setDataAndType(target().data, "image/png"), pkg))
        assertNull(host.resolveForDispatch(target().addCategory("invalid.CATEGORY"), pkg))
        assertNull(host.resolveForDispatch(target().setAction("fixture.PendingGuestService"), pkg))
        assertNull(host.resolveForDispatch(target().setAction("fixture.implicit"), pkg))
        assertNull(host.resolveForDispatch(target(), context.packageName))
        assertNull(host.resolveForDispatch(Intent().setComponent(expected), context.packageName))
        assertNull(host.resolveForDispatch(Intent().setComponent(ComponentName(pkg, "$pkg.NotDeclared")), pkg))
    }

    @Test fun callerCannotMutateCachedComponentsOrApplicationMetadata() {
        val component = ComponentName(pkg, "$pkg.StateGuestActivity")
        val flags = PackageManager.GET_META_DATA
        val first = pm.getActivityInfo(component, flags)
        first.name = "broken"
        first.enabled = false
        first.applicationInfo.metaData.putBoolean("mutation", true)
        first.applicationInfo.sourceDir = "/broken"
        val second = pm.getActivityInfo(component, flags)
        assertEquals(component.className, second.name)
        assertTrue(second.enabled)
        assertEquals(app.apkPath, second.applicationInfo.sourceDir)
        assertFalse(second.applicationInfo.metaData.containsKey("mutation"))
        val service = ComponentName(pkg, "$pkg.PendingGuestService")
        pm.getServiceInfo(service, flags).exported = true
        assertFalse(pm.getServiceInfo(service, flags).exported)
    }

    @Test fun launchResolvesInfoThenLauncherAndKeepsLeanbackSeparate() {
        val info = ComponentName(pkg, "$pkg.LaunchProbeActivity")
        val tv = ComponentName(pkg, "$pkg.TvEntry")
        val launch = requireNotNull(pm.getLaunchIntentForPackage(pkg))
        assertEquals(info, launch.component)
        assertTrue(launch.hasCategory(Intent.CATEGORY_INFO))
        assertEquals(Intent.ACTION_MAIN, launch.action)
        assertEquals(pkg, launch.`package`)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, launch.flags)
        val leanback = requireNotNull(pm.getLeanbackLaunchIntentForPackage(pkg))
        assertEquals(tv, leanback.component)
        assertTrue(leanback.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
        val disabled = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        pm.setComponentEnabledSetting(tv, disabled, 0)
        assertNull(pm.getLeanbackLaunchIntentForPackage(pkg))
        pm.setComponentEnabledSetting(info, disabled, 0)
        val fallback = requireNotNull(pm.getLaunchIntentForPackage(pkg))
        assertTrue(fallback.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals("$pkg.ComposeProbeActivity", fallback.component?.className)
        pm.setComponentEnabledSetting(fallback.component!!, disabled, 0)
        val last = requireNotNull(pm.getLaunchIntentForPackage(pkg))
        assertEquals("$pkg.ProbeGuestActivity", last.component?.className)
        pm.setComponentEnabledSetting(last.component!!, disabled, 0)
        assertNull(pm.getLaunchIntentForPackage(pkg))
    }

    @Test fun unscopedQueriesIncludeOnlyVisibleComponentsAndDoNotChangeTheInput() {
        val request = target().setPackage(null)
        val defaults = PackageManager.MATCH_DEFAULT_ONLY
        val page = ComponentName(pkg, "$pkg.StateGuestActivity")
        assertEquals(page, (pm as GuestPackageManager).uniqueLocalActivity(request))
        assertEquals(page.className, pm.resolveActivity(request, defaults)?.activityInfo?.name)
        assertEquals("$pkg.PendingGuestService", pm.resolveService(request, 0)?.serviceInfo?.name)
        assertEquals("$pkg.PendingGuestReceiver", pm.queryBroadcastReceivers(request, 0).single().activityInfo.name)
        assertEquals(1, pm.queryIntentServices(request, 0).size)
        assertTrue(pm.queryIntentServices(request, defaults).single().isDefault)
        val background = Intent(request).setAction("fixture.BACKGROUND")
        assertEquals("$pkg.WorkerGuestReceiver", pm.queryBroadcastReceivers(background, 0).single().activityInfo.name)
        assertTrue(pm.queryBroadcastReceivers(background, defaults).isEmpty())
        assertNull(request.component)
        assertNull(request.`package`)
        val selector = Intent("fixture.OTHER").apply { this.selector = request }
        assertEquals(page.className, pm.queryIntentActivities(selector, defaults).single().activityInfo.name)
        assertTrue(pm.queryIntentActivities(request, PackageManager.MATCH_SYSTEM_ONLY).isEmpty())
        assertTrue(pm.queryIntentActivities(target(), PackageManager.MATCH_SYSTEM_ONLY).isEmpty())
        val foreign = GuestPackageManager(context.packageManager, state.copy(callerPackage = "fixture.other"))
        assertTrue(foreign.queryIntentActivities(request, 0).isEmpty())
        assertTrue(foreign.queryIntentServices(request, 0).isEmpty())
        assertTrue(foreign.queryBroadcastReceivers(request, 0).isEmpty())
        assertNull(foreign.uniqueLocalActivity(request))
        pm.setComponentEnabledSetting(page, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0)
        assertTrue(pm.queryIntentActivities(request, defaults).isEmpty())
        assertNull(pm.uniqueLocalActivity(request))
    }

    @Test fun deviceDefaultsRemainInControlAndEachGuestPackageAppearsOnce() {
        val caller = app.copy(instanceId = 2)
        val both = GmsPackageState(listOf(app, caller), engine.gmsProfile()).forCaller(caller)
        val view = GuestPackageManager(context.packageManager, both)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val expected = context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
        val actual = view.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
        assertNotNull(expected)
        assertEquals(expected!!.activityInfo.name, actual?.activityInfo?.name)
        assertNull(view.uniqueLocalActivity(home))
        val all = view.queryIntentActivities(launcher, 0)
        val own = all.filter { it.activityInfo.packageName == pkg }.map { it.activityInfo.name }
        assertEquals(own.toSet(), view.queryIntentActivities(launcher.setPackage(pkg), 0)
            .map { it.activityInfo.name }.toSet())
        assertTrue(own.isNotEmpty())
        assertEquals(own.size, own.distinct().size)
        assertTrue(all.any { it.activityInfo.packageName != pkg })
    }

    @Test fun packageFiltersResolveEachKindWithNoSystemInstall() {
        val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER
        val resolved = pm.queryIntentActivities(target(), flags).single()
        assertEquals("$pkg.StateGuestActivity", resolved.activityInfo.name)
        assertEquals(3, resolved.priority)
        assertTrue(resolved.isDefault)
        assertTrue(resolved.filter.hasDataType("text/plain"))
        resolved.filter.addAction("fixture.UNRELATED")
        assertNull(pm.resolveActivity(target().setAction("fixture.UNRELATED"), 0))
        assertEquals("$pkg.PendingGuestReceiver", pm.queryBroadcastReceivers(target(), 0).single().activityInfo.name)
        assertEquals("$pkg.PendingGuestService", pm.resolveService(target(), 0)?.serviceInfo?.name)
        val alias = pm.resolveActivity(target().setAction("fixture.ALIAS"), flags)
        assertEquals("$pkg.AliasEntry", alias?.activityInfo?.name)
        assertEquals("$pkg.StateGuestActivity", alias?.activityInfo?.targetActivity)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val typed = PackageManager.ResolveInfoFlags.of(flags.toLong())
            assertEquals(resolved.activityInfo.name, pm.resolveActivity(target(), typed)?.activityInfo?.name)
            assertEquals(1, pm.queryIntentActivities(target(), typed).size)
            assertEquals(1, pm.queryBroadcastReceivers(target(), typed).size)
            assertEquals(1, pm.queryIntentServices(target(), typed).size)
            assertEquals("$pkg.PendingGuestService", pm.resolveService(target(), typed)?.serviceInfo?.name)
        }
    }

    @Test fun rejectMismatchedTypesAuthoritiesCategoriesAndForeignPrivateComponents() {
        for (invalid in listOf(
            target().setDataAndType(Uri.parse("fixture://pending/42"), "image/png"),
            target().setDataAndType(Uri.parse("fixture://other/42"), "text/plain"),
            target().setDataAndType(Uri.parse("fixture://pending"), "text/plain"),
            target().addCategory("fixture.UNKNOWN"),
            target().setAction("fixture.OTHER"),
        )) {
            assertTrue(pm.queryIntentActivities(invalid, 0).isEmpty())
            assertTrue(pm.queryBroadcastReceivers(invalid, 0).isEmpty())
            assertNull(pm.resolveService(invalid, 0))
        }
        val foreign: PackageManager = GuestPackageManager(context.packageManager, state.copy(callerPackage = "fixture.other"))
        assertNull(foreign.resolveActivity(target(), 0))
        assertNull(foreign.resolveService(target(), 0))
        assertTrue(foreign.queryBroadcastReceivers(target(), 0).isEmpty())
    }

    @Test fun cachedFiltersRespectComponentStateAndExplicitComponents() {
        val receiver = ComponentName(pkg, "$pkg.PendingGuestReceiver")
        assertEquals(1, pm.queryBroadcastReceivers(target(), 0).size)
        pm.setComponentEnabledSetting(receiver, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0)
        assertTrue(pm.queryBroadcastReceivers(target(), 0).isEmpty())
        val disabled = pm.queryBroadcastReceivers(target(), PackageManager.MATCH_DISABLED_COMPONENTS)
        assertFalse(disabled.single().activityInfo.enabled)
        pm.setComponentEnabledSetting(receiver, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, 0)
        assertEquals(receiver.className, pm.queryBroadcastReceivers(Intent().setComponent(receiver), 0).single().activityInfo.name)
    }
}
