package com.tony.opengbox.core

import com.tony.opengbox.core.engine.gms.BrokerRequest
import com.tony.opengbox.core.engine.gms.BrokerRoute
import com.tony.opengbox.core.engine.gms.BrokerTable
import com.tony.opengbox.core.engine.gms.GmsBrokerStub
import com.tony.opengbox.core.engine.gms.proxy.CallbackProtocol
import com.tony.opengbox.core.engine.gms.proxy.CallbackShape
import com.tony.opengbox.core.engine.gms.proxy.ParcelRewriter
import com.tony.opengbox.core.engine.gms.proxy.RewriteRules
import com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * 完整性闭环的纯逻辑单测：身份改写 / 回包形状 / broker 解析。
 *
 * 全部基于手工构造的 parcel 字节，因此不需要真机。
 */
class IntegrityClosureTest {

    private fun int32(v: Int): ByteArray = ByteArray(4).also { b ->
        for (i in 0..3) b[i] = ((v ushr (8 * i)) and 0xFF).toByte()
    }

    // ------------------------------------------------------------ 身份改写

    @Test
    fun `uid 与等长包名会被改写`() {
        val bytes = ByteArrayOutputStream().apply {
            write(AidlParcel.encodeString16("com.tony.opengbox"))
            write(int32(10438)) // 容器给 guest 分配的 uid
            write(AidlParcel.encodeBinderObject(AidlParcel.BinderKind.LOCAL_STRONG, ref = 1))
            write(AidlParcel.encodeString16("bm9uY2U="))
        }.toByteArray()

        val rules = RewriteRules(
            intRules = mapOf(10438 to 10123),
            stringRules = mapOf("com.tony.opengbox" to "com.tony.opengbox2".take(16)),
        )
        val rewriter = ParcelRewriter()
        val plan = rewriter.plan(bytes, rules)

        assertEquals(1, plan.ints.size)
        assertEquals(10438, plan.ints.single().from)
        assertEquals(10123, plan.ints.single().to)
        // 包名长度不同 → 必须跳过（否则破坏布局）
        assertTrue(plan.strings.isEmpty())

        val patched = rewriter.apply(bytes, plan)
        assertEquals(10123, AidlParcel.intAt(patched, plan.ints.single().offset))
        // 原数组不受影响
        assertEquals(10438, AidlParcel.intAt(bytes, plan.ints.single().offset))
    }

    @Test
    fun `binder 槽位里的数值不会被误改`() {
        val bytes = ByteArrayOutputStream().apply {
            write(AidlParcel.encodeBinderObject(AidlParcel.BinderKind.LOCAL_STRONG, ref = 10438, cookie = 10438))
            write(int32(10438)) // 这一处才是真正的 uid
        }.toByteArray()

        val plan = ParcelRewriter().plan(bytes, RewriteRules(intRules = mapOf(10438 to 7)))
        assertEquals(1, plan.ints.size)
        assertEquals(16, plan.ints.single().offset)
    }

    @Test
    fun `等长包名可以改写`() {
        val bytes = AidlParcel.encodeString16("com.example.a")
        val plan = ParcelRewriter().plan(
            bytes,
            RewriteRules(stringRules = mapOf("com.example.a" to "com.example.b")),
        )
        assertEquals(1, plan.strings.size)
        val patched = ParcelRewriter().apply(bytes, plan)
        assertEquals("com.example.b", AidlParcel.string16At(patched, 0)?.value)
    }

    @Test
    fun `空规则不做任何事`() {
        val bytes = AidlParcel.encodeString16("whatever") + int32(42)
        assertTrue(ParcelRewriter().plan(bytes, RewriteRules.NONE).isEmpty)
    }

    // ------------------------------------------------------------ 回包形状

