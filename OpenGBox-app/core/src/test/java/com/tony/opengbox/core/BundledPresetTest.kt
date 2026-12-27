package com.tony.opengbox.core

import com.tony.opengbox.core.preset.BundledPresetIndex
import com.tony.opengbox.core.preset.PresetCatalog
import com.tony.opengbox.core.engine.client.GuestNativeLibs
import com.tony.opengbox.core.engine.utils.Hashes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import com.tony.opengbox.core.engine.client.*

/**
 * 内置 microG 相关纯逻辑单测：摘要、清单解析、native ABI 选择。
 *
 * 这几块出错的代价很大且难查：
 * - 摘要算错 → 95 MB 的包被判定"损坏"，用户只会看到安装失败；
 * - 清单解析错 → 面板空白（像没内置一样）；
 * - ABI 选错 → microG 起不来（JNI 找不到库）。
 */
class BundledPresetTest {

    @Test fun compareTheActualMicroGSignerWithoutTreatingOtherEditionsAsVerified() {
        val hw = "9bd06727e62796c0130eb6dab39b73157451582cbd138e86c468acc395d14165"
        assertTrue(PresetCatalog.microGCertificateSummary(listOf(hw.uppercase())).contains("华为版一致"))
        assertTrue(PresetCatalog.microGCertificateSummary(listOf(hw, "unknown")).contains("不同"))
        assertTrue(PresetCatalog.microGCertificateSummary(listOf("unknown")).contains("不同"))
        assertTrue(PresetCatalog.microGCertificateSummary(emptyList()).contains("未能读取"))
    }

    @Test fun recognizesPlayMainAndLauncherAliasEvenWithoutAVersion() {
        assertTrue(PresetCatalog.isPlayStore("", "com.android.vending/com.google.android.finsky.activities.MainActivity"))
        assertTrue(PresetCatalog.isPlayStore("", "com.android.vending/.AssetBrowserActivity"))
        assertTrue(PresetCatalog.isPlayStore("54.7.11-31 [0] [PR] 1032188197", null))
    }

    @Test fun doesNotConfuseCompanionWithPlay() {
        assertTrue(!PresetCatalog.isPlayStore("0.3.18.40226-hw", null))
        assertTrue(!PresetCatalog.isPlayStore("40.2.48", "com.android.vending/org.microg.vending.ui.MainActivity"))
        assertTrue(!PresetCatalog.isPlayStore("", null))
    }

    // ---------------------------------------------------------------- 摘要

    @Test
    fun `sha256 已知向量`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Hashes.sha256("abc".toByteArray()),
        )
    }

    @Test
    fun `copyAndHash 与直接计算一致`() {
        val payload = ByteArray(200_000) { (it % 251).toByte() }
        val src = File.createTempFile("obx-src", ".bin").apply { writeBytes(payload) }
        val dst = File.createTempFile("obx-dst", ".bin")
        try {
            val hashed = src.inputStream().use { Hashes.copyAndHash(it, dst) }
            assertEquals(Hashes.sha256(payload), hashed)
            assertEquals(payload.size.toLong(), dst.length())
            assertEquals(Hashes.sha256(src), hashed)
        } finally {
            src.delete()
            dst.delete()
        }
    }

    // ---------------------------------------------------------------- 清单

    private val indexJson = """
        {
          "schema": 1,
          "releaseTag": "v0.3.18.252432",
          "entries": [
            {
              "id": "microg-gms-hw",
              "packageName": "com.google.android.gms",
              "displayName": "microG Services（Huawei/HarmonyOS 版）",
              "description": "GMS 开源实现",
              "fileName": "com.google.android.gms-252432036-hw.apk",
              "versionName": "0.3.18.252432",
              "versionCode": 252432036,
              "sha256": "6707C9E124BD81C073D701028FCFE86CE6A6A444DDD1B33C46979BBAFBB99959",
              "size": 95445667,
              "required": true
            },
            {
              "id": "broken",
              "packageName": "",
              "fileName": "",
              "sha256": ""
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `解析内置清单并丢弃不完整条目`() {
        val index = BundledPresetIndex.parse(indexJson)
        assertEquals("v0.3.18.252432", index.releaseTag)
        assertEquals(1, index.presets.size)
        val p = index.presets.single()
        assertEquals("com.google.android.gms", p.packageName)
        assertEquals(252432036L, p.versionCode)
        assertEquals(95445667L, p.size)
        assertTrue(p.required)
        // sha256 统一小写，方便直接比较
        assertEquals("6707c9e124bd81c073d701028fcfe86ce6a6a444ddd1b33c46979bbafbb99959", p.sha256)
    }

    @Test
    fun `空清单不崩`() {
        assertTrue(BundledPresetIndex.parse("""{"releaseTag":"x"}""").presets.isEmpty())
        assertTrue(BundledPresetIndex.parse("""{"entries":[]}""").presets.isEmpty())
    }

    // ---------------------------------------------------------------- ABI

    @Test
    fun `lib 条目解析出 ABI`() {
        assertEquals("arm64-v8a", GuestNativeLibs.entryAbi("lib/arm64-v8a/libfoo.so"))
        assertEquals("armeabi-v7a", GuestNativeLibs.entryAbi("lib/armeabi-v7a/libfoo.so"))
        assertNull(GuestNativeLibs.entryAbi("classes.dex"))
        assertNull(GuestNativeLibs.entryAbi("lib/"))
        assertNull(GuestNativeLibs.entryAbi("assets/lib/arm64-v8a/libfoo.so"))
    }

    @Test
    fun `按设备首选顺序挑 ABI`() {
        val device = listOf("arm64-v8a", "armeabi-v7a", "armeabi")
        assertEquals("arm64-v8a", GuestNativeLibs.pickAbi(device, listOf("armeabi-v7a", "arm64-v8a")))
        assertEquals("armeabi-v7a", GuestNativeLibs.pickAbi(device, listOf("armeabi-v7a", "x86")))
        // APK 里只有模拟器库 → 不选，避免 dlopen 失败
        assertNull(GuestNativeLibs.pickAbi(device, listOf("x86", "x86_64")))
        assertNull(GuestNativeLibs.pickAbi(device, emptyList()))
    }

    @Test
    fun `microG 资产模式能匹配锁定的 hw 包`() {
        val gms = PresetCatalog.MICROG_SERVICES
        assertTrue(gms.assetPattern.matches("com.google.android.gms-252432036-hw.apk"))
        assertTrue(PresetCatalog.MICROG_COMPANION.assetPattern.matches("com.android.vending-84022636-hw.apk"))
    }
}
