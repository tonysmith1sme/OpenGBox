package com.tony.opengbox.core

import com.tony.opengbox.core.engine.systemservice.GuestIntentRouter
import com.tony.opengbox.core.engine.systemservice.IntentRoute
import com.tony.opengbox.core.engine.systemservice.IntentSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.tony.opengbox.core.engine.systemservice.*
import com.tony.opengbox.core.engine.proxy.*
/** 意图路由决策单测（多 Activity 的核心判断，纯逻辑）。 */
class GuestIntentRouterTest {

    private val host = "com.tony.opengbox"
    private val containers = setOf("com.example.chat", "com.example.bank")

    private fun route(spec: IntentSpec): IntentRoute =
        GuestIntentRouter.route(spec, containers, host)

    @Test
    fun `容器内组件转给代理页`() {
        val r = route(
            IntentSpec(
                componentPackage = "com.example.chat",
                componentClass = "com.example.chat.SettingsActivity",
                action = null,
                callingPackage = "com.example.chat",
            ),
        )
        assertTrue(r is IntentRoute.Guest)
        r as IntentRoute.Guest
        assertEquals("com.example.chat", r.guestPackage)
        assertEquals("com.example.chat.SettingsActivity", r.componentClass)
    }

    @Test
    fun `宿主自己的组件必须放行`() {
        val r = route(
            IntentSpec(
                componentPackage = host,
                componentClass = "$host.core.engine.proxy.ProxyActivity",
                action = null,
                callingPackage = host,
            ),
        )
        assertEquals(IntentRoute.PassThrough, r)
    }

    @Test
    fun `容器外组件放行`() {
        val r = route(
            IntentSpec(
                componentPackage = "com.android.settings",
                componentClass = "com.android.settings.Settings",
                action = null,
                callingPackage = "com.example.chat",
            ),
        )
        assertEquals(IntentRoute.PassThrough, r)
    }

    @Test
    fun `隐式意图放行（不猜是哪个 guest 发的）`() {
        val r = route(
            IntentSpec(
                componentPackage = null,
                componentClass = null,
                action = "android.intent.action.VIEW",
                callingPackage = "com.example.chat",
            ),
        )
        assertEquals(IntentRoute.PassThrough, r)
    }

    @Test
    fun `只指定包名不指定类时仍进容器`() {
        val r = route(
            IntentSpec(
                componentPackage = "com.example.bank",
                componentClass = null,
                action = "android.intent.action.MAIN",
                callingPackage = "com.example.bank",
            ),
        )
        assertTrue(r is IntentRoute.Guest)
        assertEquals(null, (r as IntentRoute.Guest).componentClass)
    }
}
