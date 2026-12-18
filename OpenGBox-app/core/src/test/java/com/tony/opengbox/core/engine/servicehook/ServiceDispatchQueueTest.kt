package com.tony.opengbox.core.engine.servicehook

import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test

class ServiceDispatchQueueTest {
    private val ready = ArrayDeque<Runnable>()
    private val queue = ServiceDispatchQueue(Executor { ready.addLast(it) })
    private val target = ServiceDispatchQueue.Target(0, "probe", 1, null)

    @Test fun aStopCanFollowAStartBeforeTheWorkerGetsItsSlot() {
        val worker = target.copy(process = "probe:worker")
        assertFalse(queue.hasPending(worker))
        queue.execute(worker) { assertTrue(queue.hasPending(worker)) }
        assertTrue(queue.hasPending(worker))
        assertFalse(queue.hasPending(target))
        queue.execute(worker) { assertTrue(queue.hasPending(worker)) }
        ready.removeFirst().run()
        assertTrue(queue.hasPending(worker))
        ready.removeFirst().run()
        assertFalse(queue.hasPending(worker))
    }

    @Test fun serializeExactlyOneDestination() {
        val order = arrayListOf<String>()
        queue.execute(target) { order += "bind" }
        queue.execute(target.copy()) { order += "start" }
        queue.execute(target) { order += "unbind" }
        val others = listOf(target.copy(user = 1), target.copy(pkg = "other"),
            target.copy(instance = 2), target.copy(process = "probe:worker"))
        others.forEachIndexed { i, other -> queue.execute(other) { order += "other$i" } }
        assertEquals(5, ready.size)
        while (ready.isNotEmpty()) ready.removeFirst().run()
        assertEquals(listOf("bind", "other0", "other1", "other2", "other3", "start", "unbind"), order)
    }

    @Test fun exceptionAndReentrantSchedulingCannotStrandUnbind() {
        val called = arrayListOf<Int>()
        queue.execute(target) {
            queue.execute(target) { called += 2 }
            error("expected")
        }
        queue.execute(target) { called += 1 }
        assertTrue(runCatching { ready.removeFirst().run() }.isFailure)
        while (ready.isNotEmpty()) ready.removeFirst().run()
        queue.execute(target) { called += 3 }
        ready.removeFirst().run()
        assertEquals(listOf(1, 2, 3), called)
        assertTrue(ready.isEmpty())
    }
}