    @Test
    fun `完整性回调优先尝试 Bundle 形状`() {
        val shapes = CallbackProtocol.shapesFor(
            "com.google.android.play.core.integrity.protocol.IIntegrityServiceCallback",
        )
        assertEquals(CallbackShape.BUNDLE, shapes.first())
        assertTrue(shapes.contains(CallbackShape.PARCELABLE_NAME))
        assertTrue(shapes.size >= 3)
    }

    @Test
    fun `DroidGuard 优先空快照`() {
        val shapes = CallbackProtocol.shapesFor("com.google.android.gms.droidguard.internal.IDroidGuardCallbacks")
        assertEquals(CallbackShape.EMPTY_BYTES, shapes.first())
    }

    @Test
    fun `描述符未知时仍有兜底形状`() {
        val shapes = CallbackProtocol.shapesFor(null)
        assertTrue(shapes.isNotEmpty())
        assertEquals(CallbackShape.BUNDLE, shapes.first())
    }

    @Test
    fun `nonce 只接受足够长的 base64`() {
        assertEquals("AbCdEf0123456789+/==", CallbackProtocol.guessNonce(listOf("com.foo", "short", "AbCdEf0123456789+/==")))
        assertEquals("", CallbackProtocol.guessNonce(listOf("com.foo", "bad value with space")))
    }

    // ------------------------------------------------------------ broker

    private fun brokerParcel(serviceName: String, withAccount: Boolean = false, uid: Int = 10123): ByteArray =
        ByteArrayOutputStream().apply {
            write(AidlParcel.encodeString16(GmsBrokerStub.DESCRIPTOR))
            if (withAccount) {
                write(int32(1))
                write(AidlParcel.encodeString16("user@example.com"))
                write(AidlParcel.encodeString16("com.google"))
            } else {
                write(int32(0))
            }
            write(int32(uid))
            write(int32(4242))
            write(AidlParcel.encodeString16(serviceName))
            write(AidlParcel.encodeBinderObject(AidlParcel.BinderKind.LOCAL_STRONG, ref = 0x1000))
        }.toByteArray()

    @Test
    fun `解析 getService 入参（无账号）`() {
        val bytes = brokerParcel("com.google.android.gms.safetynet.service.START")
        val request = BrokerRequest.parse(bytes)
        assertNotNull(request)
        assertEquals(10123, request!!.callingUid)
        assertEquals(4242, request.callingPid)
        assertEquals("com.google.android.gms.safetynet.service.START", request.serviceName)
        assertNull(request.accountName)
        // callback binder 必须在解析终点
        val slot = AidlParcel.binders(bytes).first()
        assertEquals(slot.offset, request.callbackOffset)
    }

    @Test
    fun `解析 getService 入参（带账号）`() {
        val request = BrokerRequest.parse(
            brokerParcel("com.google.android.gms.auth.service.START", withAccount = true),
        )
        assertNotNull(request)
        assertEquals("user@example.com", request!!.accountName)
        assertEquals("com.google", request.accountType)
    }

    @Test
    fun `布局不符时解析失败`() {
        assertNull(BrokerRequest.parse(ByteArray(64)))
        assertNull(BrokerRequest.parse(AidlParcel.encodeString16("desc") + int32(0) + int32(1)))
    }

    @Test
    fun `服务名路由`() {
        assertEquals(BrokerRoute.INTEGRITY, BrokerTable.resolve("com.google.android.play.core.integrityservice.BIND"))
        assertEquals(BrokerRoute.SAFETYNET, BrokerTable.resolve("com.google.android.gms.safetynet.service.START"))
        assertEquals(BrokerRoute.DROIDGUARD, BrokerTable.resolve("com.google.android.gms.droidguard.service.START"))
        assertEquals(BrokerRoute.AUTH, BrokerTable.resolve("com.google.android.gms.auth.service.START"))
        assertEquals(BrokerRoute.NONE, BrokerTable.resolve("com.google.android.gms.ads.service.START"))
        assertEquals(BrokerRoute.NONE, BrokerTable.resolve(null))
    }
}
