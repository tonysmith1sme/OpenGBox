package com.tony.opengbox

import android.content.Context
import android.os.PowerManager
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.engine.reflect.HiddenApi
import com.tony.opengbox.core.engine.spoof.PowerServiceAdapter
import org.junit.Assert.*
import org.junit.Test

class PowerServiceContractTest {
    @Test fun forwardsRealLockAndPreservesSystemErrors() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val installed = PowerServiceAdapter.install(context.packageName) {}
        assertTrue(installed.note, installed.installed)
        val sm = HiddenApi.forName("android.os.ServiceManager")!!
        val binder = HiddenApi.method(sm, "getService", String::class.java)!!.invoke(null, "power")
        val stub = HiddenApi.forName("android.os.IPowerManager\$Stub")!!
        val service = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
        val iface = HiddenApi.forName("android.os.IPowerManager")!!
        // An invalid token must reach the system and fail, rather than return
        // the generic adapter's default null for a void method.
        val release = iface.methods.single { it.name == "releaseWakeLock" }
        try {
            release.invoke(service, null, 0)
            fail("Invalid wake-lock token was silently accepted")
        } catch (failure: java.lang.reflect.InvocationTargetException) {
            assertTrue(failure.targetException.toString(), failure.targetException is IllegalArgumentException)
        }
        val manager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val original = HiddenApi.getInstanceObject(manager, "mService")
        assertNotNull("PowerManager service must be accessible", original)
        assertTrue(com.tony.opengbox.core.engine.reflect.ServiceCacheEvictor.lastNote,
            com.tony.opengbox.core.engine.reflect.ServiceCacheEvictor.evictAll(context))
        val refreshed = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        assertSame("Cache refresh must resolve adapted interface", service,
            HiddenApi.getInstanceObject(refreshed, "mService"))
        val lock = refreshed.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenGBox:power-contract")
        fun systemHasLock(): Boolean = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("dumpsys power").use { fd ->
                java.io.FileInputStream(fd.fileDescriptor).bufferedReader().use {
                    it.readText().substringAfter("Wake Locks: size=", "").substringBefore("Suspend Blockers:").contains("OpenGBox:power-contract")
                }
            }
        try {
            val foreignSource = android.os.WorkSource::class.java
                .getDeclaredConstructor(Int::class.javaPrimitiveType).newInstance(12345)
            lock.setWorkSource(foreignSource)
            lock.acquire(5000)
            assertTrue(lock.isHeld)
            assertTrue("System must actually hold the adapted lock", systemHasLock())
            val updatedSource = android.os.WorkSource::class.java
                .getDeclaredConstructor(Int::class.javaPrimitiveType).newInstance(12346)
            lock.setWorkSource(updatedSource)
            assertTrue("Attribution update must preserve the real lock", systemHasLock())
        } finally {
            if (lock.isHeld) lock.release()
        }
        assertFalse(lock.isHeld)
        assertFalse("System must release the adapted lock", systemHasLock())
    }
}
