package com.tony.opengbox.core.installer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * manifest 里的「假签名声明」解析。
 *
 * AXML 解析本身要在设备上验（二进制格式不方便在 JVM 造），
 * 这里覆盖能纯逻辑验证的部分：证书的两种编码与容错。
 */
class SignatureDeclarationTest {

    private val der = byteArrayOf(0x30, 0x82.toByte(), 0x01, 0x0a, 0x02, 0x01, 0x03)

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `hex 编码能解出原始字节`() {
        val decoded = ManifestLauncher.decodeCertificate(hex(der))
        assertNotNull(decoded)
        assertTrue(decoded!!.contentEquals(der))
    }

    @Test
    fun `base64 编码能解出原始字节`() {
        val encoded = Base64.getEncoder().encodeToString(der)
        val decoded = ManifestLauncher.decodeCertificate(encoded)
        assertNotNull(decoded)
        assertTrue(decoded!!.contentEquals(der))
    }

    @Test
    fun `带空白与换行的 hex 也能解`() {
        val spaced = der.joinToString(" ") { "%02X".format(it) }
        val decoded = ManifestLauncher.decodeCertificate(spaced)
        assertNotNull(decoded)
        assertTrue(decoded!!.contentEquals(der))
    }

    @Test
    fun `空值与乱码返回 null 而不抛`() {
        assertNull(ManifestLauncher.decodeCertificate(""))
        assertNull(ManifestLauncher.decodeCertificate("   "))
        // 含 base64 字母表之外的字符 → 解码失败
        assertNull(ManifestLauncher.decodeCertificate("!!!not-a-cert!!!"))
        // 只有空白与标点
        assertNull(ManifestLauncher.decodeCertificate("@#$%^&*"))
    }

    @Test
    fun `声明里权限名为 microG 用的那个`() {
        assertEquals(
            "android.permission.FAKE_PACKAGE_SIGNATURE",
            ManifestLauncher.FAKE_SIGNATURE_PERMISSION,
        )
    }
}
