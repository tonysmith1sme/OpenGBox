package com.tony.opengbox.core

import com.tony.opengbox.core.engine.utils.formatSize
import com.tony.opengbox.core.engine.utils.formatVersion
import org.junit.Assert.assertEquals
import org.junit.Test

class FormattersTest {

    @Test
    fun `size below 1KB shows bytes`() {
        assertEquals("0 B", formatSize(0))
        assertEquals("512 B", formatSize(512))
    }

    @Test
    fun `size uses 1024 base`() {
        assertEquals("1.0 KB", formatSize(1024))
        assertEquals("1.5 KB", formatSize(1536))
        assertEquals("1.0 MB", formatSize(1024L * 1024))
    }

    @Test
    fun `large sizes keep integer precision`() {
        assertEquals("100 MB", formatSize(100L * 1024 * 1024))
    }

    @Test
    fun `version falls back when fields missing`() {
        assertEquals("未知版本", formatVersion("", 0))
        assertEquals("(42)", formatVersion("", 42))
        assertEquals("1.0", formatVersion("1.0", 0))
        assertEquals("1.0 (42)", formatVersion("1.0", 42))
    }
}
