package com.tony.opengbox.core

import com.tony.opengbox.core.engine.systemservice.NotificationExtras
import com.tony.opengbox.core.engine.systemservice.PendingIntentRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知 / PendingIntent 回到容器这条路的关键判定。
 *
 * 这两处错了的后果是"点了通知什么也不发生"，而且在日志里很难看出来 ——
 * 所以把"该不该改写""带哪些 extra"都抽成纯函数来测。
 */
class NotificationRoutingTest {

    private val containers = setOf("com.google.android.gms", "com.android.vending")

    @Test
    fun `容器内的组件会被改写`() {
        assertEquals(
            "com.google.android.gms",
            PendingIntentRoute.guestPackage("com.google.android.gms", null, containers),
        )
        // 只有 package 没有 component 时也认（隐式 Intent 的常见形态）
        assertEquals(
            "com.android.vending",
            PendingIntentRoute.guestPackage(null, "com.android.vending", containers),
        )
    }

    @Test
    fun `容器外的组件放行`() {
        assertNull(PendingIntentRoute.guestPackage("com.android.chrome", null, containers))
        assertNull(PendingIntentRoute.guestPackage(null, null, containers))
        // 宿主自己（例如我们自己的 PendingIntent）不能被改写
        assertNull(PendingIntentRoute.guestPackage("com.tony.opengbox", null, containers))
    }

    @Test
    fun `改写 extra 带齐路由与原 Intent`() {
        val extras = PendingIntentRoute.extras(
            guestPackage = "com.google.android.gms",
            componentClass = "com.google.android.gms.auth.SignInActivity",
            originalUri = "intent:#Intent;component=com.google.android.gms/.X;end",
            slot = 3,
            instance = 2,
        )
        assertEquals("com.google.android.gms", extras[PendingIntentRoute.KEY_PACKAGE])
        assertEquals("com.google.android.gms.auth.SignInActivity", extras[PendingIntentRoute.KEY_COMPONENT])
        assertTrue(extras[PendingIntentRoute.KEY_ORIGINAL_URI].toString().contains("SignInActivity").not())
        assertEquals(3, extras[PendingIntentRoute.KEY_SLOT])
        assertEquals(2, extras[PendingIntentRoute.KEY_INSTANCE])
        assertEquals(true, extras[PendingIntentRoute.KEY_FROM_PENDING_INTENT])
    }

    @Test
    fun `没有组件类或原 Intent 时不塞空值`() {
        val extras = PendingIntentRoute.extras(
            guestPackage = "com.google.android.gms",
            componentClass = null,
            originalUri = null,
            slot = 1,
            instance = 1,
        )
        assertTrue(PendingIntentRoute.KEY_COMPONENT !in extras)
        assertTrue(PendingIntentRoute.KEY_ORIGINAL_URI !in extras)
    }

    @Test
    fun `通知点击 extra 与 PendingIntent 改写用同一套键`() {
        // 键名对不上就会变成"点了通知只打开首页"，且没有任何报错
        val withIntent = NotificationExtras.containerExtras("com.google.android.gms", "intent:#Intent;end")
        assertEquals("com.google.android.gms", withIntent[PendingIntentRoute.KEY_PACKAGE])
        assertTrue(withIntent.containsKey(PendingIntentRoute.KEY_ORIGINAL_URI))
        assertEquals(true, withIntent[PendingIntentRoute.KEY_FROM_PENDING_INTENT])

        val withoutIntent = NotificationExtras.containerExtras("com.google.android.gms")
        assertTrue(PendingIntentRoute.KEY_ORIGINAL_URI !in withoutIntent)
        // 空串也要当成"没有目标"
        val blank = NotificationExtras.containerExtras("com.google.android.gms", "  ")
        assertTrue(PendingIntentRoute.KEY_ORIGINAL_URI !in blank)
    }
}
