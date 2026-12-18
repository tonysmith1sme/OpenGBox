package com.tony.opengbox.core

import com.tony.opengbox.core.engine.proxy.ProcessSlotTable
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.tony.opengbox.core.engine.proxy.*

/**
 * 进程独占分配表（纯逻辑）。
 *
 * 这段错了的后果：两个 guest 挤进同一个 `:gN` —— native hook 集合变成共享的，
 * 也就是"进程里还有别的应用"，这正是本轮要消除的检测面。
 */
class ProcessSlotTableTest {
    @Test fun exclusiveReceiverAllocationCannotDisplaceOrShareAnotherProcess() {
        val table = ProcessSlotTable(2)
        assertEquals(1, table.assignExclusive("a"))
        assertEquals(2, table.assignExclusive("a@process:a:background"))
        assertEquals(2, table.assignExclusive("a@process:a:background"))
        val full = table.snapshot()
        assertNull(table.assignExclusive("b"))
        assertEquals(full, table.snapshot())
        table.restore(mapOf("a" to 1, "b" to 1))
        assertNull(table.assignExclusive("a"))
        assertEquals(2, table.assignExclusive("c"))
    }


    @Test
    fun `首次分配独占且按 hint 落位`() {
        val table = ProcessSlotTable(count = 4)
        val (index, exclusive) = table.assign("com.a", hint = 2)
        assertEquals(2, index)
        assertTrue(exclusive)
        assertTrue(table.isExclusive("com.a"))
    }

    @Test
    fun `同一实例重复分配结果不变`() {
        val table = ProcessSlotTable(count = 4)
        val first = table.assign("com.a", hint = 1)
        val second = table.assign("com.a", hint = 3)
        assertEquals(first, second)
        assertEquals(1, table.size())
    }

    @Test
    fun `hint 被占用时让位到空闲进程`() {
        val table = ProcessSlotTable(count = 4)
        table.assign("com.a", hint = 1)
        val (index, exclusive) = table.assign("com.b", hint = 1)
        assertEquals(2, index)
        assertTrue(exclusive)
    }

    @Test
    fun `同一包的相邻实例一定落不同进程`() {
        val table = ProcessSlotTable(count = 4)
        val a1 = table.assign("com.a", hint = SlotProcesses.indexForInstance(1)).first
        val a2 = table.assign("com.a#2", hint = SlotProcesses.indexForInstance(2)).first
        assertTrue(a1 != a2)
        assertTrue(table.isExclusive("com.a"))
        assertTrue(table.isExclusive("com.a#2"))
    }

    @Test fun releasedLiveProcessCannotBeReusedEvenWithIdenticalKey() {
        val table = ProcessSlotTable(2)
        val live = mutableSetOf(1)
        table.assign("older", 1)
        table.release("older")
        assertEquals(2, table.assignExclusive("a", 1) { it !in live })
        assertNull(table.assignExclusive("b") { it !in live })
        live.clear()
        assertEquals(1, table.assignExclusive("b") { it !in live })
        assertNull(table.assignExclusive("c"))
        assertTrue(table.isExclusive("a") && table.isExclusive("b"))
        table.release("b")
        live.add(1)
        assertNull(table.assignExclusive("b") { it !in live })
    }

    @Test fun uninstallDropsOnlyTheSelectedInstanceAndItsChildProcesses() {
        val table = ProcessSlotTable()
        val keys = listOf("a", "a@process:a:s", "a#2", "a#2@process:a:p", "user:1/a", "ab")
        keys.forEach { table.assignExclusive(it) }
        table.releaseInstance("a")
        assertEquals(keys.drop(2), table.snapshot().keys.toList())
        table.releaseInstance("a#2")
        assertEquals(keys.drop(4), table.snapshot().keys.toList())
    }
    @Test
    fun `释放后进程可复用`() {
        val table = ProcessSlotTable(count = 2)
        val (index, _) = table.assign("com.a", hint = 1)
        table.release("com.a")
        assertNull(table.indexOf("com.a"))
        val again = table.assign("com.b", hint = 1)
        assertEquals(index, again.first)
        assertTrue(again.second)
    }

    @Test
    fun `恢复持久化内容会忽略非法下标`() {
        val table = ProcessSlotTable(count = 3)
        table.restore(mapOf("com.a" to 2, "com.b" to 99, "com.c" to 0))
        assertEquals(2, table.indexOf("com.a"))
        assertNull(table.indexOf("com.b"))
        assertNull(table.indexOf("com.c"))
    }

    @Test
    fun `进程数是 64 且实例号与进程一一对应`() {
        assertEquals(64, SlotProcesses.COUNT)
        assertEquals(":g1", SlotProcesses.processName(1))
        assertEquals(":g64", SlotProcesses.processName(64))
        assertEquals(
            "com.tony.opengbox.core.engine.proxy.Slot64Activity",
            SlotProcesses.activityClassName(64),
        )
        assertEquals(
            "com.tony.opengbox.core.engine.servicehook.SlotService64",
            SlotProcesses.serviceClassName(64),
        )
        // 64 个实例各占一个进程，65 号才回绕
        assertEquals(1, SlotProcesses.indexForInstance(65))
    }
}
