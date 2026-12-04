package com.tony.opengbox.core

import com.tony.opengbox.core.engine.extension.access.AccessibilityConfig
import com.tony.opengbox.core.engine.extension.access.AccessibilityFilter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * guest 无障碍事件过滤（纯逻辑）。
 *
 * 为什么先钉这个：一次事件会被投递给所有已启用的 guest 服务，
 * 过滤不对就等于"把 A 应用的界面事件喂给了 B 应用的无障碍服务" —— 这是越界。
 */
class AccessibilityFilterTest {

    private val TYPE_WINDOW_STATE_CHANGED = 0x20
    private val TYPE_VIEW_CLICKED = 0x01
    private val TYPE_VIEW_TEXT_CHANGED = 0x10

    @Test
    fun `未声明事件类型时接受全部`() {
        val config = AccessibilityConfig(eventTypes = 0)
        assertTrue(AccessibilityFilter.accepts(config, TYPE_VIEW_CLICKED, "com.a"))
        assertTrue(AccessibilityFilter.accepts(config, TYPE_WINDOW_STATE_CHANGED, null))
    }

    @Test
    fun `只接受声明的事件类型`() {
        val config = AccessibilityConfig(eventTypes = TYPE_VIEW_CLICKED)
        assertTrue(AccessibilityFilter.accepts(config, TYPE_VIEW_CLICKED, "com.a"))
        assertFalse(AccessibilityFilter.accepts(config, TYPE_VIEW_TEXT_CHANGED, "com.a"))
    }

    @Test
    fun `按包名白名单过滤`() {
        val config = AccessibilityConfig(packageNames = listOf("com.target"))
        assertTrue(AccessibilityFilter.accepts(config, TYPE_VIEW_CLICKED, "com.target"))
        assertFalse(AccessibilityFilter.accepts(config, TYPE_VIEW_CLICKED, "com.other"))
        assertFalse(AccessibilityFilter.accepts(config, TYPE_VIEW_CLICKED, null))
    }

    @Test
    fun `包名前缀通配`() {
        val config = AccessibilityConfig(packageNames = listOf("com.target.*"))
        assertTrue(AccessibilityFilter.accepts(config, TYPE_VIEW_CLICKED, "com.target.plus"))
        assertFalse(AccessibilityFilter.accepts(config, TYPE_VIEW_CLICKED, "com.targetplus"))
    }

    @Test
    fun `星号通配接受任何来源`() {
        val config = AccessibilityConfig(packageNames = listOf("*"))
        assertTrue(AccessibilityFilter.accepts(config, TYPE_VIEW_CLICKED, "anything.at.all"))
    }

    @Test
    fun `类型与包名同时生效`() {
        val config = AccessibilityConfig(eventTypes = TYPE_VIEW_CLICKED, packageNames = listOf("com.target"))
        assertTrue(AccessibilityFilter.accepts(config, TYPE_VIEW_CLICKED, "com.target"))
        assertFalse(AccessibilityFilter.accepts(config, TYPE_VIEW_TEXT_CHANGED, "com.target"))
        assertFalse(AccessibilityFilter.accepts(config, TYPE_VIEW_CLICKED, "com.other"))
    }

    @Test
    fun `默认配置的掩码覆盖所有类型`() {
        assertTrue(AccessibilityFilter.accepts(AccessibilityConfig(), 0x7FFFFFFF, "com.a"))
        assertTrue(AccessibilityConfig.MASK_ALL != 0)
    }
}
