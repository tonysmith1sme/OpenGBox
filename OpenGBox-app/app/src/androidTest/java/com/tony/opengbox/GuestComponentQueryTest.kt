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
    @Test fun installedGuestComponentsAndSplitsResolveWithoutSystemInstallation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = ContainerEngine.get(context)
        val pkg = InstrumentationRegistry.getArguments().getString("guestPackage") ?: return
        val app = requireNotNull(engine.registry.find(pkg))
        val pm = GuestPackageManager(context.packageManager, GmsPackageState(engine.registry.list(), engine.gmsProfile()))
        val archive = requireNotNull(context.packageManager.getPackageArchiveInfo(app.apkPath,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_RECEIVERS or PackageManager.GET_META_DATA))
        archive.activities.orEmpty().forEach {
            val resolved = pm.getActivityInfo(ComponentName(pkg, it.name), PackageManager.GET_META_DATA)
            assertEquals(it.name, resolved.name)
            assertEquals(app.apkPath, resolved.applicationInfo.sourceDir)
        }
        archive.receivers.orEmpty().forEach {
            assertEquals(it.name, pm.getReceiverInfo(ComponentName(pkg, it.name), 0).name)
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

