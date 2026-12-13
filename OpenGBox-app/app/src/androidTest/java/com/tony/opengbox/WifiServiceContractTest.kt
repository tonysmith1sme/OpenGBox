package com.tony.opengbox

import android.content.Context
import android.net.wifi.WifiManager
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.engine.reflect.ServiceCacheEvictor
import com.tony.opengbox.core.engine.spoof.SpoofConfig
import com.tony.opengbox.core.engine.spoof.WifiSpoofer
import org.junit.Assert.*
import org.junit.Test

class WifiServiceContractTest {
    @Test fun preservesRealAvailabilityAfterCacheRefresh() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val state = original.wifiState
        val enabled = original.isWifiEnabled
        val scanAvailable = original.isScanAlwaysAvailable
        val adapter = WifiSpoofer(context, { SpoofConfig.DEFAULT }) {}
        assertNotNull(adapter.manager())
        assertTrue(ServiceCacheEvictor.evictAll(context))
        val adapted = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
        assertNotSame("Must query a refreshed manager", original, adapted)
        val service = com.tony.opengbox.core.engine.reflect.HiddenApi.getInstanceObject(adapted, "mService")
        assertNotNull("Cannot inspect refreshed Wi-Fi service", service)
        assertTrue("Refreshed manager must use dynamic adapter", java.lang.reflect.Proxy.isProxyClass(service!!.javaClass))
        assertEquals(state, adapted.wifiState)
        assertEquals(enabled, adapted.isWifiEnabled)
        assertEquals(scanAvailable, adapted.isScanAlwaysAvailable)
        // Recheck the original to detect a real state change during comparison.
        assertEquals(state, original.wifiState)
        assertEquals(scanAvailable, original.isScanAlwaysAvailable)
    }
}
