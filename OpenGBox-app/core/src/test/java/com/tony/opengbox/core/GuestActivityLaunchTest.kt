package com.tony.opengbox.core

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.tony.opengbox.core.engine.server.virtualservice.launchGuestActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Verify the container's dispatch contract. Android itself owns pre/post callbacks in performCreate. */
class GuestActivityLaunchTest {
    private val page = object : Activity() {
        var finished = false
        override fun isFinishing() = finished
    }
    private val calls = mutableListOf<String>()
    private val bundles = mutableListOf<Bundle?>()
    private var createFailure: Throwable? = null
    private val instrumentation = object : Instrumentation() {
        override fun callActivityOnCreate(activity: Activity, icicle: Bundle?) {
            assertSame(page, activity)
            calls += "create"
            bundles += icicle
            createFailure?.let { throw it }
        }

        override fun callActivityOnStart(activity: Activity) {
            assertSame(page, activity)
            calls += "start"
        }

        override fun callActivityOnRestoreInstanceState(activity: Activity, savedInstanceState: Bundle) {
            assertSame(page, activity)
            calls += "restore"
            bundles += savedInstanceState
        }

        override fun callActivityOnPostCreate(activity: Activity, savedInstanceState: Bundle?) {
            assertSame(page, activity)
            calls += "postCreate"
            bundles += savedInstanceState
        }
    }

    @Test fun coldLaunchUsesFrameworkCreationOnceWithoutInventingState() {
        instrumentation.launchGuestActivity(page, null)
        assertEquals(listOf("create", "start", "postCreate"), calls)
        assertEquals(listOf(null, null), bundles)
    }

    @Test fun restorePreservesTheGuestBundleAndItsLoader() {
        val state = Bundle()
        instrumentation.launchGuestActivity(page, state)
        assertEquals(listOf("create", "start", "restore", "postCreate"), calls)
        assertEquals(3, bundles.size)
        bundles.forEach { assertSame(state, it) }
    }

    @Test fun creationFailureIsNotRetriedAndStopsTheLaunch() {
        val error = NullPointerException("missing start time")
        createFailure = error
        val thrown = runCatching { instrumentation.launchGuestActivity(page, null) }.exceptionOrNull()
        assertSame(error, thrown)
        assertEquals(listOf("create"), calls)
    }

    @Test fun finishingDuringCreateSkipsStartAndRestore() {
        page.finished = true
        instrumentation.launchGuestActivity(page, Bundle())
        assertEquals(listOf("create"), calls)
    }
}
