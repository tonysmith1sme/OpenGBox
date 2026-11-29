package com.tony.opengbox.core

import com.tony.opengbox.core.preset.AssetInfo
import com.tony.opengbox.core.preset.AssetSelector
import com.tony.opengbox.core.preset.PresetCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** microG Release 资产选择与版本比较单测（M4 的纯逻辑部分）。 */
class AssetSelectorTest {

    private val gms = PresetCatalog.MICROG_SERVICES

    private fun asset(name: String, size: Long = 10_000_000, digest: String? = null) =
        AssetInfo(name = name, url = "https://example.invalid/$name", size = size, digest = digest)

    @Test
    fun `只会挑 apk`() {
        val picked = AssetSelector.select(
            listOf(asset("GmsCore-v0.3.2.apk.zip"), asset("GmsCore-v0.3.2.apk")),
            gms,
        )
        assertEquals("GmsCore-v0.3.2.apk", picked?.name)
    }

    @Test
    fun `通用包优先于 ABI 专用包`() {
        val picked = AssetSelector.select(
            listOf(asset("GmsCore-universal.apk"), asset("GmsCore-arm64-v8a.apk")),
            gms,
        )
        assertEquals("GmsCore-universal.apk", picked?.name)
    }

    @Test
    fun `x86 包被降权`() {
        val picked = AssetSelector.select(
            listOf(asset("GmsCore-x86.apk"), asset("GmsCore-arm64.apk")),
            gms,
        )
        assertEquals("GmsCore-arm64.apk", picked?.name)
    }

    @Test
    fun `不匹配模式时返回空`() {
        assertNull(AssetSelector.select(listOf(asset("some-other-tool.apk")), gms))
        assertNull(AssetSelector.select(emptyList(), gms))
    }

    @Test
    fun `版本比较`() {
        assertTrue(AssetSelector.compare("0.3.2.2", "0.3.2.1") > 0)
        assertTrue(AssetSelector.compare("v0.3.2", "0.3.10") < 0)
        assertEquals(0, AssetSelector.compare("0.3.2", "v0.3.2"))
        // 正式版高于预发布
        assertTrue(AssetSelector.compare("1.0.0", "1.0.0-beta1") > 0)
        assertTrue(AssetSelector.compare("1.0.0-rc1", "1.0.0-beta2") > 0)
    }

    @Test
    fun `是否需要更新`() {
        assertTrue(AssetSelector.isNewer("0.3.3", "0.3.2"))
        assertTrue(!AssetSelector.isNewer("0.3.2", "0.3.2"))
        assertTrue(!AssetSelector.isNewer("0.2.9", "0.3.0"))
    }
}
