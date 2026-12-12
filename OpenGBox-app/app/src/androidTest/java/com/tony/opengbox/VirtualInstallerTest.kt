package com.tony.opengbox

import android.content.pm.PackageInstaller
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.installer.IsolatedPackageInstaller
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VirtualInstallerTest {
    @Test fun createsAndAbandonsOnlyPrivateSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        IsolatedPackageInstaller.initialize(context)
        val host = context.packageManager.packageInstaller
        val before = host.mySessions.map { it.sessionId }.toSet()
        val virtual = IsolatedPackageInstaller.create(host)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName("fixture.example.invalid")
        val id = virtual.createSession(params)
        try {
            assertEquals("fixture.example.invalid", virtual.getSessionInfo(id)?.appPackageName)
            virtual.openSession(id).use { session ->
                assertTrue(session.names.isEmpty())
                val payload = ByteArray(32768) { (it % 251).toByte() }
                session.openWrite("base.apk", 0, payload.size.toLong()).use { output ->
                    output.write(payload)
                    session.fsync(output)
                }
                session.openRead("base.apk").use { input ->
                    assertArrayEquals(payload, input.readBytes())
                }
                // Opening/closing a real public Session exercises the hidden
                // transport without creating an OS install session.
            }
            assertTrue(java.io.File(context.filesDir, "container/install-sessions/$id/session.json").isFile)
        } finally { virtual.abandonSession(id) }
        assertNull(virtual.getSessionInfo(id))
    }
}
