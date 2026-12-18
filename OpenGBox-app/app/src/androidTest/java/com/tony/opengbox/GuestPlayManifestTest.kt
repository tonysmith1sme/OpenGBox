package com.tony.opengbox

import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import org.junit.Assert.*

/** Read-only. Resolve the installed store's declared actions without sending them. */
class GuestPlayManifestTest {
    @org.junit.Test fun bothDownloadWakeupsRemainPrivateAndDistinct() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = ContainerEngine.get(context)
        val store = requireNotNull(engine.registry.find("com.android.vending"))
        val state = engine.gmsPackageState().forCaller(store)
        val pm: PackageManager = GuestPackageManager(context.packageManager, state, store.virtualUid)
        val outside: PackageManager = GuestPackageManager(context.packageManager, state.copy(callerPackage = "fixture.foreign"))
        for (background in listOf(false, true)) {
            val suffix = if (background) "_BACKGROUND_ACTION" else "_ACTION"
            val action = "com.google.android.finsky.downloadservice.intent.action.WAKING_STATE_UPDATE_BROADCAST$suffix"
            val request = Intent(action).setPackage(store.packageName)
            val resolved = pm.queryBroadcastReceivers(request, PackageManager.GET_RESOLVED_FILTER).single()
            val component = resolved.activityInfo
            val receiver = if (background) "DownloadServiceBackgroundReceiver" else "DownloadServiceReceiver"
            assertEquals("com.google.android.finsky.downloadserviceclient.$receiver", component.name)
            assertEquals(if (background) "com.android.vending:background" else "com.android.vending", component.processName)
            assertTrue(resolved.filter.hasAction(action))
            assertFalse(component.exported)
            assertEquals(store.apkPath, component.applicationInfo.sourceDir)
            assertTrue(outside.queryBroadcastReceivers(request, 0).isEmpty())
        }
    }
}
