package com.tony.opengbox.core

import com.tony.opengbox.core.engine.event.EngineEvent
import com.tony.opengbox.core.engine.event.EngineEventBus
import com.tony.opengbox.core.engine.logger.Logger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R7 辅助包（logger / event）的纯逻辑单测。
 *
 * GBox 对应：`com.vlite.sdk.logger`(3)、`com.vlite.sdk.event`(5)。
 * 这两层看着无关紧要，但它们是"桩层不直接耦合业务"的关键：桩只发事件，
 * 谁关心谁订阅。
 */
class EngineAuxPackagesTest {

    // ---------------------------------------------------------------- logger

    @Test
    fun `日志阈值过滤`() {
        assertTrue(Logger.shouldLog(Logger.Level.ERROR, Logger.Level.INFO))
        assertTrue(Logger.shouldLog(Logger.Level.INFO, Logger.Level.INFO))
        assertTrue(!Logger.shouldLog(Logger.Level.DEBUG, Logger.Level.INFO))
        assertTrue(!Logger.shouldLog(Logger.Level.ERROR, Logger.Level.NONE))
    }

    @Test
    fun `级别优先级递增`() {
        val levels = listOf(
            Logger.Level.VERBOSE, Logger.Level.DEBUG, Logger.Level.INFO,
            Logger.Level.WARN, Logger.Level.ERROR,
        )
        levels.zipWithNext().forEach { (a, b) ->
            assertTrue("${a.name} 应低于 ${b.name}", a.priority < b.priority)
        }
        assertTrue(Logger.Level.ERROR.priority < Logger.Level.NONE.priority)
    }

    @Test
    fun `默认 tag 与容器日志一致`() {
        assertEquals("OpenGBoxTrace", Logger.TAG)
    }

    // ---------------------------------------------------------------- event bus

    @Test
    fun `按事件名订阅只收到对应事件`() {
        EngineEventBus.clear()
        val got = ArrayList<String>()
        EngineEventBus.subscribe(EngineEvent.StubActivityCreated("x", true).name) { got += it.name }
        EngineEventBus.publish(EngineEvent.StubActivityCreated("x", true))
        EngineEventBus.publish(EngineEvent.StubServiceBound("y", true))
        assertEquals(listOf("stub.activity.created"), got)
    }

    @Test
    fun `全局订阅收到全部事件`() {
        EngineEventBus.clear()
        val got = ArrayList<String>()
        EngineEventBus.subscribe(null) { got += it.name }
        EngineEventBus.publish(EngineEvent.GuestLaunched("com.a", ":g1", 100))
        EngineEventBus.publish(EngineEvent.GuestCrashed("com.a", "NPE"))
        assertEquals(listOf("guest.launched", "guest.crashed"), got)
    }

    @Test
    fun `监听器异常被隔离`() {
        EngineEventBus.clear()
        val got = ArrayList<String>()
        EngineEventBus.subscribe(null) { throw IllegalStateException("boom") }
        EngineEventBus.subscribe(null) { got += it.name }

        val errors = EngineEventBus.publish(EngineEvent.GuestLaunched("com.a", ":g2", 200))
        assertEquals(1, errors.size)
        assertEquals(1, got.size)
    }

    @Test
    fun `退订后不再收到`() {
        EngineEventBus.clear()
        var count = 0
        val listener = EngineEventBus.Listener { count++ }
        EngineEventBus.subscribe(null, listener)
        EngineEventBus.publish(EngineEvent.GuestCrashed("x", "r"))
        EngineEventBus.unsubscribe(listener)
        EngineEventBus.publish(EngineEvent.GuestCrashed("x", "r"))
        assertEquals(1, count)
        assertEquals(0, EngineEventBus.listenerCount())
    }
}
