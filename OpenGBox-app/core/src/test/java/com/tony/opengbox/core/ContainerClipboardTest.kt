package com.tony.opengbox.core

import com.tony.opengbox.core.engine.spoof.ContainerClipboard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 容器专用剪贴板。
 *
 * 这层的契约很简单但错不起：容器内复制 → 读得到；清空 → 读不到；
 * 而且**永远不碰宿主**（这一点由调用方"不转发 setPrimaryClip"保证，
 * 这里只保证容器内的读写语义）。
 */
class ContainerClipboardTest {

    @Test
    fun `初始为空`() {
        val cb = ContainerClipboard()
        assertFalse(cb.has())
        assertNull(cb.get())
        assertTrue(cb.describe().contains("空"))
    }

    @Test
    fun `写入后可读回同一对象`() {
        val cb = ContainerClipboard()
        val payload = Any()
        assertTrue(cb.set(payload, "label-1"))
        assertTrue(cb.has())
        assertSame(payload, cb.get())
    }

    @Test
    fun `重复写同一对象不算变化`() {
        val cb = ContainerClipboard()
        val payload = Any()
        assertTrue(cb.set(payload, "x"))
        assertFalse(cb.set(payload, "x"))
    }

    @Test
    fun `换对象算变化`() {
        val cb = ContainerClipboard()
        cb.set(Any(), "a")
        assertTrue(cb.set(Any(), "b"))
    }

    @Test
    fun `清空后回到空状态`() {
        val cb = ContainerClipboard()
        cb.set(Any(), "a")
        cb.clear()
        assertFalse(cb.has())
        assertNull(cb.get())
    }

    @Test
    fun `写入 null 等价于清空内容`() {
        val cb = ContainerClipboard()
        cb.set(Any(), "a")
        cb.set(null, null)
        assertFalse(cb.has())
        assertNull(cb.get())
    }

    @Test
    fun `describe 不泄露内容只报类型`() {
        val cb = ContainerClipboard()
        cb.set("sensitive-text", "密码")
        val text = cb.describe()
        assertTrue("应包含类型：$text", text.contains("String"))
        assertTrue("应包含标签：$text", text.contains("密码"))
        assertFalse("不得打印正文：$text", text.contains("sensitive-text"))
        assertTrue("应说明不写宿主：$text", text.contains("不写宿主"))
    }

    @Test
    fun `两个容器互不影响`() {
        val a = ContainerClipboard()
        val b = ContainerClipboard()
        a.set("a-clip")
        assertFalse(b.has())
        assertEquals("a-clip", a.get())
    }
}
