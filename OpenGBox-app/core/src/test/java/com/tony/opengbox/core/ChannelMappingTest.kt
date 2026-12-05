package com.tony.opengbox.core

import com.tony.opengbox.core.engine.systemservice.ChannelMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知渠道映射（guest 渠道 → 宿主渠道）。
 *
 * 映射错了的后果：两个应用的 `default` 渠道在宿主里撞成一个（用户改一个、另一个跟着变），
 * 或者 id 超长被系统拒绝（通知直接发不出去）。
 */
class ChannelMappingTest {

    @Test
    fun `宿主渠道 id 带包名与前缀`() {
        val id = ChannelMapping.hostId("com.google.android.gms", "chat")
        assertTrue("应以 g: 开头：$id", id.startsWith(ChannelMapping.PREFIX))
        assertTrue("应包含包名：$id", id.contains("com.google.android.gms"))
        assertTrue("应包含渠道：$id", id.endsWith(":chat"))
    }

    @Test
    fun `不同应用的同名渠道不会撞车`() {
        val a = ChannelMapping.hostId("com.a", "default")
        val b = ChannelMapping.hostId("com.b", "default")
        assertFalse(a == b)
    }

    @Test
    fun `非法字符被替换且长度受限`() {
        val id = ChannelMapping.hostId("com.app", "chan nel/with#bad?chars")
        assertFalse("不应含空格：$id", id.contains(' '))
        assertFalse("不应含 #：$id", id.contains('#'))
        assertTrue("不应过长：${id.length}", id.length <= 120)
        // 超长输入也要截断到上限内
        val longId = ChannelMapping.hostId("com.app", "x".repeat(500))
        assertTrue("超长渠道应被截断：${longId.length}", longId.length <= 120)
    }

    @Test
    fun `importance 合法性判定`() {
        (0..5).forEach { assertTrue("$it 应合法", ChannelMapping.plausibleImportance(it)) }
        listOf(-1, 6, 99, Int.MIN_VALUE).forEach {
            assertFalse("$it 不应合法", ChannelMapping.plausibleImportance(it))
        }
    }

    @Test
    fun `渠道名兜底与拼接`() {
        assertEquals("微信 通知", ChannelMapping.displayName("微信", ""))
        assertEquals("微信 通知", ChannelMapping.displayName("微信", null))
        assertEquals("微信 · 消息", ChannelMapping.displayName("微信", "消息"))
        // 应用名已经出现在渠道名里时不再重复拼
        assertEquals("微信消息", ChannelMapping.displayName("微信", "微信消息"))
        assertEquals("微信 通知", ChannelMapping.displayName("微信", "   "))
    }

    @Test
    fun `同一输入映射稳定`() {
        val first = ChannelMapping.hostId("com.app", "chat")
        repeat(5) { assertEquals(first, ChannelMapping.hostId("com.app", "chat")) }
    }
}
