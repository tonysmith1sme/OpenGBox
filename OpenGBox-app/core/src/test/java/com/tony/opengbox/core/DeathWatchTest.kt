package com.tony.opengbox.core

import com.tony.opengbox.core.engine.servicehook.CrossProcProtocol
import com.tony.opengbox.core.engine.servicehook.DeathWatchRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.tony.opengbox.core.engine.servicehook.*

/**
 * 死亡观察登记表（纯逻辑）。
 *
 * 这段错了的后果：
 * - 重复通知 → 调用方收到两次 `onServiceDisconnected`，误以为自己被踢掉；
 * - 漏通知 → 应用一直拿着死 binder，表现为"服务超时不返回"。
 * 真机上这两种都很难复现，所以逻辑先钉死。
 */
class DeathWatchTest {

    /** 登记表只当 IBinder 是标识，测试里用 null 占位会 NPE，这里用最小实现。 */
    private fun notifier(): android.os.IBinder =
        object : android.os.Binder() {
            override fun getInterfaceDescriptor(): String = CrossProcProtocol.NOTIFIER_DESCRIPTOR
        }

    @Test
    fun `同一目标保留不同观察者`() {
        val registry = DeathWatchRegistry()
        val first = notifier()
        val second = notifier()

        registry.add(DeathWatchRegistry.Watch(3, "com.example.a", "Svc", first))
        registry.add(DeathWatchRegistry.Watch(3, "com.example.a", "Svc", second))

        registry.add(DeathWatchRegistry.Watch(3, "com.example.a", "Svc", second))
        assertEquals(2, registry.size())
        val dead = registry.takeDead(3)
        assertEquals(2, dead.size)
        assertTrue(dead.any { it.notifier === first })
        assertTrue(dead.any { it.notifier === second })
        assertEquals(0, registry.size())
    }

    @Test
    fun `不同进程互不影响`() {
        val registry = DeathWatchRegistry()
        registry.add(DeathWatchRegistry.Watch(1, "com.example.a", "Svc", notifier()))
        registry.add(DeathWatchRegistry.Watch(2, "com.example.b", "Svc", notifier()))

        val dead = registry.takeDead(1)
        assertEquals(1, dead.size)
        assertEquals("com.example.a", dead.single().targetPackage)
        assertEquals(1, registry.size())
    }

    @Test
    fun `可以主动注销`() {
        val registry = DeathWatchRegistry()
        val token = notifier()
        registry.add(DeathWatchRegistry.Watch(4, "com.example.a", "SvcA", token))
        registry.add(DeathWatchRegistry.Watch(4, "com.example.a", "SvcB", notifier()))

        assertTrue(registry.remove(4, "com.example.a", "SvcA", token))
        assertEquals(1, registry.size())
        // 已注销的再删一次返回 false
        assertFalse(registry.remove(4, "com.example.a", "SvcA", token))
    }

    @Test
    fun `进程死亡会清空该进程全部观察`() {
        val registry = DeathWatchRegistry()
        repeat(3) { registry.add(DeathWatchRegistry.Watch(5, "com.example.a", "Svc$it", notifier())) }
        assertEquals(3, registry.takeDead(5).size)
        assertEquals(0, registry.size())
    }

    @Test
    fun `className 为 null 也能登记`() {
        val registry = DeathWatchRegistry()
        registry.add(DeathWatchRegistry.Watch(6, "com.example.a", null, notifier()))
        assertEquals(1, registry.takeDead(6).size)
    }

    @Test
    fun `协议里新增的观察常量不与已有冲突`() {
        val codes = listOf(
            CrossProcProtocol.CODE_BIND,
            CrossProcProtocol.CODE_UNBIND,
            CrossProcProtocol.CODE_START,
            CrossProcProtocol.CODE_PING,
            CrossProcProtocol.CODE_WATCH,
            CrossProcProtocol.CODE_UNWATCH,
        )
        assertEquals(codes.size, codes.toSet().size)
        assertEquals("opengbox.crossproc.IDeathNotifier", CrossProcProtocol.NOTIFIER_DESCRIPTOR)
    }
}
