package com.tony.opengbox.core

import com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * 离线 AIDL/Parcel 解析器单测。
 *
 * 测试数据是**手工构造**的 parcel 字节（不依赖 android.os.Parcel，因此能在 JVM 里跑），
 * 结构与真机上抓到的 Play Integrity 请求一致：
 * ```
 * String16  "…protocol.IIntegrityService"     ← writeInterfaceToken
 * int32     1                                  ← request 非空
 * String16  "…protocol.IntegrityTokenRequest"  ← parcelable 类名
 * binder    本地强引用                          ← IIntegrityServiceCallback
 * int32     10438                              ← 调用方 uid
 * String16  "<nonce>"                          ← base64 nonce
 * int32     0                                  ← 末尾填充
 * ```
 */
class AidlParcelTest {

    private fun parcel(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(AidlParcel.encodeString16("com.google.android.play.core.integrity.protocol.IIntegrityService"))
        out.write(int32(1))
        out.write(AidlParcel.encodeString16("com.google.android.play.core.integrity.protocol.IntegrityTokenRequest"))
        out.write(AidlParcel.encodeBinderObject(AidlParcel.BinderKind.LOCAL_STRONG, ref = 0x7f3a1200, cookie = 0x0badf00d))
        out.write(int32(10438))
        out.write(AidlParcel.encodeString16("bm9uY2UtZm9yLXRlc3Q="))
        out.write(int32(0))
        return out.toByteArray()
    }

    private fun int32(v: Int): ByteArray = ByteArray(4).also {
        it[0] = (v and 0xFF).toByte()
        it[1] = ((v ushr 8) and 0xFF).toByte()
        it[2] = ((v ushr 16) and 0xFF).toByte()
        it[3] = ((v ushr 24) and 0xFF).toByte()
    }

    @Test
    fun `定位本地回调 binder`() {
        val slots = AidlParcel.binders(parcel())
        assertEquals(1, slots.size)
        val slot = slots.single()
        assertEquals(AidlParcel.BinderKind.LOCAL_STRONG, slot.kind)
        assertTrue(slot.isLocal)
        assertEquals(0x0badf00d, slot.cookie)
        // 位置必须在两个字符串之后
        assertTrue(slot.offset > 0)
    }

    @Test
    fun `坏数据里不会误报 binder`() {
        val junk = ByteArray(64) { (it * 7 + 1).toByte() }
        assertTrue(AidlParcel.binders(junk).isEmpty())
    }

    @Test
    fun `空 binder 不会误判`() {
        // AIDL 里 null binder 就是一个 int32 0
        val bytes = AidlParcel.encodeString16("desc") + int32(0) + int32(42)
        assertTrue(AidlParcel.binders(bytes).isEmpty())
    }

    @Test
    fun `字符串按顺序解码且带长度`() {
        val strings = AidlParcel.strings16(parcel())
        assertEquals(3, strings.size)
        assertEquals("com.google.android.play.core.integrity.protocol.IIntegrityService", strings[0].value)
        assertTrue(strings[1].value.endsWith("IntegrityTokenRequest"))
        assertEquals("bm9uY2UtZm9yLXRlc3Q=", strings[2].value)
    }

    @Test
    fun `能找到调用方 uid`() {
        val offsets = AidlParcel.findInt(parcel(), 10438)
        assertEquals(1, offsets.size)
        assertEquals(10438, AidlParcel.intAt(parcel(), offsets.single()))
    }

    @Test
    fun `改写 uid 只动目标位置`() {
        val original = parcel()
        val offset = AidlParcel.findInt(original, 10438).single()
        val patched = AidlParcel.withInt(original, offset, 10123)
        assertEquals(10123, AidlParcel.intAt(patched, offset))
        // 原数组不被修改（可回滚）
        assertEquals(10438, AidlParcel.intAt(original, offset))
        assertEquals(original.size, patched.size)
    }

    @Test
    fun `等长包名替换`() {
        val bytes = AidlParcel.encodeString16("com.example.a") + int32(0)
        val patched = AidlParcel.withString16SameLength(bytes, 0, "com.example.b")
        assertNotNull(patched)
        assertEquals("com.example.b", AidlParcel.string16At(patched!!, 0)?.value)
        // 长度不同则拒绝（必须重建 parcel）
        assertNull(AidlParcel.withString16SameLength(bytes, 0, "com.example.longer"))
    }

    @Test
    fun `describe 输出可读结构`() {
        val text = AidlParcel.describe(parcel())
        assertTrue(text.contains("str16"))
        assertTrue(text.contains("LOCAL_STRONG"))
        assertTrue(text.contains("10438"))
    }

    @Test
    fun `字符串编码自洽`() {
        val cases = listOf("", "a", "abc", "中文", "bm9uY2U=")
        cases.forEach { s ->
            val bytes = AidlParcel.encodeString16(s)
            assertEquals(0, bytes.size % 4)
            assertEquals(s, AidlParcel.string16At(bytes, 0)?.value)
        }
    }
}
