package com.tony.opengbox

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import org.junit.Assert.*
import org.junit.Test

/** Read-only, without sending the intents or opening URLs. */
class GuestAppHandlerTest {
    @Suppress("DEPRECATION")
    @Test fun scopedAndUnscopedHandlersUseTheSameVisibleInstallation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pkg = requireNotNull(InstrumentationRegistry.getArguments().getString("guestPackage"))
        val engine = ContainerEngine.get(context)
        val app = requireNotNull(engine.registry.find(pkg))
        val state = engine.gmsPackageState()
        val own: PackageManager = GuestPackageManager(context.packageManager, state.forCaller(app), app.virtualUid,
            engine.paths.componentStateDir(app.userId, app.instanceId))
        val outside: PackageManager = GuestPackageManager(context.packageManager, state.copy(callerPackage = "fixture.other"))
        fun link(value: String) = Intent(Intent.ACTION_VIEW, Uri.parse(value)).addCategory(Intent.CATEGORY_BROWSABLE)
        val actions = linkedMapOf(
            "launcher" to Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            "text" to Intent(Intent.ACTION_SEND).setType("text/plain"),
            "image" to Intent(Intent.ACTION_SEND).setType("image/jpeg"),
            "images" to Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/jpeg"),
            "market" to link("market://details?id=com.tony.opengbox.probe"),
            "play" to link("https://play.google.com/store/apps/details?id=com.tony.opengbox.probe"),
            "xhs" to link("https://www.xiaohongshu.com/explore/fixture"),
        )
        val counts = mutableListOf<String>()
        for ((key, intent) in actions) {
            val flags = if (key == "launcher") 0 else PackageManager.MATCH_DEFAULT_ONLY
            val scoped = Intent(intent).setPackage(pkg)
            val expected = own.queryIntentActivities(scoped, flags)
            val actual = own.queryIntentActivities(intent, flags).filter { it.activityInfo.packageName == pkg }
            val foreign = outside.queryIntentActivities(intent, flags).filter { it.activityInfo.packageName == pkg }
            val names = actual.map { it.activityInfo.name }
            assertEquals(key, expected.map { it.activityInfo.name }, names)
            assertEquals(key, names.distinct(), names)
            assertTrue(key, actual.all { it.activityInfo.applicationInfo.sourceDir == app.apkPath })
            assertTrue(key, foreign.all { it.activityInfo.exported })
            assertNull(intent.component)
            assertNull(intent.`package`)
            if (key == "launcher") assertTrue("No enabled launcher for $pkg", actual.isNotEmpty())
            counts += "$key=${actual.size}/${foreign.size}"
        }
        Log.i("OpenGBoxHandlers", "$pkg ${counts.joinToString(" ")}")
    }
}
