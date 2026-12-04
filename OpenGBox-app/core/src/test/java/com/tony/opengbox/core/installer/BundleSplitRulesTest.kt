package com.tony.opengbox.core.installer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 容器解包时 base / split 的判定逻辑。 */
class BundleSplitRulesTest {

    @Test
    fun `都没有 split 名就是 base`() {
        assertTrue(BundleSplitRules.isBase(null, null))
        assertTrue(BundleSplitRules.isBase(emptyArray(), emptyArray()))
        assertEquals("", BundleSplitRules.firstSplitName(null, null))
    }

    @Test
    fun `PackageInfo 里的 split 名优先`() {
        val name = BundleSplitRules.firstSplitName(
            packageSplitNames = arrayOf("config.arm64_v8a"),
            appSplitNames = arrayOf("config.zh"),
        )
        assertEquals("config.arm64_v8a", name)
        assertFalse(BundleSplitRules.isBase(arrayOf("config.arm64_v8a"), null))
    }

    @Test
    fun `PackageInfo 为空时退回 ApplicationInfo`() {
        val name = BundleSplitRules.firstSplitName(
            packageSplitNames = null,
            appSplitNames = arrayOf("config.xxhdpi"),
        )
        assertEquals("config.xxhdpi", name)
        assertFalse(BundleSplitRules.isBase(null, arrayOf("config.xxhdpi")))
    }

    @Test
    fun `空字符串不算 split 名`() {
        assertTrue(BundleSplitRules.isBase(arrayOf(""), arrayOf("")))
    }

    @Test
    fun `只有一个来源有值也能判定`() {
        assertFalse(BundleSplitRules.isBase(emptyArray(), arrayOf("config.zh")))
        assertFalse(BundleSplitRules.isBase(arrayOf("config.zh"), emptyArray()))
    }
}
