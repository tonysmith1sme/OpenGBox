package com.tony.opengbox.core.engine.gms.spoof

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * 签名伪装证书表。
 *
 * 这里只测 JVM 上能验证的部分（证书 DER 本身、表逻辑）；
 * `Signature` 是 android.jar 的桩，放到设备上验。
 */
class SpoofSignaturesTest {

    private fun hex(b: ByteArray): String =
        b.joinToString("") { "%02x".format(it) }

    @Test
    fun `GMS 的伪装证书是 Google 官方那张`() {
        val der = SpoofSignatures.certFor("com.google.android.gms")
        assertNotNull("GMS 必须在伪装表里", der)
        assertEquals("DER 长度应为 1095", 1095, der!!.size)

        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        val subject = cert.subjectX500Principal.name
        assertTrue("subject 应含 Google：$subject", subject.contains("Google", ignoreCase = true))

        // 从 GBox 内置的 gpstore400013.apk 提取时记录的指纹
        assertEquals(
            "38918a453d07199354f8b19af05ec6562ced5788",
            hex(MessageDigest.getInstance("SHA-1").digest(der)),
        )
    }

    @Test
    fun `GMS 三件套与 Chrome 共用同一张证书`() {
        val gms = SpoofSignatures.certFor("com.google.android.gms")
        listOf("com.android.vending", "com.google.android.gsf", "com.android.chrome").forEach { pkg ->
            val der = SpoofSignatures.certFor(pkg)
            assertNotNull("$pkg 应在伪装表里", der)
            assertTrue("$pkg 的证书应与 GMS 相同", gms!!.contentEquals(der!!))
        }
    }

    @Test
    fun `不在表里的包不伪装`() {
        assertNull(SpoofSignatures.certFor("com.example.app"))
        assertNull(SpoofSignatures.certFor("org.microg.gms"))
        assertNull(SpoofSignatures.certFor(null))
        assertNull(SpoofSignatures.certFor(""))
        assertTrue(!SpoofSignatures.isSpoofed("com.example.app"))
    }

    @Test
    fun `两个伪装包被视为同签名`() {
        assertTrue(SpoofSignatures.sameIdentity("com.google.android.gms", "com.android.vending"))
        assertTrue(!SpoofSignatures.sameIdentity("com.google.android.gms", "com.example.app"))
        // 任一方不在表里都不成立
        assertTrue(!SpoofSignatures.sameIdentity(null, "com.google.android.gms"))
    }

    @Test
    fun `证书能解析出公钥（signingInfo 的 modern 构造依赖它）`() {
        val der = SpoofSignatures.certFor("com.google.android.gms")!!
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        val key = cert.publicKey
        assertNotNull("证书里应有公钥", key)
        assertTrue("公钥算法应为 RSA（Google 这张是 RSA-2048）", key.algorithm.equals("RSA", true))
        assertEquals(2048, (key as java.security.interfaces.RSAPublicKey).modulus.bitLength())
    }

    @Test
    fun `伪装表规模固定`() {
        val pkgs = SpoofSignatures.spoofedPackages()
        assertEquals(4, pkgs.size)
        assertTrue(pkgs.contains("com.google.android.gms"))
        assertTrue(pkgs.contains("com.android.vending"))
    }
}
