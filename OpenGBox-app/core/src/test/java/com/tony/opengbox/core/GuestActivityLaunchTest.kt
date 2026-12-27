package com.tony.opengbox.core

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.tony.opengbox.core.engine.server.virtualservice.launchGuestActivity
import com.tony.opengbox.core.engine.server.virtualservice.resumeGuestActivity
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
    private var resumeFailure: Throwable? = null
    private var finishAt: String? = null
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
            if (finishAt == "start") page.finished = true
        }

        override fun callActivityOnRestoreInstanceState(activity: Activity, savedInstanceState: Bundle) {
            assertSame(page, activity)
            calls += "restore"
            bundles += savedInstanceState
            if (finishAt == "restore") page.finished = true
        }

        override fun callActivityOnPostCreate(activity: Activity, savedInstanceState: Bundle?) {
            assertSame(page, activity)
            calls += "postCreate"
            bundles += savedInstanceState
        }

        override fun callActivityOnResume(activity: Activity) {
            assertSame(page, activity)
            calls += "resume"
            resumeFailure?.let { throw it }
            if (finishAt == "resume") page.finished = true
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

    private fun resume() = instrumentation.resumeGuestActivity(page) {
        assertSame(page, it)
        calls += "postResume"
    }

    @Test fun coldLaunchAndReturnEachResumeThePageExactlyOnce() {
        instrumentation.launchGuestActivity(page, null)
        resume()
        resume()
        assertEquals(listOf("create", "start", "postCreate", "resume", "postResume", "resume", "postResume"), calls)
    }

    @Test fun aRedirectDuringStartSkipsRestoreAndResume() {
        finishAt = "start"
        instrumentation.launchGuestActivity(page, Bundle())
        resume()
        assertEquals(listOf("create", "start"), calls)
    }

    @Test fun finishingInRestoreSkipsPostCreateAndResume() {
        finishAt = "restore"
        instrumentation.launchGuestActivity(page, Bundle())
        resume()
        assertEquals(listOf("create", "start", "restore"), calls)
    }

    @Test fun finishingInResumeSkipsPostResume() {
        finishAt = "resume"
        resume()
        assertEquals(listOf("resume"), calls)
    }

    @Test fun failedResumeIsReportedWithoutCallingPostResumeOrRetrying() {
        val error = IllegalStateException("page failed")
        resumeFailure = error
        assertSame(error, runCatching { resume() }.exceptionOrNull())
        assertEquals(listOf("resume"), calls)
    }

    @Test fun failedPostResumeDoesNotRepeatResume() {
        val error = IllegalStateException("fragment failed")
        val thrown = runCatching { instrumentation.resumeGuestActivity(page) { throw error } }.exceptionOrNull()
        assertSame(error, thrown)
        assertEquals(listOf("resume"), calls)
    }
}
