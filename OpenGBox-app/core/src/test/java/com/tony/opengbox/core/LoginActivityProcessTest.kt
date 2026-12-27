package com.tony.opengbox.core

import android.content.ActivityNotFoundException
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.tony.opengbox.core.engine.client.GuestWebProfile
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.proxy.LoginActivityProcess
import com.tony.opengbox.core.engine.proxy.ProcessSlotTable
import org.junit.Assert.*
import org.junit.Test

class LoginActivityProcessTest {
    private val pkg = "com.google.android.gms"
    private val login = "org.microg.gms.auth.login.LoginActivity"
    private val app = InstalledApp(
        pkg, "microG", "0.3.18.252432-hw", 252432036L, 0, 10001, 0, "arm64-v8a", 26, 35, 0L,
        "base.apk", null, null, emptyList(), 0L, installationId = "current",
    )

    private fun archive(process: String?, change: ActivityInfo.() -> Unit = {}) = PackageInfo().apply {
        packageName = pkg
        activities = arrayOf(ActivityInfo().apply {
            packageName = pkg
            name = login
            processName = process
            applicationInfo = ApplicationInfo().apply { enabled = true }
            enabled = true
            exported = true
            change()
        })
    }

    @Test fun huaweiLoginUsesTheManifestProcessAndASeparateWebViewDirectory() {
        val ui = LoginActivityProcess.fromArchive(archive(":ui"))
        assertEquals("$pkg:ui", ui)
        assertEquals(ui, LoginActivityProcess.fromArchive(archive("$pkg:ui")))
        val slots = ProcessSlotTable(2)
        val main = slots.assignExclusive(app.processKey, 1)
        val page = slots.assignExclusive(app.processKeyFor(ui), 1)
        assertNotNull(page)
        assertNotEquals(main, page)
        assertEquals(page, slots.assignExclusive(app.processKeyFor(ui)))
        assertNotNull(GuestWebProfile.secondarySuffix(app.processKey, pkg, ui))
    }

    @Test fun primaryProcessIsPreservedIfDeclared() {
        for (process in listOf(null, "", pkg)) {
            assertNull(LoginActivityProcess.fromArchive(archive(process)))
        }
    }

    @Test fun invalidOrForeignProcessIsRejected() {
        for (process in listOf("other:ui", ":bad/name", ":ui=4", ":x\ny", ":")) {
            assertThrows(IllegalArgumentException::class.java) {
                LoginActivityProcess.fromArchive(archive(process))
            }
        }
    }

    @Test fun inaccessibleOrAmbiguousEntriesAreRejected() {
        val invalid = listOf(
            null,
            archive(":ui") { enabled = false },
            archive(":ui") { applicationInfo.enabled = false },
            archive(":ui") { permission = "private.permission" },
            archive(":ui") { exported = false },
            archive(":ui") { name = "other.Activity" },
            archive(":ui") { packageName = "other" },
            archive(":ui").apply { packageName = "other" },
            archive(":ui").apply {
                val page = requireNotNull(activities).single()
                activities = arrayOf(page, page)
            },
        )
        for (entry in invalid) {
            assertThrows(ActivityNotFoundException::class.java) { LoginActivityProcess.fromArchive(entry) }
        }
    }

    @Test fun aRunningLoginProcessMustMatchUserCopyAndInstallation() {
        val process = "$pkg:ui"
        assertTrue(LoginActivityProcess.canUse(app, process, null, null))
        assertTrue(LoginActivityProcess.canUse(app, process, app, process))
        assertFalse(LoginActivityProcess.canUse(app, process, app, null))
        for (other in listOf(app.copy(userId = 1), app.copy(instanceId = 2), app.copy(installationId = "old"))) {
            assertFalse(LoginActivityProcess.canUse(app, process, other, process))
        }
    }
}
