package com.tony.opengbox.core

import com.tony.opengbox.core.engine.server.virtualservice.ActivityResultRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Activity 结果回传路由（R22，对应 GBox server/virtualservice 里独立的 Result 回传类）。
 *
 * 错的后果很具体：不同 guest 实例的 requestCode 撞号 → 结果投给错的页面（串数据），
 * 或页面已销毁仍投递 → 崩溃/无效回调。
 */
class ActivityResultRouterTest {

    @Test
    fun `全局编号从 BASE 开始且不重复`() {
        val r = ActivityResultRouter()
        val a = r.register("com.a", 1)
        val b = r.register("com.a", 1)
        assertEquals(ActivityResultRouter.BASE, a)
        assertEquals(ActivityResultRouter.BASE + 1, b)
    }

    @Test
    fun `两个实例相同的 guest requestCode 拿到不同全局编号`() {
        val r = ActivityResultRouter()
        val a = r.register("com.a", 7)
        val b = r.register("com.a#2", 7)
        assertTrue(a != b)
        assertEquals("com.a", r.resolve(a)?.instanceKey)
        assertEquals("com.a#2", r.resolve(b)?.instanceKey)
        assertEquals(7, r.resolve(b)?.guestRequestCode)
    }

    @Test
    fun `消费后不可重复投递`() {
        val r = ActivityResultRouter()
        val code = r.register("com.a", 3)
        assertNotNull(r.consume(code))
        assertNull(r.consume(code))
        assertEquals(0, r.size())
    }

    @Test
    fun `丢弃实例只清该实例的待回传`() {
        val r = ActivityResultRouter()
        r.register("com.a", 1)
        r.register("com.a", 2)
        r.register("com.a#2", 1)
        assertEquals(2, r.dropInstance("com.a"))
        assertEquals(1, r.size())
    }

    @Test
    fun `未登记的全局编号解析为空`() {
        assertNull(ActivityResultRouter().resolve(12345))
    }

    @Test
    fun `清空后编号重新从 BASE 开始`() {
        val r = ActivityResultRouter()
        r.register("com.a", 1)
        r.clear()
        assertEquals(0, r.size())
        assertEquals(ActivityResultRouter.BASE, r.register("com.a", 1))
    }

    @Test
    fun `只有 RESULT_OK 转发 data`() {
        assertTrue(ActivityResultRouter.shouldForwardData(-1))
        assertFalse(ActivityResultRouter.shouldForwardData(0))
        assertEquals(0, ActivityResultRouter.normalizeResultCode(0))
    }
}
