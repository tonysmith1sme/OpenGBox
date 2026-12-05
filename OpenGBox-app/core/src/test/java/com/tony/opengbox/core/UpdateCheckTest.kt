package com.tony.opengbox.core

import com.tony.opengbox.core.update.GitHubUpdateClient
import com.tony.opengbox.core.update.HttpResult
import com.tony.opengbox.core.update.ReleaseInfo
import com.tony.opengbox.core.update.ReleaseParser
import com.tony.opengbox.core.update.UpdateAssetSelector
import com.tony.opengbox.core.update.UpdateCheck
import com.tony.opengbox.core.update.VersionComparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自更新：版本比较 / Release 解析 / 资产挑选 / 检查更新的各条分支。
 *
 * 这些分支直接决定用户看到什么话，错一条就会变成"看着像更新其实没有"或
 * "仓库还没发布却说检查失败"。所以全部用注入的 fake HTTP 覆盖。
 */
class UpdateCheckTest {

    // ---------------------------------------------------------------- 版本比较

    @Test
    fun `版本比较按数字段逐段比`() {
        assertTrue(VersionComparator.isNewer("v0.2.0", "0.1.0"))
        assertTrue(VersionComparator.isNewer("0.1.10", "0.1.9"))
        assertTrue(VersionComparator.isNewer("1.0", "0.9.9"))
        assertFalse(VersionComparator.isNewer("0.1.0", "0.1.0"))
        assertFalse(VersionComparator.isNewer("v0.1", "0.1.0"))
        assertFalse(VersionComparator.isNewer("0.0.9", "0.1.0"))
    }

    @Test
    fun `前缀与预发布后缀不影响数字段`() {
        assertEquals("0.2.0".let { VersionComparator.numericParts("v0.2.0") }, VersionComparator.numericParts("0.2.0"))
        assertTrue(VersionComparator.isNewer("0.2.0-beta1", "0.1.9"))
        assertEquals(listOf(0L, 2L, 0L, 1L), VersionComparator.numericParts("0.2.0-beta1"))
        assertEquals("0.2.0", VersionComparator.display("v0.2.0"))
    }

    // ---------------------------------------------------------------- JSON 解析

    private val releaseJson = """
        {
          "tag_name": "v0.2.0",
          "name": "OpenGBox 0.2.0",
          "published_at": "2026-01-02T03:04:05Z",
          "body": "修了几个崩溃",
          "prerelease": false,
          "assets": [
            {"name": "OpenGBox-0.2.0-arm64-v8a.apk",
             "browser_download_url": "https://example.invalid/a.apk",
             "size": 123,
             "digest": "sha256:abcdef"},
            {"name": "OpenGBox-0.2.0-source.zip",
             "browser_download_url": "https://example.invalid/src.zip",
             "size": 9}
          ]
        }
    """.trimIndent()

    @Test
    fun `解析 Release 字段与资产`() {
        val release = ReleaseParser.parse(releaseJson)
        assertEquals("v0.2.0", release.tag)
        assertEquals("2026-01-02T03:04:05Z", release.publishedAt)
        assertEquals("修了几个崩溃", release.notes)
        assertFalse(release.prerelease)
        assertEquals(2, release.assets.size)
        assertEquals("abcdef", release.assets.first().sha256)
        // 源码包不算可安装 APK
        assertEquals(1, release.apkAssets().size)
    }

    @Test
    fun `digest 缺失时为 null 而不是空串`() {
        val release = ReleaseParser.parse(releaseJson)
        assertEquals(null, release.assets[1].sha256)
    }

    // ---------------------------------------------------------------- 资产挑选

    @Test
    fun `优先挑本机 ABI 的包`() {
        val assets = listOf(
            asset("OpenGBox-0.2.0-armeabi-v7a.apk"),
            asset("OpenGBox-0.2.0-arm64-v8a.apk"),
            asset("OpenGBox-0.2.0-x86_64.apk"),
        )
        assertEquals("OpenGBox-0.2.0-arm64-v8a.apk", UpdateAssetSelector.pick(assets, "arm64-v8a")?.name)
        assertEquals("OpenGBox-0.2.0-x86_64.apk", UpdateAssetSelector.pick(assets, "x86_64")?.name)
    }

