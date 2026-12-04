package com.tony.opengbox.core

import com.tony.opengbox.core.engine.extension.push.HmsAvailability
import com.tony.opengbox.core.engine.extension.push.HmsTransport
import com.tony.opengbox.core.engine.extension.push.LoopbackTransport
import com.tony.opengbox.core.engine.extension.push.PushGateway
import com.tony.opengbox.core.engine.extension.push.PushMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 推送网关与华为通道可用性判定（纯逻辑）。 */
class PushGatewayTest {

    private fun status(core: Boolean, agc: Boolean) =
        HmsAvailability.check({ core }, { agc })

    @Test
    fun `缺 HMS Core 时明确报缺什么`() {
        val s = status(core = false, agc = true)
        assertFalse(s.usable)
        assertTrue(s.note.contains("HMS Core"))
    }

    @Test
    fun `缺 AGC 配置时明确报缺什么`() {
        val s = status(core = true, agc = false)
        assertFalse(s.usable)
        assertTrue(s.note.contains("agconnect-services.json"))
    }

    @Test
    fun `两者都缺时同时提示`() {
        val s = status(core = false, agc = false)
        assertFalse(s.usable)
        assertTrue(s.note.contains("HMS Core") && s.note.contains("AGC"))
    }

    @Test
    fun `条件齐备才 usable`() {
        assertTrue(status(core = true, agc = true).usable)
        // 旧包名 com.huawei.hms 也算装了 HMS Core
        assertTrue(HmsAvailability.check({ it == "com.huawei.hms" }, { true }).usable)
    }

    @Test
    fun `条件不满足时不假装能推`() {
        val transport = HmsTransport(availability = status(core = false, agc = false))
        var called = false
        val started = transport.start { called = true }
        assertFalse(started)
        assertFalse(called)
        assertTrue(transport.statusNote.contains("HMS Core"))
    }

    @Test
    fun `条件满足但未接 SDK 时如实说明`() {
        val transport = HmsTransport(availability = status(core = true, agc = true))
        assertFalse(transport.start { })
        assertTrue(transport.statusNote.contains("Push Kit"))
    }

    @Test
    fun `网关分别记录成功与失败`() {
        val loopback = LoopbackTransport()
        val hms = HmsTransport(availability = status(core = false, agc = false))
        var received: PushMessage? = null
        val gateway = PushGateway(listOf(loopback, hms)) { received = it }

        val summary = gateway.startAll()
        assertEquals(listOf("loopback"), summary.started)
        assertTrue(summary.failed.containsKey("hms"))
        assertEquals(setOf("loopback"), gateway.activeIds())

        loopback.emit(PushMessage("com.example.app", "标题", "正文"))
        assertEquals("标题", received?.title)

        gateway.stopAll()
        assertTrue(gateway.activeIds().isEmpty())
    }
}
