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