    @Test
    fun `没有 ABI 匹配时退到 universal 再退到第一个`() {
        assertEquals(
            "OpenGBox-0.2.0-universal.apk",
            UpdateAssetSelector.pick(
                listOf(asset("OpenGBox-0.2.0-armeabi-v7a.apk"), asset("OpenGBox-0.2.0-universal.apk")),
                "arm64-v8a",
            )?.name,
        )
        assertEquals(
            "OpenGBox-0.2.0-armeabi-v7a.apk",
            UpdateAssetSelector.pick(listOf(asset("OpenGBox-0.2.0-armeabi-v7a.apk")), "arm64-v8a")?.name,
        )
        assertEquals(null, UpdateAssetSelector.pick(emptyList(), "arm64-v8a"))
    }

    @Test
    fun `排除未签名包，优先 release 而不是 debug`() {
        // 真实 Release 的资产顺序就是上传顺序（debug 在前），所以这条规则必须显式实现
        val assets = listOf(
            asset("OpenGBox-0.1.0-debug-648747a.apk"),
            asset("OpenGBox-0.1.0-release-unsigned-648747a.apk"),
            asset("SHA256SUMS.txt"),
        )
        // 未签名包装不上：有 debug 可选时挑 debug
        assertEquals(
            "OpenGBox-0.1.0-debug-648747a.apk",
            UpdateAssetSelector.pick(assets, "arm64-v8a")?.name,
        )
    }

    @Test
    fun `同一发布里 debug 与已签名 release 同时存在时挑 release`() {
        val assets = listOf(
            asset("OpenGBox-0.2.0-debug-ab12cd3.apk"),
            asset("OpenGBox-0.2.0-release-ab12cd3.apk"),
        )
        // 两者签名不同，用 debug 覆盖已装的 release 会被系统拒绝
        assertEquals(
            "OpenGBox-0.2.0-release-ab12cd3.apk",
            UpdateAssetSelector.pick(assets, "arm64-v8a")?.name,
        )
    }

    @Test
    fun `只有未签名包时仍然返回它（好过什么都不给）`() {
        val assets = listOf(asset("OpenGBox-0.2.0-release-unsigned-ab12cd3.apk"))
        assertEquals(
            "OpenGBox-0.2.0-release-unsigned-ab12cd3.apk",
            UpdateAssetSelector.pick(assets, "arm64-v8a")?.name,
        )
    }

    @Test
    fun `debug 版更新只下 debug 包`() {
        val assets = listOf(
            asset("OpenGBox-0.1.1-release-e12d434-signed.apk"),
            asset("OpenGBox-0.1.1-release-unsigned-e12d434.apk"),
            asset("OpenGBox-0.1.1-debug-e12d434.apk"),
        )
        // 本机是 debug 签名：必须挑 debug（同签名才能覆盖安装）
        assertEquals(
            "OpenGBox-0.1.1-debug-e12d434.apk",
            UpdateAssetSelector.pick(assets, "arm64-v8a", preferDebug = true)?.name,
        )
    }

    @Test
    fun `正式版更新只下已签名 release 包`() {
        // 真实顺序：debug 排在最前面（上传顺序）
        val assets = listOf(
            asset("OpenGBox-0.1.1-debug-e12d434.apk"),
            asset("OpenGBox-0.1.1-release-e12d434-signed.apk"),
            asset("OpenGBox-0.1.1-release-unsigned-e12d434.apk"),
        )
        assertEquals(
            "OpenGBox-0.1.1-release-e12d434-signed.apk",
            UpdateAssetSelector.pick(assets, "arm64-v8a", preferDebug = false)?.name,
        )
    }

    @Test
    fun `没有同类资产时退回其它已签名包`() {
        val assets = listOf(
            asset("OpenGBox-0.2.0-debug-ab12cd3.apk"),
            asset("OpenGBox-0.2.0-release-unsigned-ab12cd3.apk"),
        )
        // 正式版本机 + 只有 debug 与 unsigned：优先 debug（unsigned 装不上）
        assertEquals(
            "OpenGBox-0.2.0-debug-ab12cd3.apk",
            UpdateAssetSelector.pick(assets, null, preferDebug = false)?.name,
        )
    }

