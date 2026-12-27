package com.tony.opengbox

import android.accounts.Account
import android.content.Context
import android.content.ContextWrapper
import android.os.Parcel
import android.os.Bundle
import com.tony.opengbox.core.account.AccountServiceInjector
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.account.ContainerAccounts
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContainerAccountsTest {
    private fun invokeData(injector: AccountServiceInjector, method: String, write: (Parcel) -> Unit): Parcel {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken("android.accounts.IAccountManager")
            write(data)
            data.setDataPosition(0)
            val handler = injector.javaClass.declaredMethods.single { it.name.startsWith("handleAccountData") }
            handler.isAccessible = true
            assertTrue(handler.invoke(injector, method, data, reply) as Boolean)
            reply.setDataPosition(0)
            reply.readException()
            return reply
        } catch (error: Throwable) {
            reply.recycle()
            throw error
        } finally {
            data.recycle()
        }
    }

    @Test
    fun accountQueryReadsOnlyMatchingContainerAccounts() = isolated { context ->
        val store = ContainerAccounts(context)
        val expected = Account("query@example.invalid", "com.google")
        store.add(expected, null, null)
        store.add(Account("other@example.invalid", "example.other"), null, null)
        val injector = AccountServiceInjector(store = store, context = context)
        val handler = injector.javaClass.declaredMethods.single { it.name == "handle" }
        handler.isAccessible = true
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken("android.accounts.IAccountManager")
            data.writeString(expected.type)
            data.writeInt(0)
            data.writeString(context.packageName)
            data.setDataPosition(0)
            assertTrue(handler.invoke(injector, 6, "getAccountsAsUser", data, reply) as Boolean)
            reply.setDataPosition(0)
            reply.readException()
            assertEquals(listOf(expected), reply.createTypedArray(Account.CREATOR)?.toList())
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    @Test
    fun accountParcelPreservesPasswordExtrasAndNullValues() = isolated { context ->
        val store = ContainerAccounts(context)
        val injector = AccountServiceInjector(store = store, context = context)
        val account = Account("parcel@example.invalid", "com.google")
        invokeData(injector, "addAccountExplicitly") {
            it.writeTypedObject(account, 0)
            it.writeString("master-token")
            it.writeTypedObject(Bundle().apply { putString("services", "googleplay") }, 0)
            it.writeString("com.google.android.gms")
        }.let { try { assertEquals(1, it.readInt()) } finally { it.recycle() } }
        assertEquals("master-token", store.password(account))
        assertEquals("googleplay", store.userData(account, "services"))
        invokeData(injector, "setAuthToken") {
            it.writeTypedObject(account, 0)
            it.writeString("SID")
            it.writeString("sid-token")
        }.recycle()
        assertEquals("sid-token", store.peekToken(account, "SID"))
        invokeData(injector, "setUserData") {
            it.writeTypedObject(account, 0)
            it.writeString("services")
            it.writeString(null)
        }.recycle()
        assertNull(store.userData(account, "services"))
        invokeData(injector, "setPassword") {
            it.writeTypedObject(account, 0)
            it.writeString(null)
        }.recycle()
        assertNull(store.password(account))
    }

    @Test
    fun addWithVisibilityUsesTypedBundleAndMap() = isolated { context ->
        val store = ContainerAccounts(context)
        val injector = AccountServiceInjector(store = store, context = context)
        val account = Account("visibility@example.invalid", "com.google")
        invokeData(injector, "addAccountExplicitlyWithVisibility") {
            it.writeTypedObject(account, 0)
            it.writeString(null)
            it.writeTypedObject(null as Bundle?, 0)
            it.writeMap(mapOf("com.android.vending" to 1))
        }.let { try { assertEquals(1, it.readInt()) } finally { it.recycle() } }
        assertEquals("1", store.userData(account, "opengbox.visibility.com.android.vending"))
        assertNull(store.password(account))
    }

    private fun isolated(block: (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(base.cacheDir, "account-test-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = dir
        }
        try {
            block(context)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun logoutIsVisibleToAnExistingStoreAndReloginSucceeds() = isolated { context ->
        val ui = ContainerAccounts(context)
        val microg = ContainerAccounts(context)
        val account = Account("fixture@example.invalid", "com.google")
        assertTrue(microg.add(account, "old-master-token", null))
        assertTrue(ui.exists(account))
        assertTrue(ui.remove(account))
        assertFalse(microg.exists(account))
        assertTrue(microg.add(account, "new-master-token", null))
        assertEquals("new-master-token", ui.password(account))
    }

    @Test
    fun writesFromExistingStoresPreserveOtherStoresChanges() = isolated { context ->
        val first = ContainerAccounts(context)
        val second = ContainerAccounts(context)
        val account = Account("fixture@example.invalid", "com.google")
        assertTrue(first.add(account, "master-token", null))
        second.setToken(account, "SID", "sid-token")
        first.setUserData(account, "flags", "1")
        assertEquals("sid-token", first.peekToken(account, "SID"))
        assertEquals("1", second.userData(account, "flags"))
        assertEquals("master-token", second.password(account))
    }

    @Test
    fun concurrentStoreInstancesDoNotLoseAccounts() = isolated { context ->
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 16).map { index ->
                Callable {
                    ContainerAccounts(context).add(
                        Account("fixture-$index@example.invalid", "com.google"), null, null,
                    )
                }
            }
            pool.invokeAll(tasks).forEach { assertTrue(it.get()) }
            assertEquals(16, ContainerAccounts(context).size())
        } finally {
            pool.shutdownNow()
        }
    }
}
