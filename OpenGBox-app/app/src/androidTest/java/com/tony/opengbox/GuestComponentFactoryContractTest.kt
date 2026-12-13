package com.tony.opengbox

import android.app.*
import android.content.*
import android.content.pm.ApplicationInfo
import android.os.IBinder
import com.tony.opengbox.core.engine.client.GuestComponentFactory
import org.junit.Assert.*
import org.junit.Test

class GuestComponentFactoryContractTest {
    class FixtureReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = Unit
    }
    class FixtureService : Service() {
        override fun onBind(intent: Intent?): IBinder? = null
    }
    class FixtureProvider : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: android.net.Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): android.database.Cursor? = null
        override fun getType(uri: android.net.Uri): String? = null
        override fun insert(uri: android.net.Uri, values: ContentValues?): android.net.Uri? = null
        override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: android.net.Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }
    class Factory : AppComponentFactory() {
        private var sequence = 0
        override fun instantiateApplication(cl: ClassLoader, name: String): Application {
            calls.add("application:${++sequence}:$name"); return Application()
        }
        override fun instantiateActivity(cl: ClassLoader, name: String, intent: Intent?): Activity {
            calls.add("activity:${++sequence}:$name:${intent?.action}"); return Activity()
        }
        override fun instantiateService(cl: ClassLoader, name: String, intent: Intent?): Service {
            calls.add("service:${++sequence}:$name:${intent?.action}"); return FixtureService()
        }
        override fun instantiateReceiver(cl: ClassLoader, name: String, intent: Intent?): BroadcastReceiver {
            calls.add("receiver:${++sequence}:$name:${intent?.action}"); return FixtureReceiver()
        }
        override fun instantiateProvider(cl: ClassLoader, name: String): ContentProvider {
            calls.add("provider:${++sequence}:$name"); return FixtureProvider()
        }
        companion object { val calls = mutableListOf<String>() }
    }

    @Test fun declaredFactorySharesStateAndControlsEveryComponentType() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 28)
        Factory.calls.clear()
        val loader = javaClass.classLoader!!
        val factory = GuestComponentFactory(loader, ApplicationInfo().apply {
            appComponentFactory = Factory::class.java.name
        })
        // Names deliberately do not exist: reflection would fail instead of returning factory instances.
        assertNotNull(factory.application(loader, "guest.Application"))
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertNotNull(factory.activity(loader, "guest.Activity", Intent("activity-action")))
        }
        assertTrue(factory.service(loader, "guest.Service", Intent("service-action")) is FixtureService)
        assertTrue(factory.provider(loader, "guest.Provider") is FixtureProvider)
        assertTrue(factory.receiver(loader, "guest.Receiver", Intent("receiver-action")) is FixtureReceiver)
        assertEquals(listOf("application:1:guest.Application", "activity:2:guest.Activity:activity-action",
            "service:3:guest.Service:service-action", "provider:4:guest.Provider", "receiver:5:guest.Receiver:receiver-action"), Factory.calls)
    }

    @Test fun defaultFactoryInstantiatesDeclaredClasses() {
        val loader = javaClass.classLoader!!
        val factory = GuestComponentFactory(loader, ApplicationInfo())
        assertTrue(factory.application(loader, Application::class.java.name) is Application)
        assertTrue(factory.service(loader, FixtureService::class.java.name, Intent()) is FixtureService)
        assertTrue(factory.provider(loader, FixtureProvider::class.java.name) is FixtureProvider)
        assertTrue(factory.receiver(loader, FixtureReceiver::class.java.name, Intent()) is FixtureReceiver)
    }
}