    // ---------------------------------------------------------------- 检查更新分支

    @Test
    fun `有更新时给出 APK`() {
        val client = clientOf(
            mapOf(
                clientLatest() to HttpResult(200, releaseJson),
            ),
        )
        val check = client.check("0.1.0", "arm64-v8a")
        assertTrue("应为 Available：$check", check is UpdateCheck.Available)
        check as UpdateCheck.Available
        assertEquals("v0.2.0", check.release.tag)
        assertEquals("OpenGBox-0.2.0-arm64-v8a.apk", check.apk.name)
        assertFalse(check.prereleaseOnly)
    }

    @Test
    fun `同版本算已是最新`() {
        val client = clientOf(mapOf(clientLatest() to HttpResult(200, releaseJson)))
        val check = client.check("0.2.0")
        assertTrue("应为 UpToDate：$check", check is UpdateCheck.UpToDate)
    }

    @Test
    fun `仓库没有任何 Release 时回答 NoRelease 而不是失败`() {
        // GitHub 对"没有正式版"返回 404；列表也是空数组
        val client = clientOf(
            mapOf(
                clientLatest() to HttpResult(404, "{\"message\":\"Not Found\"}"),
                clientList() to HttpResult(200, "[]"),
            ),
        )
        assertEquals(UpdateCheck.NoRelease, client.check("0.1.0"))
    }

    @Test
    fun `只有预发布时退化为列表首条并标记`() {
        val preJson = releaseJson.replace("\"prerelease\": false", "\"prerelease\": true")
        val client = clientOf(
            mapOf(
                clientLatest() to HttpResult(404, "{\"message\":\"Not Found\"}"),
                clientList() to HttpResult(200, "[$preJson]"),
            ),
        )
        val check = client.check("0.1.0")
        assertTrue("应为 Available：$check", check is UpdateCheck.Available)
        assertTrue((check as UpdateCheck.Available).prereleaseOnly)
        assertTrue(check.release.prerelease)
    }

    @Test
    fun `限流时给出明确提示`() {
        val client = clientOf(mapOf(clientLatest() to HttpResult(403, "API rate limit exceeded")))
        val check = client.check("0.1.0")
        assertTrue("应为 Failed：$check", check is UpdateCheck.Failed)
        assertTrue((check as UpdateCheck.Failed).message.contains("限流"))
    }

    @Test
    fun `Release 里没有 APK 时说明白`() {
        val noApk = releaseJson.replace("OpenGBox-0.2.0-arm64-v8a.apk", "OpenGBox-0.2.0-arm64-v8a.zip")
        val client = clientOf(mapOf(clientLatest() to HttpResult(200, noApk)))
        val check = client.check("0.1.0")
        assertTrue("应为 Failed：$check", check is UpdateCheck.Failed)
        assertTrue((check as UpdateCheck.Failed).message.contains("没有可安装的 APK"))
    }

    @Test
    fun `网络异常不抛出而是 Failed`() {
        val client = GitHubUpdateClient(fetch = { throw java.io.IOException("no network") })
        val check = client.check("0.1.0")
        assertTrue("应为 Failed：$check", check is UpdateCheck.Failed)
        assertNotNull((check as UpdateCheck.Failed).message)
    }

    // ---------------------------------------------------------------- 工具

    private fun asset(name: String) = com.tony.opengbox.core.update.ReleaseAsset(
        name = name,
        url = "https://example.invalid/$name",
        size = 1L,
        sha256 = null,
    )

    private fun clientLatest() = GitHubUpdateClient().latestUrl()

    private fun clientList() = GitHubUpdateClient().listUrl()

    private fun clientOf(responses: Map<String, HttpResult>) = GitHubUpdateClient(
        fetch = { url -> responses[url] ?: HttpResult(404, "{\"message\":\"Not Found\"}") },
    )

    @Test
    fun `ReleaseInfo 资产过滤忽略大小写`() {
        val release = ReleaseInfo(
            tag = "v1",
            name = "v1",
            publishedAt = "",
            notes = "",
            prerelease = false,
            assets = listOf(asset("app.APK"), asset("app.apk.sha256")),
        )
        assertEquals(1, release.apkAssets().size)
        assertEquals("app.APK", release.apkAssets().first().name)
    }
}
