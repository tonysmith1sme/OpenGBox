package com.tony.opengbox.core

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.tony.opengbox.core.engine.server.virtualservice.embedGuestDecor
import com.tony.opengbox.core.engine.server.virtualservice.usesHostWindow
import org.junit.Assert.*
import org.junit.Test

class GuestPageWindowTest {
    @Test fun directWindowIncludesStoreAndLoginButNotOrdinaryMicroGSettings() {
        val login = "org.microg.gms.auth.login.LoginActivity"
        assertTrue(usesHostWindow("com.android.vending", "com.google.android.finsky.activities.MainActivity"))
        assertTrue(usesHostWindow("com.google.android.gms", login))
        assertTrue(usesHostWindow("com.tony.opengbox.probe", "Probe"))
        assertFalse(usesHostWindow("com.google.android.gms", "org.microg.gms.ui.MainSettingsActivity"))
        assertFalse(usesHostWindow("unrelated.app", login))
    }

    @Test fun attachesTheActualGuestRootSynchronouslyWithoutAnOverlay() {
        val activity = Activity()
        val decor = View(activity)
        val children = mutableListOf<View>()
        val host = object : FrameLayout(activity) {
            override fun addView(child: View, params: ViewGroup.LayoutParams) {
                children.add(child)
            }
        }
        embedGuestDecor(host, decor, false)
        assertSame(decor, children.single())
    }

    @Test fun failedAttachPropagatesToTheLaunchErrorHandler() {
        val activity = Activity()
        val error = IllegalStateException("window unavailable")
        val host = object : FrameLayout(activity) {
            override fun addView(child: View, params: ViewGroup.LayoutParams) { throw error }
        }
        val thrown = runCatching { embedGuestDecor(host, View(activity), true) }.exceptionOrNull()
        assertSame(error, thrown)
    }
}
