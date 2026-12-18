package com.tony.opengbox.core

import com.tony.opengbox.core.engine.systemservice.WorkInProgress
import org.junit.Assert.*
import org.junit.Test

class JobWorkProgressTest {
    @Test fun noMoreItemsDoesNotMeanTheGuestFinishedItsWork() {
        val queue = WorkInProgress()
        assertFalse(queue.dequeued(false))
        assertFalse(queue.dequeued(false))
        assertFalse(queue.dequeued(true))
        queue.completed()
        assertFalse(queue.dequeued(true))
        queue.completed()
        assertTrue(queue.dequeued(true))
    }
}
