package com.tony.opengbox

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.account.GoogleAccountCenter
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope
import com.tony.opengbox.core.engine.proxy.ContainerRuntime
import com.tony.opengbox.core.engine.proxy.LaunchResult
import com.tony.opengbox.core.engine.proxy.ProxyActivity
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import com.tony.opengbox.core.engine.systemservice.PendingIntentRoute
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 只捕获 Intent，不打开网页、不访问账号。 */
class GuestLoginRouteTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = ContainerEngine.get(context)
    private val captured = mutableListOf<Intent>()
    private val caller = object : ContextWrapper(context) {
        override fun startActivity(intent: Intent) { captured += intent }
    }

    @Suppress("DEPRECATION")
    @Test fun loginUsesTheDeclaredMicroGProcessAndNeverTheHostPage() {
        val pkg = "com.google.android.gms"
        val app = engine.registry.find(pkg, 1)
        if (app == null) {
            assertFalse(GoogleAccountCenter.login(caller))
            assertTrue(captured.isEmpty())
            return
        }
        assertTrue(GoogleAccountCenter.login(caller))
        val intent = captured.single()
        val login = "org.microg.gms.auth.login.LoginActivity"
        val archivePath = if (app.splits.isEmpty()) app.apkPath else requireNotNull(java.io.File(app.apkPath).parent)
        val info = context.packageManager.getPackageArchiveInfo(archivePath, android.content.pm.PackageManager.GET_ACTIVITIES)
            ?.activities?.single { it.name == login }
        val name = requireNotNull(info).processName
        val process = when {
            name.isNullOrBlank() || name == pkg -> null
            name.startsWith(':') -> pkg + name
            else -> name
        }
        val slot = requireNotNull(engine.processSlots.indexOf(app.processKeyFor(process)))
        assertEquals(process.orEmpty(), intent.getStringExtra(PendingIntentRoute.KEY_PROCESS))
        if (process != null) assertNotEquals(engine.processSlots.indexOf(app.processKey), slot)
        assertEquals(SlotProcesses.componentForIndex(context.packageName, slot), intent.component)
        assertEquals(slot, intent.getIntExtra(ProxyActivity.EXTRA_SLOT, -1))
        assertEquals(app.instanceId, intent.getIntExtra(ProxyActivity.EXTRA_INSTANCE, -1))
        assertEquals(app.userId, intent.getIntExtra(PendingIntentRoute.KEY_USER, -1))
        assertEquals(app.installationId, intent.getStringExtra(PendingIntentRoute.KEY_INSTALLATION))
        val original = GuestIntentEnvelope.restore(intent, context.classLoader)
        assertEquals(ComponentName(pkg, login), original.component)
        assertNull(original.action)
        assertFalse(original.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertNull(original.extras)
    }

    @Test fun openingTheStoreFromHomeSendsOnlyTheLauncherIntent() {
        val app = engine.registry.find("com.android.vending")
        assumeTrue(app?.launchComponent != null)
        val store = requireNotNull(app)
        assertTrue(ContainerRuntime(caller).launch(store) is LaunchResult.Proxied)
        val original = GuestIntentEnvelope.restore(captured.single(), context.classLoader)
        assertEquals(Intent.ACTION_MAIN, original.action)
        assertTrue(original.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals(store.packageName, original.component?.packageName)
        assertNull(original.extras)
    }
}
