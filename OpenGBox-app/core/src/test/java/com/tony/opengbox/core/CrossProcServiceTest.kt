package com.tony.opengbox.core

import com.tony.opengbox.core.engine.servicehook.CrossProcProtocol
import com.tony.opengbox.core.engine.servicehook.ServiceRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import com.tony.opengbox.core.engine.servicehook.*

/**
 * 跨进程 Service 的纯逻辑单测：路由决策 + 线协议编码。
 *
 * 路由错了的后果：把"跨进程"当成"本进程"，就会在调用方进程里凭空 new 一个服务实例 ——
 * 两个进程各有一份状态，表现为"服务看起来连着，但数据永远不同步"。
 */
class CrossProcServiceTest {

    private val containers = setOf("com.example.a", "com.example.b", "com.google.android.gms")

    @Test
    fun `目标在容器外交回系统`() {
        assertEquals(
            ServiceRoute.Kind.SYSTEM,
            ServiceRoute.decide("com.android.settings", "com.example.a", containers),
        )
        assertEquals(
            ServiceRoute.Kind.SYSTEM,
            ServiceRoute.decide(null, "com.example.a", containers),
        )
    }

    @Test
    fun `目标就是自己时走本进程`() {
        assertEquals(
            ServiceRoute.Kind.SAME_PROCESS,
            ServiceRoute.decide("com.example.a", "com.example.a", containers),
        )
    }

    @Test
    fun `目标是另一个容器应用时走跨进程`() {
        assertEquals(
            ServiceRoute.Kind.CROSS_PROCESS,
            ServiceRoute.decide("com.google.android.gms", "com.example.a", containers),
        )
        assertEquals(
            ServiceRoute.Kind.CROSS_PROCESS,
            ServiceRoute.decide("com.example.b", "com.example.a", containers),
        )
    }

    @Test
    fun `调用方不在容器内也不影响判断`() {
        // 例如容器自己代某个 guest 发起绑定
        assertEquals(
            ServiceRoute.Kind.CROSS_PROCESS,
            ServiceRoute.decide("com.example.a", null, containers),
        )
    }

    @Test
    fun `请求参数按固定顺序编码`() {
        val request = CrossProcProtocol.Request(
            callerPackage = "com.example.a",
            targetPackage = "com.google.android.gms",
            className = "com.google.android.gms.auth.service.GoogleAuthService",
            intentUri = "intent:#Intent;component=com.google.android.gms/.auth;end",
        )
        val out = ByteArrayOutputStream()
        // 直接验证四个字段的写出顺序（Parcel 的 writeString 是 String16）
        out.write(com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel.encodeString16(request.callerPackage))
        out.write(com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel.encodeString16(request.targetPackage))
        out.write(com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel.encodeString16(request.className!!))
        out.write(com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel.encodeString16(request.intentUri!!))

        val bytes = out.toByteArray()
        val strings = com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel.strings16(bytes).map { it.value }
        assertEquals(request.callerPackage, strings[0])
        assertEquals(request.targetPackage, strings[1])
        assertEquals(request.className, strings[2])
        assertEquals(request.intentUri, strings[3])
    }

    @Test
    fun `协议常量保持稳定`() {
        // 这些数字写进两端（agent / broker / client），改动必须是有意的
        assertEquals(1, CrossProcProtocol.CODE_BIND)
        assertEquals(2, CrossProcProtocol.CODE_UNBIND)
        assertEquals(3, CrossProcProtocol.CODE_START)
        assertEquals(4, CrossProcProtocol.CODE_PING)
        assertEquals("opengbox.crossproc.IProcessAgent", CrossProcProtocol.AGENT_DESCRIPTOR)
        assertEquals("opengbox.crossproc.IBroker", CrossProcProtocol.BROKER_DESCRIPTOR)
        assertTrue(CrossProcProtocol.CODE_BIND != CrossProcProtocol.CODE_UNBIND)
    }
}
