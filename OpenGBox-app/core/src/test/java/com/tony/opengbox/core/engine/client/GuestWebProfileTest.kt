package com.tony.opengbox.core.engine.client

import org.junit.Assert.*
import org.junit.Test

class GuestWebProfileTest {
    @Test fun keepExistingPrimaryDataDirectory() {
        for (name in listOf(null, "", " ", "test.app")) {
            assertNull(GuestWebProfile.secondarySuffix("test.app#2", "test.app", name))
        }
    }

    @Test fun stableAcrossSlotChangesAndScopedToProcessAndCopy() {
        fun suffix(owner: String, process: String) =
            requireNotNull(GuestWebProfile.secondarySuffix(owner, "test.app", process))
        val first = suffix("test.app", "test.app:web")
        assertEquals(first, suffix("test.app", "test.app:web"))
        assertTrue(first.matches(Regex("ogb_[a-f0-9]{32}")))
        assertNotEquals(first, suffix("test.app#2", "test.app:web"))
        assertNotEquals(first, suffix("user:1/test.app", "test.app:web"))
        assertNotEquals(first, suffix("test.app", "test.app_web"))
        assertFalse(suffix("user:1/test.app", "other/process").contains('/'))
    }
}
