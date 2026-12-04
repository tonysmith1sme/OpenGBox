package com.tony.opengbox.core

import com.tony.opengbox.core.engine.server.proxy.ServerProxyConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 服务端代理路由（R16，对应 GBox `server/proxy` 的 3 个类）。
 *
 * 这段错了的后果：把非容器应用的 Provider 请求揽进容器（系统直接报权限/找不到），
 * 或者把容器的请求漏给系统（guest 查自己的 Provider 失败）。
 */
class ServerProxyConfigTest {

    private val containers = setOf("com.a", "com.b", "com.a#2")

    @Test
    fun `权威名反推包名`() {
        assertEquals("com.a", ServerProxyConfig.ownerPackage("com.a.provider"))
        assertEquals("com.a.b", ServerProxyConfig.ownerPackage("com.a.b.provider"))
        assertNull(ServerProxyConfig.ownerPackage("noDot"))
        assertNull(ServerProxyConfig.ownerPackage(""))
    }

    @Test
    fun `容器内应用的权威名由 Provider Host 承接且按实例隔离`() {
        val d = ServerProxyConfig.decide("com.a.provider", containers, "com.a")
        assertEquals(ServerProxyConfig.Route.PROVIDER, d.route)
        assertTrue(d.instanceIsolated)
        assertEquals("com.a", d.packageName)
    }

    @Test
    fun `容器外权威名交回系统`() {
        val d = ServerProxyConfig.decide("com.other.provider", containers, "com.a")
        assertEquals(ServerProxyConfig.Route.SYSTEM, d.route)
        assertFalse(d.instanceIsolated)
    }

    @Test
    fun `无权威名时按 guest 包判断`() {
        val inContainer = ServerProxyConfig.decide(null, containers, "com.b")
        assertEquals(ServerProxyConfig.Route.PROVIDER, inContainer.route)
        assertEquals("com.b", inContainer.packageName)

        val outside = ServerProxyConfig.decide(null, containers, "com.zzz")
        assertEquals(ServerProxyConfig.Route.SYSTEM, outside.route)
    }

    @Test
    fun `未知包名交回系统`() {
        assertEquals(ServerProxyConfig.Route.SYSTEM, ServerProxyConfig.decide(null, containers, null).route)
        assertEquals(ServerProxyConfig.Route.SYSTEM, ServerProxyConfig.decide(null, containers, "").route)
    }

    @Test
    fun `摘要包含路由与隔离信息`() {
        val text = ServerProxyConfig.summary(ServerProxyConfig.decide("com.a.provider", containers, "com.a"))
        assertTrue(text.contains("PROVIDER"))
        assertTrue(text.contains("isolated=true"))
    }
}
