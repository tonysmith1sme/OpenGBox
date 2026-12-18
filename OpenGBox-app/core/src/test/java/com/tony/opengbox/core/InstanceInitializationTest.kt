package com.tony.opengbox.core

import com.tony.opengbox.core.engine.client.InstanceInitialization
import org.junit.Assert.*
import org.junit.Test

class InstanceInitializationTest {
    private val cache = InstanceInitialization<Any>()

    @Test fun attachedApplicationIsReusedDuringCallbacks() {
        val attached = Any()
        val instance = cache.get("app") { publish ->
            publish(attached)
            cache.get("app") { error("second application") }
        }
        assertSame(attached, instance)
        assertSame(instance, cache.peek("app"))
    }

    @Test fun preAttachRecursionFailsOnceAndAllowsRetry() {
        assertThrows(IllegalStateException::class.java) {
            cache.get("app") { cache.get("app") { error("recursive") } }
        }
        assertNull(cache.peek("app"))
        val value = Any()
        assertSame(value, cache.get("app") { publish -> value.also(publish) })
    }

    @Test fun failedOnCreateRollsBackOnlyItsOwnInstance() {
        val other = cache.get("app#2") { publish -> Any().also(publish) }
        assertThrows(IllegalArgumentException::class.java) {
            cache.get("app") { publish -> publish(Any()); throw IllegalArgumentException() }
        }
        assertNull(cache.peek("app"))
        assertSame(other, cache.peek("app#2"))
    }
}
