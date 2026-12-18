package com.tony.opengbox

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.gms.compat.GmsPackageState
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuestComponentQueryTest {
    @Test fun selectedInstallationIsConsistentWithItsRegisteredSigner() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pkg = requireNotNull(InstrumentationRegistry.getArguments().getString("guestPackage"))
        val app = requireNotNull(ContainerEngine.get(context).registry.find(pkg))
        com.tony.opengbox.core.installer.ApkSetVerifier.verifyInstalled(app)
    }

    @Test fun missingRegistrySnapshotStillResolvesRunningGuestThroughContext() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = ContainerEngine.get(context)
        val app = com.tony.opengbox.core.engine.model.InstalledApp(
            packageName = "fixture.virtual.caller", label = "Fixture", versionName = "1", versionCode = 1,
            userId = 0, virtualUid = 12345, slot = 1, abi = "x86_64", minSdk = 26, targetSdk = 35,
            installedAt = 0, apkPath = context.applicationInfo.sourceDir, iconPath = null,
            launchComponent = null, signatures = emptyList(), sizeBytes = 1)
        val pm = GuestPackageManager(context.packageManager,
            GmsPackageState(emptyList(), engine.gmsProfile()).forCaller(app), app.virtualUid)
        val guest = com.tony.opengbox.core.engine.context.GuestContext(
            hostContext = context, guestPackage = app.packageName, instanceId = app.instanceId,
            guestClassLoader = context.classLoader, guestResources = context.resources,
            packageManagerOverride = pm)
        assertEquals(app.packageName, guest.applicationInfo.packageName)
        assertEquals(app.apkPath, guest.applicationInfo.sourceDir)
        assertEquals(app.virtualUid, guest.applicationInfo.uid)
        assertEquals(app.apkPath, guest.packageCodePath)
        assertEquals(app.packageName, guest.createPackageContext(app.packageName, 0).packageName)
    }
    @Test fun installedBaseManifestsAgreeWithFrameworkIdentity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val apps = ContainerEngine.get(context).registry.list()
        assertTrue(apps.isNotEmpty())
        for (app in apps) {
            val framework = requireNotNull(context.packageManager.getPackageArchiveInfo(app.apkPath, 0))
            val manifest = com.tony.opengbox.core.installer.ManifestLauncher.resolve(java.io.File(app.apkPath))
            assertEquals(app.packageName, framework.packageName)
            assertEquals(framework.packageName, manifest.packageName)
            assertEquals(framework.longVersionCode, manifest.versionCode)
            assertTrue("Base declares split: ${app.packageName}", manifest.splitName.isNullOrEmpty())
        }
    }

    @Test fun selectedAppLaunchesThroughItsOwnComponent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pkg = requireNotNull(InstrumentationRegistry.getArguments().getString("guestPackage"))
        val engine = ContainerEngine.get(context)
        val app = requireNotNull(engine.registry.find(pkg))
        val pm = GuestPackageManager(context.packageManager, engine.gmsPackageState())
        val intent = requireNotNull(pm.getLaunchIntentForPackage(pkg)) { "No launcher for $pkg" }
        assertEquals(pkg, intent.`package`)
        val entry = requireNotNull(pm.resolveActivity(intent, 0)).activityInfo
        assertEquals(app.apkPath, entry.applicationInfo.sourceDir)
        assertTrue(entry.enabled && entry.exported)
        assertEquals(ComponentName(pkg, entry.name), intent.component)
    }

    @Test fun selectedSplitArchivesExposeMatchingIdentity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pkg = requireNotNull(InstrumentationRegistry.getArguments().getString("guestPackage"))
        val app = requireNotNull(ContainerEngine.get(context).registry.find(pkg))
        assertTrue("Choose a split-installed guest", app.splits.isNotEmpty())
        val base = requireNotNull(context.packageManager.getPackageArchiveInfo(app.apkPath, 0))
        val pm = GuestPackageManager(context.packageManager,
            GmsPackageState(ContainerEngine.get(context).registry.list(), ContainerEngine.get(context).gmsProfile()))
        val exposed = pm.getApplicationInfo(pkg, 0)
        assertEquals(app.splits, exposed.splitSourceDirs?.toList())
        val expectedNames = app.splits.map {
            com.tony.opengbox.core.installer.ManifestLauncher.resolve(java.io.File(it)).splitName
        }
        assertEquals(expectedNames, exposed.splitNames?.toList())
        for (path in app.splits) {
            val split = com.tony.opengbox.core.installer.ManifestLauncher.resolve(java.io.File(path))
            assertEquals(base.packageName, split.packageName)
            assertEquals(base.longVersionCode, split.versionCode)
            assertFalse(split.splitName.isNullOrBlank())
        }
    }

    @Test fun batchPackageQueriesAgreeWithSingleQueries() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pkg = InstrumentationRegistry.getArguments().getString("guestPackage") ?: return
        val engine = ContainerEngine.get(context)
        val app = requireNotNull(engine.registry.find(pkg))
        val state = GmsPackageState(engine.registry.list(), engine.gmsProfile(), pkg, app.instanceId)
        val pm: PackageManager = GuestPackageManager(context.packageManager, state, -1, false)
        val flags = PackageManager.GET_SIGNATURES or PackageManager.GET_ACTIVITIES
        val single = pm.getPackageInfo(pkg, flags)
        val batch = pm.getInstalledPackages(flags).filter { it.packageName == pkg }
        assertEquals(1, batch.size)
        assertEquals(single.applicationInfo?.sourceDir, batch.single().applicationInfo?.sourceDir)
        assertEquals(single.activities?.map { it.name }, batch.single().activities?.map { it.name })
        assertEquals(single.signatures?.map { it.toCharsString() },
            batch.single().signatures?.map { it.toCharsString() })
        val applications = pm.getInstalledApplications(0).filter { it.packageName == pkg }
        assertEquals(1, applications.size)
        assertEquals(app.apkPath, applications.single().sourceDir)
        assertEquals(pm.getApplicationInfo(pkg, 0).splitSourceDirs?.toList(),
            applications.single().splitSourceDirs?.toList())
    }

    @Test fun installedGuestComponentsAndSplitsResolveWithoutSystemInstallation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = ContainerEngine.get(context)
        val pkg = InstrumentationRegistry.getArguments().getString("guestPackage") ?: return
        val app = requireNotNull(engine.registry.find(pkg))
        val pm = GuestPackageManager(context.packageManager, GmsPackageState(engine.registry.list(), engine.gmsProfile()))
        val archive = requireNotNull(context.packageManager.getPackageArchiveInfo(app.apkPath,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS or PackageManager.GET_META_DATA))
        archive.activities.orEmpty().forEach {
            val resolved = pm.getActivityInfo(ComponentName(pkg, it.name), PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS)
            assertEquals(it.name, resolved.name)
            assertEquals(app.apkPath, resolved.applicationInfo.sourceDir)
        }
        archive.receivers.orEmpty().forEach {
            assertEquals(it.name, pm.getReceiverInfo(ComponentName(pkg, it.name), PackageManager.MATCH_DISABLED_COMPONENTS).name)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val flags = PackageManager.ComponentInfoFlags.of(PackageManager.GET_META_DATA.toLong())
            archive.activities?.firstOrNull()?.let {
                assertEquals(it.name, pm.getActivityInfo(ComponentName(pkg, it.name), flags).name)
            }
            archive.receivers?.firstOrNull()?.let {
                assertEquals(it.name, pm.getReceiverInfo(ComponentName(pkg, it.name), flags).name)
            }
            val services = context.packageManager.getPackageArchiveInfo(app.apkPath, PackageManager.GET_SERVICES)?.services
            services?.firstOrNull()?.let {
                assertEquals(it.name, pm.getServiceInfo(ComponentName(pkg, it.name), flags).name)
            }
            val providers = context.packageManager.getPackageArchiveInfo(app.apkPath, PackageManager.GET_PROVIDERS)?.providers
            providers?.firstOrNull()?.let {
                assertEquals(it.name, pm.getProviderInfo(ComponentName(pkg, it.name), flags).name)
            }
        }
        assertEquals(app.splits.size, pm.getApplicationInfo(pkg, 0).splitSourceDirs?.size ?: 0)
        archive.activities?.firstOrNull()?.let {
            assertNotNull(pm.getResourcesForActivity(ComponentName(pkg, it.name)))
        }
        try {
            pm.getActivityInfo(ComponentName(pkg, "$pkg.MissingActivityForTest"), 0)
            fail("Missing guest component must not resolve")
        } catch (_: PackageManager.NameNotFoundException) { }
    }
}
