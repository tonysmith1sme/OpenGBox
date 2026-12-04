package com.tony.opengbox.core

import com.tony.opengbox.core.runtime.SlotProcesses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 槽位 → 进程映射（GBox `:vlappXX` 的等价物）。
 *
 * 这段错了的表现很隐蔽：应用能起来，但**多个应用挤在同一个进程里**，
 * 于是崩溃互相拖累、静态状态互相污染 —— 只有真跑两个应用才会暴露，所以先钉死。
 */
class SlotProcessesTest {

    @Test
    fun `槽位按顺序映射到 1 到 8`() {
        assertEquals(1, SlotProcesses.indexFor(1))
        assertEquals(8, SlotProcesses.indexFor(8))
        assertEquals(1, SlotProcesses.indexFor(9))
        assertEquals(2, SlotProcesses.indexFor(10))
        assertEquals(8, SlotProcesses.indexFor(16))
    }

    @Test
    fun `非法槽位回落到 1`() {
        assertEquals(1, SlotProcesses.indexFor(0))
        assertEquals(1, SlotProcesses.indexFor(-3))
    }

    @Test
    fun `进程名与主进程区分`() {
        assertEquals(":g1", SlotProcesses.processName(1))
        assertEquals(":g8", SlotProcesses.processName(8))
        assertNull(SlotProcesses.processName(0))
    }

    @Test
    fun `入口页类名与声明一致`() {
        assertEquals(
            "com.tony.opengbox.core.runtime.Slot3Activity",
            SlotProcesses.activityClassName(3),
        )
        // 越界收敛，不会生成不存在的类名
        assertEquals(
            "com.tony.opengbox.core.runtime.Slot8Activity",
            SlotProcesses.activityClassName(99),
        )
    }

    @Test
    fun `识别 guest 进程名`() {
        assertTrue(SlotProcesses.isGuestProcess("com.tony.opengbox:g1"))
        assertTrue(SlotProcesses.isGuestProcess("com.tony.opengbox:g12"))
        assertFalse(SlotProcesses.isGuestProcess("com.tony.opengbox"))
        assertFalse(SlotProcesses.isGuestProcess("com.tony.opengbox:push"))
    }

    @Test
    fun `两个不同应用不会落进同一进程（前 8 个槽位）`() {
        val indices = (1..8).map { SlotProcesses.indexFor(it) }
        assertEquals(indices.size, indices.toSet().size)
    }
}
