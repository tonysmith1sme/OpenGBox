package com.tony.opengbox.core

import com.tony.opengbox.core.engine.server.virtualservice.ActivityRelaunchPolicy
import com.tony.opengbox.core.engine.server.virtualservice.ActivityRelaunchPolicy.Action
import com.tony.opengbox.core.engine.server.virtualservice.ActivityRelaunchPolicy.LaunchMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 启动模式与重建策略（R23，对应 GBox server/virtualservice 的 Relaunch 处理）。
 *
 * 容器里系统看不到 guest 的 launchMode，必须由我们解释；解释错的后果是
 * "点两次开了两个页面"或"该复用却重建、页面状态丢失"。
 */
class ActivityRelaunchPolicyTest {

    @Test
    fun `launchMode 解析`() {
        assertEquals(LaunchMode.STANDARD, LaunchMode.of(0))
        assertEquals(LaunchMode.SINGLE_TOP, LaunchMode.of(1))
        assertEquals(LaunchMode.SINGLE_TASK, LaunchMode.of(2))
        assertEquals(LaunchMode.SINGLE_INSTANCE, LaunchMode.of(3))
        assertEquals(LaunchMode.SINGLE_TASK, LaunchMode.of("singleTask"))
        assertEquals(LaunchMode.STANDARD, LaunchMode.of(null))
    }

    @Test
    fun `standard 总是新建`() {
        val d = ActivityRelaunchPolicy.decide(LaunchMode.STANDARD, atTop = true, inStack = true)
        assertEquals(Action.NEW_INSTANCE, d.action)
        assertFalse(d.deliversNewIntent)
    }

    @Test
    fun `singleTop 在栈顶复用并回调 onNewIntent`() {
        val d = ActivityRelaunchPolicy.decide(LaunchMode.SINGLE_TOP, atTop = true, inStack = true)
        assertEquals(Action.REUSE_TOP, d.action)
        assertTrue(d.deliversNewIntent)
        assertFalse(d.clearsAbove)
    }

    @Test
    fun `singleTop 不在栈顶就新建`() {
        val d = ActivityRelaunchPolicy.decide(LaunchMode.SINGLE_TOP, atTop = false, inStack = true)
        assertEquals(Action.NEW_INSTANCE, d.action)
    }

    @Test
    fun `singleTask 在栈内清到它`() {
        val d = ActivityRelaunchPolicy.decide(LaunchMode.SINGLE_TASK, atTop = false, inStack = true)
        assertEquals(Action.CLEAR_TOP_AND_REUSE, d.action)
        assertTrue(d.clearsAbove)
        assertTrue(d.deliversNewIntent)
    }

    @Test
    fun `singleTask 不在栈内新建`() {
        assertEquals(
            Action.NEW_INSTANCE,
            ActivityRelaunchPolicy.decide(LaunchMode.SINGLE_TASK, atTop = false, inStack = false).action,
        )
    }

    @Test
    fun `singleInstance 复用不带动栈`() {
        val d = ActivityRelaunchPolicy.decide(LaunchMode.SINGLE_INSTANCE, atTop = false, inStack = true)
        assertEquals(Action.REUSE_EXISTING, d.action)
        assertFalse(d.clearsAbove)
        assertTrue(d.deliversNewIntent)
    }

    @Test
    fun `调用方禁止复用时一律新建`() {
        listOf(LaunchMode.SINGLE_TOP, LaunchMode.SINGLE_TASK, LaunchMode.SINGLE_INSTANCE).forEach { mode ->
            val d = ActivityRelaunchPolicy.decide(mode, atTop = true, inStack = true, allowReuse = false)
            assertEquals("$mode 应新建", Action.NEW_INSTANCE, d.action)
        }
    }
}
