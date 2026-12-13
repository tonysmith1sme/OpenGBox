package com.tony.opengbox.core.engine.gms.compat

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ComponentStateStoreTest {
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
        } finally { root.deleteRecursively() }
    }
}
