package com.tony.opengbox.core

import com.tony.opengbox.core.engine.server.customservice.GuestServiceRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * guest 服务登记表（R14，对应 GBox `server/customservice` 那 10 个类里的状态管理）。
 *
 * 这段错了的后果：bind/unbind 计数失衡 → 服务永不销毁（内存泄漏）或过早销毁
 * （调用方拿到死 binder）。真机上表现为"用一会儿就断"或"退不干净"。
 */
class GuestServiceRegistryTest {

    private fun registry() = GuestServiceRegistry()

    @Test
    fun `stopping started ownership preserves bound clients until final unbind`() {
        val r = registry()
        r.onStart("com.a", "Svc")
        r.onBind("com.a", "Svc")
        assertFalse(r.onStopStarted("com.a", "Svc"))
        assertFalse(r.find("com.a", "Svc")!!.started)
        assertEquals(GuestServiceRegistry.State.BOUND, r.find("com.a", "Svc")!!.state)
        assertTrue(r.onUnbind("com.a", "Svc"))
        assertEquals(GuestServiceRegistry.State.STOPPED, r.find("com.a", "Svc")!!.state)
        assertFalse(r.onStopStarted("com.a", "Missing"))
    }

    @Test
    fun `started service returns to started state after final client leaves`() {
        val r = registry()
        r.onStart("com.a", "Svc")
        r.onBind("com.a", "Svc")
        r.onBind("com.a", "Svc")
        assertFalse(r.onUnbind("com.a", "Svc"))
        assertEquals(GuestServiceRegistry.State.BOUND, r.find("com.a", "Svc")?.state)
        assertFalse(r.onUnbind("com.a", "Svc"))
        assertEquals(0, r.find("com.a", "Svc")?.connections)
        assertEquals(GuestServiceRegistry.State.STARTED, r.find("com.a", "Svc")?.state)
    }

    @Test
    fun `bind 计数与状态`() {
        val r = registry()
        val e1 = r.onBind("com.a", "Svc")
        assertEquals(1, e1.connections)
        assertEquals(GuestServiceRegistry.State.BOUND, e1.state)
        val e2 = r.onBind("com.a", "Svc")
        assertEquals(2, e2.connections)
        assertEquals(1, r.size())
    }

    @Test
    fun `连接归零且未 start 时可销毁`() {
        val r = registry()
        r.onBind("com.a", "Svc")
        assertTrue(r.onUnbind("com.a", "Svc"))
        assertEquals(GuestServiceRegistry.State.STOPPED, r.find("com.a", "Svc")?.state)
    }

    @Test
    fun `已 start 的服务解绑后不销毁`() {
        val r = registry()
        r.onStart("com.a", "Svc")
        assertFalse(r.onUnbind("com.a", "Svc"))
        assertEquals(GuestServiceRegistry.State.STARTED, r.find("com.a", "Svc")?.state)
    }

    @Test
    fun `未登记的解绑返回 false`() {
        assertFalse(registry().onUnbind("com.a", "Nope"))
    }

    @Test
    fun `多开实例互不干扰`() {
        val r = registry()
        r.onBind("com.a", "Svc")
        r.onBind("com.a#2", "Svc")
        assertEquals(1, r.forInstance("com.a").size)
        assertEquals(1, r.forInstance("com.a#2").size)
        assertEquals(2, r.size())
    }

    @Test
    fun `停止后从表中移除`() {
        val r = registry()
        r.onStart("com.a", "Svc")
        assertTrue(r.onStop("com.a", "Svc"))
        assertEquals(0, r.size())
        assertFalse(r.onStop("com.a", "Svc"))
    }

    @Test
    fun `计数不会减成负数`() {
        val r = registry()
        r.onBind("com.a", "Svc")
        r.onUnbind("com.a", "Svc")
        r.onUnbind("com.a", "Svc")
        assertEquals(0, r.find("com.a", "Svc")?.connections)
    }

    @Test
    fun `前台服务状态可登记与撤销`() {
        // 前台通知的登记/撤销必须和服务状态同步：
        // 服务销毁却没撤通知 → 通知栏留下划不掉的常驻通知。
        val r = registry()
        r.onStart("com.a", "Svc")
        r.onForeground("com.a", "Svc", true)
        assertEquals(1, r.foregroundEntries().size)
        assertTrue(r.find("com.a", "Svc")!!.foreground)

        r.onForeground("com.a", "Svc", false)
        assertEquals(0, r.foregroundEntries().size)
        assertFalse(r.find("com.a", "Svc")!!.foreground)

        // 登记前台但服务没 start 过也要能记账（startForegroundService 的时序）
        r.onForeground("com.b", "Svc2", true)
        assertEquals(1, r.foregroundEntries().size)
        assertEquals("com.b", r.foregroundEntries().single().instanceKey)
    }
}
