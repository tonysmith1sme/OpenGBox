package com.tony.opengbox.core

import com.tony.opengbox.core.engine.gms.proxy.IntegrityApi
import com.tony.opengbox.core.engine.gms.proxy.IntegrityFinding
import com.tony.opengbox.core.engine.gms.proxy.IntegrityReport
import com.tony.opengbox.core.engine.gms.proxy.IntegrityStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntegrityTest {

    @Test
    fun `unknown strategy falls back to passthrough`() {
        assertEquals(IntegrityStrategy.PASSTHROUGH, IntegrityStrategy.from(null))
        assertEquals(IntegrityStrategy.PASSTHROUGH, IntegrityStrategy.from("nope"))
        assertEquals(IntegrityStrategy.REMOTE_ATTEST, IntegrityStrategy.from("remote"))
    }

    @Test
    fun `report without findings says so`() {
        val report = IntegrityReport("com.example", emptyList(), 1, 12)
        assertTrue(!report.hasAny)
        assertTrue(report.summary().contains("未发现"))
    }

    @Test
    fun `server verified report warns about verdict signing`() {
        val report = IntegrityReport(
            packageName = "com.example",
            findings = listOf(IntegrityFinding(IntegrityApi.PLAY_INTEGRITY, 3, listOf("com.google.android.play.core.integrity"))),
            scannedDexCount = 2,
            elapsedMs = 30,
        )
        assertTrue(report.hasAny)
        assertTrue(report.likelyServerVerified)
        assertTrue(report.summary().contains("服务端"))
    }

    @Test
    fun `key attestation alone is not server verified`() {
        val report = IntegrityReport(
            packageName = "com.example",
            findings = listOf(IntegrityFinding(IntegrityApi.KEY_ATTESTATION, 1, listOf("setAttestationChallenge"))),
            scannedDexCount = 1,
            elapsedMs = 5,
        )
        assertTrue(!report.likelyServerVerified)
    }
}
