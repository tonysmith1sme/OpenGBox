package com.tony.opengbox.core.engine.utils.antidetect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 按包点名的档位表（GBox 在 client/k.java 里逐条 equals 的那批包）。 */
class AntiDetectTargetsTest {

    @Test
    fun `GBox 明文点名的包走精确匹配`() {
        listOf(
            "com.indivara.bpi",
            "com.rcbc.mobilebanking",
            "com.db.pwcc.dbmobile",
            "de.postbank.bestsign",
            "com.hanpass.remittance",
        ).forEach { assertEquals("$it 应为银行档位", AntiDetectTargets.BANK, AntiDetectTargets.profileOf(it)) }

        assertEquals(AntiDetectTargets.SOCIAL, AntiDetectTargets.profileOf("com.facebook.katana"))
        assertEquals(AntiDetectTargets.SOCIAL, AntiDetectTargets.profileOf("com.facebook.orca"))
        assertEquals(AntiDetectTargets.GAME, AntiDetectTargets.profileOf("com.funtomic.matchmasters"))
    }

    @Test
    fun `未点名的包按关键字兜底`() {
        assertEquals(AntiDetectTargets.BANK, AntiDetectTargets.profileOf("com.example.mybank"))
        assertEquals(AntiDetectTargets.BANK, AntiDetectTargets.profileOf("com.foo.wallet"))
        assertEquals(AntiDetectTargets.SOCIAL, AntiDetectTargets.profileOf("com.instagram.android"))
        assertEquals(AntiDetectTargets.DEFAULT, AntiDetectTargets.profileOf("com.example.notes"))
        assertEquals(AntiDetectTargets.DEFAULT, AntiDetectTargets.profileOf("org.microg.gms"))
    }

    @Test
    fun `银行档位全开`() {
        val c = AntiDetectTargets.configFor(AntiDetectTargets.BANK)
        assertTrue(c.hideHookTraces)
        assertTrue(c.spoofProcSelf)
        assertTrue(c.playIntegrityEmptySnapshot)
        assertTrue(c.forceEnabled)
    }

    @Test
    fun `默认档位只开 hook 痕迹隐藏`() {
        val c = AntiDetectTargets.configFor(AntiDetectTargets.DEFAULT)
        assertTrue(c.hideHookTraces)
        assertFalse(c.spoofProcSelf)
        assertFalse(c.playIntegrityEmptySnapshot)
        assertFalse(c.forceEnabled)
    }

    @Test
    fun `档位强度顺序：银行 ≥ 游戏 ≥ 社交 ≥ 默认`() {
        val bank = AntiDetectTargets.configFor(AntiDetectTargets.BANK)
        val game = AntiDetectTargets.configFor(AntiDetectTargets.GAME)
        val default = AntiDetectTargets.configFor(AntiDetectTargets.DEFAULT)
        assertTrue(bank.forceEnabled && bank.spoofProcSelf)
        assertTrue(game.forceEnabled && game.spoofProcSelf)
        assertFalse(default.forceEnabled)
    }

    @Test
    fun `matches 与 profileOf 一致`() {
        assertTrue(AntiDetectTargets.matches("com.indivara.bpi"))
        assertFalse(AntiDetectTargets.matches("com.example.notes"))
    }
}
