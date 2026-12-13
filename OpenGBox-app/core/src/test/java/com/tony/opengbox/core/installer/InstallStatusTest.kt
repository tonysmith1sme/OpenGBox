package com.tony.opengbox.core.installer

import org.junit.Assert.assertEquals
import org.junit.Test

class InstallStatusTest {
    @Test fun mapsLegacyGroupsAndKeepsUnknownFailuresGeneric() {
        val groups = mapOf(0 to listOf(1),
            3 to listOf(-115, -22, -21),
            7 to listOf(-113, -111, -17, -16, -14, -12, -9),
            5 to listOf(-112, -13, -10, -8, -7, -6, -5, -1),
            6 to listOf(-20, -19, -18, -4),
            4 to ((-109..-100).toList() + listOf(-26, -25, -24, -23, -15, -11, -3, -2)),
            1 to listOf(-110, -114, -116, 0, 999))
        groups.forEach { (expected, codes) -> codes.forEach { code ->
            assertEquals("legacy=$code", expected, InstallStatus.publicStatus(code))
        } }
    }
}
