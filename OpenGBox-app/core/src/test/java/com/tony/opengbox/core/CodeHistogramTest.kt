package com.tony.opengbox.core

import com.tony.opengbox.core.engine.systemservice.CodeHistogram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * transaction code 直方图（R12）。
 *
 * 语义化必须落到**具体 code** 上（`BinderTap` 的 handler 按 code 挂），
 * 没有直方图就只能猜 code —— 挂错方法会改坏别的调用，而且很难发现。
 */
class CodeHistogramTest {

    private fun histogram(): CodeHistogram = CodeHistogram().apply {
        repeat(10) { record("package", 3) }
        repeat(5) { record("package", 12) }
        record("package", 99)
        repeat(2) { record("location", 7) }
    }

    @Test
    fun `按服务统计总数与 code 数`() {
        val h = histogram()
        assertEquals(16, h.total("package"))
        assertEquals(3, h.codeCount("package"))
        assertEquals(2, h.total("location"))
        assertEquals(0, h.total("telephony"))
        assertEquals(18, h.grandTotal())
    }

    @Test
    fun `高频 code 降序返回`() {
        val top = histogram().top("package", 2)
        assertEquals(listOf(3, 12), top.map { it.code })
        assertEquals(listOf(10, 5), top.map { it.count })
    }

    @Test
    fun `同频时按 code 升序保持稳定`() {
        val h = CodeHistogram()
        h.record("user", 8)
        h.record("user", 2)
        assertEquals(listOf(2, 8), h.top("user").map { it.code })
    }

    @Test
    fun `未知服务返回空`() {
        assertTrue(histogram().top("nope").isEmpty())
        assertEquals(0, histogram().codeCount("nope"))
    }

    @Test
    fun `快照与摘要可读`() {
        val h = histogram()
        val snap = h.snapshot()
        assertEquals(10, snap["package"]?.get(3))
        assertTrue(h.summary().contains("package"))
        assertTrue(h.summary().contains("c3×10"))
    }

    @Test
    fun `清空后归零`() {
        val h = histogram()
        h.clear()
        assertEquals(0, h.grandTotal())
        assertTrue(h.summary().contains("暂无"))
    }
}
