package com.tony.opengbox

import android.content.pm.ProviderInfo
import com.tony.opengbox.core.engine.server.virtualservice.GuestProviderRegistry
import org.junit.Assert.*
import org.junit.Test

class GuestProviderRegistryContractTest {
    @Test fun internalAuthoritiesResolveOnlyToPrivateHostComponents() {
        val host = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        // GSF/GMS may be installed on the device. Never require their authorities
        // to resolve to null or to any component of OpenGBox.
        val declared = host.packageManager.getPackageInfo(
            host.packageName, android.content.pm.PackageManager.GET_PROVIDERS,
        ).providers.orEmpty().flatMap { it.authority.split(';') }
        for (authority in declared) {
            assertTrue(authority, authority.startsWith("${host.packageName}."))
        }
        val services = mapOf(
            "${host.packageName}.guestalarms" to "GuestAlarmRegistry",
            "${host.packageName}.guestchanges" to "GuestChangeEndpoint",
        )
        for ((authority, suffix) in services) {
            val provider = requireNotNull(host.packageManager.resolveContentProvider(authority, 0))
            assertEquals(host.packageName, provider.packageName)
            assertTrue(provider.name.endsWith(".$suffix"))
            assertTrue(provider.enabled)
            assertFalse(authority, provider.exported)
            assertFalse(authority, provider.grantUriPermissions)
        }
    }

    @Test fun replacedRegistrationCannotPublishOrReturnOldFactoryResult() {
        val authority = "fixture.replaced.${java.util.UUID.randomUUID()}"
        val replacement = CountingProvider()
        GuestProviderRegistry.register(ProviderInfo().apply { this.authority = authority }) {
            GuestProviderRegistry.register(ProviderInfo().apply { this.authority = authority }) { replacement }
            CountingProvider()
        }
        assertTrue(GuestProviderRegistry.warmUp(authority).isFailure)
        assertNull(GuestProviderRegistry.instanceFor(authority))
        assertSame(replacement, GuestProviderRegistry.warmUp(authority).getOrThrow())
    }
    @Test fun bootstrapRetriesRegisteredFactoryAndReportsActualAvailability() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val authority = "fixture.retry.${java.util.UUID.randomUUID()}"
        var attempts = 0
        val provider = CountingProvider()
        GuestProviderRegistry.register(ProviderInfo().apply { this.authority = authority }) {
            attempts++
            check(attempts > 1) { "Transient creation failure" }
            provider
        }
        val bootstrap = com.tony.opengbox.core.engine.server.virtualservice.CrossAppProviderBootstrap
        assertFalse(bootstrap.ensure(authority, context))
        assertNull(GuestProviderRegistry.instanceFor(authority))
        assertSame(provider, bootstrap.ensureProvider(authority, context))
        assertEquals(2, attempts)
        assertTrue(bootstrap.ensure(authority, context))
        assertEquals(2, attempts)
    }
    private class CountingProvider : android.content.ContentProvider() {
        var creates = 0
        override fun onCreate(): Boolean { creates++; return true }
        override fun query(uri: android.net.Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): android.database.Cursor? = null
        override fun getType(uri: android.net.Uri): String? = null
        override fun insert(uri: android.net.Uri, values: android.content.ContentValues?): android.net.Uri? = null
        override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: android.net.Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    @Test fun attachedProviderInitializesOnceAndAliasesReuseIt() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = java.util.UUID.randomUUID().toString()
        val first = "fixture.provider.success.$suffix"
        val second = "fixture.provider.alias.$suffix"
        val injected = "fixture.provider.injected.$suffix"
        val info = ProviderInfo().apply {
            authority = "$first;$second"
            packageName = context.packageName
            applicationInfo = context.applicationInfo
            name = CountingProvider::class.java.name
        }
        val provider = CountingProvider()
        var factories = 0
        GuestProviderRegistry.register(info) {
            factories++
            provider.attachInfo(context, info)
            info.authority = injected
            provider
        }
        assertSame(provider, GuestProviderRegistry.warmUp(first).getOrThrow())
        assertSame(provider, GuestProviderRegistry.warmUp(second).getOrThrow())
        assertEquals(1, factories)
        assertEquals(1, provider.creates)
        assertSame(provider, GuestProviderRegistry.instanceFor(first))
        assertSame(provider, GuestProviderRegistry.instanceFor(second))
        assertNull(GuestProviderRegistry.instanceFor(injected))
        assertFalse(GuestProviderRegistry.authorities().contains(injected))
        val snapshot = GuestProviderRegistry.infoOf(first)!!
        assertEquals("$first;$second", snapshot.authority)
        snapshot.authority = "mutated.query"
        snapshot.applicationInfo.packageName = "mutated.application"
        assertEquals("$first;$second", GuestProviderRegistry.infoOf(first)!!.authority)
        assertEquals(context.packageName, GuestProviderRegistry.infoOf(first)!!.applicationInfo.packageName)
        val holder = GuestProviderRegistry.holderFor(first)
        assertNotNull("Attached provider must produce a usable Holder", holder)
        val transport = com.tony.opengbox.core.engine.reflect.HiddenApi.getInstanceObject(holder!!, "provider")
        assertTrue(transport is android.os.IInterface)
        assertTrue((transport as android.os.IInterface).asBinder().pingBinder())
        val releaseField = holder.javaClass.getDeclaredField("noReleaseNeeded").apply { isAccessible = true }
        assertTrue(releaseField.getBoolean(holder))
        val replacement = CountingProvider()
        GuestProviderRegistry.register(ProviderInfo().apply { authority = first }) { replacement }
        assertNull(GuestProviderRegistry.instanceFor(first))
        assertSame(replacement, GuestProviderRegistry.warmUp(first).getOrThrow())
        assertSame(provider, GuestProviderRegistry.instanceFor(second))
    }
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
