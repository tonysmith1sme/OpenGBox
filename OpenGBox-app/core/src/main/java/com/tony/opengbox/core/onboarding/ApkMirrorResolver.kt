package com.tony.opengbox.core.onboarding

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 从 APKMirror 解析 Google Play Store 的下载直链。
 *
 * APKMirror 没有公开 API，整个链路是纯 HTML 抓取，共四跳：
 *
 * ```
 * 1. 包页面  /apk/google-inc/google-play-store/
 *      → 抓出所有 ...-release/ 链接，取版本号最大的一页（页面里同时混着
 *        changelog 引用的老版本，不能"取第一个"）
 * 2. 版本页  .../google-play-store-<ver>-release/
 *      → 列出该版本的全部变体，每个变体是一个 ...-android-apk-download/ 页
 * 3. 变体页  .../<variant>-android-apk-download/
 *      → 页面里带 key：`.../download/?key=<token>`
 * 4. 中转页  .../<variant>-android-apk-download/download/?key=<token>
 *      → 返回"下载即将开始"的 HTML，里面还有一跳
 * 5. 下载页  /wp-content/themes/APKMirror/download.php?id=<id>&key=<token2>
 *      → 302 到 downloadr2.apkmirror.com 上的真正 APK
 * ```
 *
 * 变体分 APK 与 BUNDLE（split 包）两类，我们只能装单 APK，所以第 2 步之后
 * 逐个探测、跳过 bundle。每跳都带上一跳的 Referer 与浏览器 UA —— 这两样缺失时
 * APKMirror 会直接回 403。
 */
