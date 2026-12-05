package com.tony.opengbox.core

import com.tony.opengbox.core.engine.spoof.OperatorInfo
import com.tony.opengbox.core.engine.spoof.SpoofIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 假身份标识（IMEI / IMSI / ICCID / 手机号 / Android ID）。
 *
 * 这些值会被应用拿去**做本地校验**（Luhn）、**做缓存比对**（同一设备前后一致）、
 * **做多开区分**（不同实例不能撞同一台设备），所以三条都必须满足。
 */
class SpoofIdentityTest {

    private val pkg = "com.example.app"

    @Test
    fun `imei 是 15 位且 Luhn 合法`() {
        val imei = SpoofIdentity.imei(pkg)
        assertEquals(15, imei.length)
        assertTrue("全部应为数字：$imei", imei.all { it.isDigit() })
        assertTrue("Luhn 校验应通过：$imei", SpoofIdentity.luhnValid(imei))
    }

    @Test
    fun `iccid 是 20 位且 Luhn 合法`() {
        val iccid = SpoofIdentity.iccid(pkg)
        assertEquals(20, iccid.length)
        assertTrue("Luhn 校验应通过：$iccid", SpoofIdentity.luhnValid(iccid))
        assertTrue("ICCID 应以 89 开头（电信卡段）：$iccid", iccid.startsWith("89"))
    }

    @Test
    fun `imsi 是运营商前缀加 10 位 MSIN`() {
        val imsi = SpoofIdentity.imsi(pkg, OperatorInfo.CHINA_UNICOM)
        assertEquals(15, imsi.length)
        assertTrue("应以 46001 开头：$imsi", imsi.startsWith("46001"))
        assertTrue(imsi.all { it.isDigit() })
    }

    @Test
    fun `手机号是加 86 的国内号段`() {
        val number = SpoofIdentity.msisdn(pkg)
        assertTrue("形状应为 +8613 开头：$number", number.startsWith("+8613"))
        // "+86" + 11 位手机号
        assertEquals(14, number.length)
        assertTrue("号码部分应全为数字", number.removePrefix("+").all { it.isDigit() })
    }

    @Test
    fun `androidId 是 16 位十六进制`() {
        val id = SpoofIdentity.androidId(pkg)
        assertEquals(16, id.length)
        assertTrue("应为十六进制：$id", id.all { it in "0123456789abcdef" })
    }

    @Test
    fun `同一包名结果稳定`() {
        repeat(3) {
            assertEquals(SpoofIdentity.imei(pkg), SpoofIdentity.imei(pkg))
            assertEquals(SpoofIdentity.imsi(pkg), SpoofIdentity.imsi(pkg))
            assertEquals(SpoofIdentity.androidId(pkg), SpoofIdentity.androidId(pkg))
        }
    }

    @Test
    fun `不同包名不撞车`() {
        val a = SpoofIdentity.imei("com.example.a")
        val b = SpoofIdentity.imei("com.example.b")
        assertNotEquals(a, b)
        assertNotEquals(SpoofIdentity.imsi("com.example.a"), SpoofIdentity.imsi("com.example.b"))
        assertNotEquals(SpoofIdentity.androidId("com.example.a"), SpoofIdentity.androidId("com.example.b"))
        // 同包名不同槽位（多开）也应不同
        assertNotEquals(SpoofIdentity.imei(pkg, 0), SpoofIdentity.imei(pkg, 1))
    }

    @Test
    fun `luhn 校验能识别篡改`() {
        val imei = SpoofIdentity.imei(pkg)
        val last = imei.last()
        val tampered = imei.dropLast(1) + if (last == '9') '0' else (last + 1)
        assertFalse("改掉校验位后应当不合法：$tampered", SpoofIdentity.luhnValid(tampered))
    }

    @Test
    fun `运营商 numeric 映射`() {
        assertEquals(OperatorInfo.CHINA_MOBILE, OperatorInfo.of("46000"))
        assertEquals(OperatorInfo.CHINA_UNICOM, OperatorInfo.of("46001"))
        assertEquals(OperatorInfo.CHINA_TELECOM, OperatorInfo.of("46003"))
        // 未知/空值退化为默认，不能返回 null（调用方直接拼字符串）
        assertEquals(OperatorInfo.DEFAULT, OperatorInfo.of("99999"))
        assertEquals(OperatorInfo.DEFAULT, OperatorInfo.of(null))
        assertEquals("46000", OperatorInfo.CHINA_MOBILE.numeric)
    }
}
