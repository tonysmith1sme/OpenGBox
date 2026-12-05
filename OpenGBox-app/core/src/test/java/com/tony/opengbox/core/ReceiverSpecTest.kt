package com.tony.opengbox.core

import com.tony.opengbox.core.engine.context.GuestReceivers
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知按钮"后台语义"里的广播筛选。
 *
 * 这一段错了的表现很隐蔽：按钮点了、广播也发了，但接收器**不回调**（或者反过来，
 * 任何广播都打到它）。所以把匹配规则抽成纯数据来测。
 */
class ReceiverSpecTest {

    private fun spec(actions: Set<String>, schemes: Set<String> = emptySet()) =
        GuestReceivers.Spec(actions = actions, schemes = schemes)

    @Test
    fun `action 命中的广播会被投递`() {
        val s = spec(setOf("com.example.ACTION_REPLY"))
        assertTrue(s.matches("com.example.ACTION_REPLY", null))
        assertFalse(s.matches("com.example.ACTION_OTHER", null))
        // 没有 action 的 Intent 不投递（系统广播也要求 action）
        assertFalse(s.matches(null, null))
    }

    @Test
    fun `声明了 scheme 时 data 必须命中`() {
        val s = spec(setOf("com.example.OPEN"), setOf("https"))
        assertTrue(s.matches("com.example.OPEN", "https"))
        assertFalse(s.matches("com.example.OPEN", "http"))
        assertFalse(s.matches("com.example.OPEN", null))
    }

    @Test
    fun `没有声明 action 的筛选表不匹配任何广播`() {
        // 空 actions 表示"注册了但没有 action"：容器不做兜底投递，避免误触发
        val s = GuestReceivers.Spec()
        assertFalse(s.matches("com.example.ANY", null))
    }
}