class ApkMirrorResolver(
    private val log: (String) -> Unit = {},
) {

    data class Resolved(
        val version: String,
        val pageUrl: String,
        val downloadUrl: String,
    )

    /**
     * @param onStage 每跳的阶段提示（给 UI 用）
     */
    suspend fun resolvePlayStore(onStage: (String) -> Unit = {}): Resolved = withContext(Dispatchers.IO) {
        onStage("读取 APKMirror 版本列表")
        val pkgHtml = getText(PACKAGE_PAGE, referer = null)

        val latest = latestRelease(pkgHtml)
            ?: error("没在 APKMirror 上找到 Google Play Store 的版本页")
        val releaseUrl = "$APKMIRROR$latest"
        val version = versionOf(latest)
        log("最新版本：$version（$releaseUrl）")

        onStage("查看 $version 的可用变体")
        val releaseHtml = getText(releaseUrl, referer = PACKAGE_PAGE)
        val candidates = variantPages(releaseHtml)
        if (candidates.isEmpty()) error("版本页里没有可用的下载变体")

        // 逐个探测：跳过 BUNDLE（split 包），只要单 APK
        for ((index, path) in candidates.withIndex()) {
            val pageUrl = "$APKMIRROR$path"
            onStage("检查变体 ${index + 1}/${candidates.size}")
            val variantHtml = runCatching { getText(pageUrl, referer = releaseUrl) }.getOrNull() ?: continue
            if (!variantHtml.contains("Download APK", ignoreCase = false)) continue
            val intermediate = keyLink(variantHtml) ?: continue
            // 中转页里才有真正的 download.php 直链
            val intermediateHtml = runCatching {
                getText("$APKMIRROR$intermediate", referer = pageUrl)
            }.getOrNull() ?: continue
            val finalKey = finalKeyLink(intermediateHtml) ?: continue
            log("命中单 APK：$pageUrl")
            return@withContext Resolved(
                version = version,
                pageUrl = pageUrl,
                downloadUrl = "$APKMIRROR$finalKey",
            )
        }
        error("所有变体都是 BUNDLE（split 包），无法作为单 APK 安装")
    }

    /** 把 APKMirror 上的 APK 下载到本地文件。 */
    suspend fun download(
        resolved: Resolved,
        target: File,
        onProgress: (Int) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        val conn = open(resolved.downloadUrl, referer = resolved.pageUrl)
        try {
            if (conn.responseCode !in 200..299) error("下载失败 HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            var copied = 0L
            conn.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        if (total > 0) onProgress(((copied * 100) / total).toInt())
                    }
                }
            }
            if (copied <= 0L) error("下载到的文件是空的")
        } finally {
            conn.disconnect()
        }
        target
    }

    // ---------------------------------------------------------------- 解析

    /**
     * 从包页面挑出"版本号最大"的 release 页。
     *
     * 不能取第一个匹配：页面里 changelog 会引用 8.0.22 / 14.0.33 这类老版本，
     * 而它们也长得一样。
     */
    private fun latestRelease(html: String): String? {
        val matches = RELEASE_LINK.findAll(html).map { it.value }.toSet()
        if (matches.isEmpty()) return null
        return matches.maxByOrNull { versionKey(versionOf(it)) }
    }

    /** 版本页里所有变体下载页的路径（保持页面顺序，通常新变体在前）。 */
    private fun variantPages(html: String): List<String> =
        VARIANT_LINK.findAll(html).map { it.value }.toSet().toList()

    /** 变体页里 `.../download/?key=<token>` 的相对链接。 */
    private fun keyLink(html: String): String? =
        KEY_LINK.find(html)?.value

    /** 中转页里真正指向文件的 `/wp-content/themes/APKMirror/download.php?id=..&key=..`。 */
    private fun finalKeyLink(html: String): String? =
        FINAL_KEY_LINK.find(html)?.value?.replace("&amp;", "&")

    private fun versionOf(releasePath: String): String =
        VERSION_IN_PATH.find(releasePath)?.groupValues?.get(1)?.replace('-', '.') ?: "0"

    /** 用数字段做可比较的键：`54.7.11` → 54*10000 + 7*100 + 11。 */
    private fun versionKey(version: String): Int {
        val parts = version.split('.').mapNotNull { it.toIntOrNull() }
        return (parts.getOrElse(0) { 0 } * 10000) +
            (parts.getOrElse(1) { 0 } * 100) +
            parts.getOrElse(2) { 0 }
    }

    // ---------------------------------------------------------------- HTTP

    private fun getText(url: String, referer: String?): String {
        val conn = open(url, referer)
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("APKMirror 返回 HTTP $code（$url）")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String, referer: String?): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 180_000
            instanceFollowRedirects = true
            // 缺 UA / Accept 时 APKMirror 会回 403
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "Chrome/126.0.0.0 Mobile Safari/537.36",
            )
            setRequestProperty(
                "Accept",
                "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            )
            setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            referer?.let { setRequestProperty("Referer", it) }
        }

    private companion object {
        const val APKMIRROR = "https://www.apkmirror.com"
        const val PACKAGE_PAGE = "$APKMIRROR/apk/google-inc/google-play-store/"

        /** 版本页路径（排除 tv/wear/automotive 等同类包）。 */
        val RELEASE_LINK = Regex(
            """/apk/google-inc/google-play-store/google-play-store-\d+(?:-\d+)+-release/""",
        )

        /** 变体下载页路径。 */
        val VARIANT_LINK = Regex(
            """/apk/google-inc/google-play-store/[^"'#]+/[^"'#]+-android-apk-download/""",
        )

        /** 下载直链（带 key）。 */
        val KEY_LINK = Regex(
            """/apk/google-inc/google-play-store/[^"'#]+/[^"'#]+-android-apk-download/download/\?key=[^"'&]+(?:&amp;[^"']*)?(?:&[^"']*)?""",
        )

        /** 中转页里的最终直链。 */
        val FINAL_KEY_LINK = Regex(
            """/wp-content/themes/APKMirror/download\.php\?id=\d+&(?:amp;)?key=[a-f0-9]+(?:&(?:amp;)?forcebaseapk=true)?""",
        )

        val VERSION_IN_PATH = Regex("""google-play-store-(\d+(?:-\d+)+)-release""")
    }
}
