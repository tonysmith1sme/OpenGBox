package com.tony.opengbox.core

import com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel
import com.tony.opengbox.core.engine.systemservice.NotificationRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * 通知入参解析单测。
 *
 * 断点价值：`notificationOffset` 错一位，读出来的就不是 `Notification` 对象，
 * 表现是"通知静默丢失"（真机上只会看到一条日志），非常难查。
 */
class NotificationRequestTest {

    private fun int32(v: Int): ByteArray = ByteArray(4).also { b ->
        for (i in 0..3) b[i] = ((v ushr (8 * i)) and 0xFF).toByte()
    }

    private fun parcel(tag: String?): ByteArray = ByteArrayOutputStream().apply {
        write(AidlParcel.encodeString16("android.app.INotificationManager"))
        write(AidlParcel.encodeString16("com.example.app"))       // pkg
        write(AidlParcel.encodeString16("com.example.app"))       // opPkg
        if (tag == null) write(int32(-1)) else write(AidlParcel.encodeString16(tag))
        write(int32(7))                                           // id
        write(ByteArray(24) { 0x5A })                             // Notification 起点（内容不重要）
        write(int32(0))                                           // userId
    }.toByteArray()

    @Test
    fun `带 tag 的通知能定位对象起点`() {
        val bytes = parcel("channel-1")
        val r = NotificationRequest.parse(bytes)
        assertEquals("com.example.app", r!!.pkg)
        assertEquals("channel-1", r.tag)
        assertEquals(7, r.id)
        assertTrue(r.notificationOffset > 0)
        // 起点必须是 Notification 的第一段（24 字节的 0x5A 块）
        assertEquals(0x5A, AidlParcel.intAt(bytes, r.notificationOffset) and 0xFF)
    }

    @Test
    fun `没有 tag 时偏移仍然正确`() {
        val bytes = parcel(null)
        val r = NotificationRequest.parse(bytes)
        assertNull(r!!.tag)
        assertEquals(7, r.id)
        assertEquals(0x5A, AidlParcel.intAt(bytes, r.notificationOffset) and 0xFF)
    }

    @Test
    fun `垃圾数据不会崩`() {
        assertNull(NotificationRequest.parse(ByteArray(32)))
        assertNull(NotificationRequest.parse(AidlParcel.encodeString16("only-desc")))
    }
}
