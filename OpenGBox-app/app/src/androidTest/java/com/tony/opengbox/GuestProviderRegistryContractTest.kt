package com.tony.opengbox

import android.content.pm.ProviderInfo
import com.tony.opengbox.core.engine.server.virtualservice.GuestProviderRegistry
import org.junit.Assert.*
import org.junit.Test

class GuestProviderRegistryContractTest {
    @Test fun aliasesShareRecursionGuardAndFailureCanRetry() {
        val suffix = java.util.UUID.randomUUID().toString()
        val first = "fixture.provider.first.$suffix"
        val second = "fixture.provider.second.$suffix"
        val info = ProviderInfo().apply { authority = "$first;$second" }
        var attempts = 0
        GuestProviderRegistry.register(info) {
            attempts++
            val recursive = GuestProviderRegistry.warmUp(second)
            assertTrue(recursive.isFailure)
            assertTrue(recursive.exceptionOrNull()!!.message!!.contains("循环依赖"))
            throw IllegalStateException("fixture construction failed")
        }
        repeat(2) { attempt ->
            val result = GuestProviderRegistry.warmUp(first)
            assertEquals("fixture construction failed", result.exceptionOrNull()?.message)
            assertEquals(attempt + 1, attempts)
            assertNull(GuestProviderRegistry.instanceFor(first))
            assertNull(GuestProviderRegistry.instanceFor(second))
        }
    }
}
