package com.tony.opengbox.core.engine.gms.compat

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ComponentStateStoreTest {
    @Test fun componentQueryHonorsPersistentOverride() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pkg = InstrumentationRegistry.getArguments().getString("guestPackage") ?: return
        val engine = com.tony.opengbox.core.ContainerEngine.get(context)
        val state = GmsPackageState(engine.registry.list(), engine.gmsProfile())
        val app = requireNotNull(engine.registry.find(pkg))
        val archive = requireNotNull(context.packageManager.getPackageArchiveInfo(app.apkPath,
            android.content.pm.PackageManager.GET_ACTIVITIES or android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS))
        val activity = requireNotNull(archive.activities).first { it.enabled }
        val component = android.content.ComponentName(pkg, activity.name)
        val root = File(context.cacheDir, "component-query-test-${System.nanoTime()}")
        fun manager() = GuestPackageManager(context.packageManager, state, -1, root)
        try {
            manager().setComponentEnabledSetting(component, 2, 0)
            assertEquals(2, manager().getComponentEnabledSetting(component))
            try {
                manager().getActivityInfo(component, 0)
                org.junit.Assert.fail("Disabled activity must not match")
            } catch (expected: android.content.pm.PackageManager.NameNotFoundException) { }
            assertEquals(false, manager().getActivityInfo(component,
                android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS).enabled)
            manager().setComponentEnabledSetting(component, 0, 0)
            assertEquals(true, manager().getActivityInfo(component, 0).enabled)
        } finally { root.deleteRecursively() }
    }

    @Test fun persistsIsolatesAndPreservesConcurrentUpdates() {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "component-state-test-${System.nanoTime()}")
        try {
            val first = File(root, "user0/instance1")
            val key = "example.app/example.app.Main"
            ComponentStateStore(first).set(key, 2)
            assertEquals(2, ComponentStateStore(first).get(key))
            assertEquals(0, ComponentStateStore(File(root, "user1/instance1")).get(key))
            assertEquals(0, ComponentStateStore(File(root, "user0/instance2")).get(key))
            ComponentStateStore(first).set(key, 0)
            assertEquals(0, ComponentStateStore(first).get(key))
            val executor = Executors.newFixedThreadPool(4)
            try {
                val jobs = (0 until 20).map { n ->
                    executor.submit { ComponentStateStore(first).set("example.app/Component$n", 1) }
                }
                jobs.forEach { it.get(15, TimeUnit.SECONDS) }
            } finally { executor.shutdownNow() }
            for (n in 0 until 20) assertEquals(1,
                ComponentStateStore(first).get("example.app/Component$n"))
            ComponentStateStore(first).set("example.application/Main", 2)
            ComponentStateStore(first).removePackage("example.app")
            for (n in 0 until 20) assertEquals(0,
                ComponentStateStore(first).get("example.app/Component$n"))
            assertEquals(2, ComponentStateStore(first).get("example.application/Main"))
        } finally { root.deleteRecursively() }
    }
}
