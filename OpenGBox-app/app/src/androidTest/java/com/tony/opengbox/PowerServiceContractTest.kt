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
        val lock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenGBox:power-contract")
        try {
            lock.acquire(5000)
            assertTrue(lock.isHeld)
        } finally {
            if (lock.isHeld) lock.release()
        }
        assertFalse(lock.isHeld)
    }
}
