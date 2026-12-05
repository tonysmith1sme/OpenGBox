package com.tony.opengbox.core.update

/**
 * GitHub Release 查询（REST v3）。
 *
 * 端点（与官方文档一致，不需要 token）：
 * ```
 * GET https://api.github.com/repos/{owner}/{repo}/releases/latest   → 最新**正式**版
 * GET https://api.github.com/repos/{owner}/{repo}/releases?per_page=N → 列表（含预发布）
 * ```
 *
 * 为什么两个都要：
 * - `/releases/latest` 只返回正式版，仓库**一个 Release 都没有**时是 404；
 * - 只有预发布（prerelease）时 `/latest` 同样 404，但 `/releases` 有内容 ——
 *   这时退化成"最新的一条"，并标记 `prereleaseOnly`，UI 要明说这是预发布版。
 *
 * 未认证请求有速率限制（60 次/小时/IP）：403 时给出明确提示，而不是空手而归。
 */
class GitHubUpdateClient(
    private val owner: String = DEFAULT_OWNER,
    private val repo: String = DEFAULT_REPO,
    private val userAgent: String = "OpenGBox-Updater",
    /** 便于单测注入：默认走真实 HTTP。 */
    private val fetch: (String) -> HttpResult = { url -> HttpFetcher.get(url, userAgent) },
) {

    fun latestUrl(): String = "https://api.github.com/repos/$owner/$repo/releases/latest"

    fun listUrl(count: Int = 5): String =
        "https://api.github.com/repos/$owner/$repo/releases?per_page=$count"

    /**
     * 检查更新。
     *
     * @param localVersion 本机 `versionName`（如 `0.1.0`）
     * @param abiHint 本机首选 ABI（如 `arm64-v8a`），用于在多个 APK 资产里挑对的包
     * @param preferDebug 本机是不是 debug 签名装上的：是就下 debug 包，否则下 release 包。
     *   两者签名不同，装错必然被系统拒绝（INSTALL_FAILED_UPDATE_INCOMPATIBLE）。
     */
    fun check(
        localVersion: String,
        abiHint: String? = null,
        preferDebug: Boolean = false,
    ): UpdateCheck {
        val latest = runCatching { fetch(latestUrl()) }.getOrElse {
            return UpdateCheck.Failed("网络不可用：${it.javaClass.simpleName}: ${it.message}")
        }
        when {
            latest.code in 200..299 -> {
                val release = runCatching { ReleaseParser.parse(latest.body) }.getOrElse {
                    return UpdateCheck.Failed("Release 解析失败：${it.message}")
                }
                return decide(localVersion, release, abiHint, prereleaseOnly = false, preferDebug = preferDebug)
            }

            // 404 = 没有正式版（可能压根没有 Release，也可能只有预发布）
            latest.code == 404 -> {
                val list = runCatching { fetch(listUrl()) }.getOrElse {
                    return UpdateCheck.Failed("网络不可用：${it.javaClass.simpleName}: ${it.message}")
                }
                if (list.code !in 200..299) {
                    return UpdateCheck.Failed("GitHub API HTTP ${list.code}${hint(latest.body)}")
                }
                val releases = runCatching { ReleaseParser.parseList(list.body) }.getOrElse {
                    return UpdateCheck.Failed("Release 列表解析失败：${it.message}")
                }
                if (releases.isEmpty()) return UpdateCheck.NoRelease
                val release = releases.first()
                return decide(localVersion, release, abiHint, prereleaseOnly = true, preferDebug = preferDebug)
            }

            latest.code == 403 || latest.code == 429 ->
                return UpdateCheck.Failed("GitHub API 限流（HTTP ${latest.code}），稍后再试")

            else -> return UpdateCheck.Failed("GitHub API HTTP ${latest.code}${hint(latest.body)}")
        }
    }

    private fun decide(
        localVersion: String,
        release: ReleaseInfo,
        abiHint: String?,
        prereleaseOnly: Boolean,
        preferDebug: Boolean,
    ): UpdateCheck {
        if (!VersionComparator.isNewer(release.tag, localVersion)) {
            return UpdateCheck.UpToDate(localVersion, release.tag)
        }
        val apk = UpdateAssetSelector.pick(release.apkAssets(), abiHint, preferDebug)
            ?: return UpdateCheck.Failed("Release ${release.tag} 里没有可安装的 APK（资产：${release.assets.joinToString { it.name }}）")
        return UpdateCheck.Available(localVersion, release, apk, prereleaseOnly)
    }

    private fun hint(body: String): String =
        body.trim().take(120).let { if (it.isEmpty()) "" else "：$it" }

    companion object {
        const val DEFAULT_OWNER = "tonysmith1sme"
        const val DEFAULT_REPO = "OpenGBox"
    }
}

/** HTTP 结果（只留状态码与正文，便于单测构造）。 */
data class HttpResult(val code: Int, val body: String)

/** 极简 GET：GitHub API 不需要额外依赖，沿用仓库里 `PresetManager` 的写法。 */
object HttpFetcher {

    fun get(url: String, userAgent: String = "OpenGBox-Updater"): HttpResult {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            HttpResult(code, body)
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}

/** GitHub Release JSON → 数据类（字段名严格对齐 REST v3）。 */
object ReleaseParser {

    fun parse(body: String): ReleaseInfo = parseObject(org.json.JSONObject(body))

    fun parseList(body: String): List<ReleaseInfo> {
        val array = org.json.JSONArray(body)
        val out = ArrayList<ReleaseInfo>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            out += parseObject(obj)
        }
        return out
    }

    private fun parseObject(json: org.json.JSONObject): ReleaseInfo {
        val assetsJson = json.optJSONArray("assets")
        val assets = ArrayList<ReleaseAsset>(assetsJson?.length() ?: 0)
        if (assetsJson != null) {
            for (i in 0 until assetsJson.length()) {
                val a = assetsJson.optJSONObject(i) ?: continue
                assets += ReleaseAsset(
                    name = a.optString("name"),
                    url = a.optString("browser_download_url"),
                    size = a.optLong("size"),
                    sha256 = a.optString("digest")
                        .takeIf { it.startsWith("sha256:") }
                        ?.removePrefix("sha256:")
                        ?.takeIf { it.isNotBlank() },
                )
            }
        }
        return ReleaseInfo(
            tag = json.optString("tag_name", json.optString("name", "")),
            name = json.optString("name", ""),
            publishedAt = json.optString("published_at", json.optString("created_at", "")),
            notes = json.optString("body", ""),
            prerelease = json.optBoolean("prerelease", false),
            assets = assets,
        )
    }
}

/**
 * 从 Release 资产里挑一个可安装的 APK。
 *
 * 优先顺序（同一发布里可能同时挂了 arm64 / armeabi-v7a / x86_64 三个包）：
 * 1. 名字里带本机 ABI；
 * 2. 名字里带 `universal` 或 `all`（通用包）；
 * 3. 第一个 APK。
 */
object UpdateAssetSelector {

    /**
     * 从 Release 资产里挑一个可安装的 APK。
     *
     * 顺序（同一发布里可能同时挂着 debug / release-signed / release-unsigned）：
     * 1. 只认 `.apk`，并排除 `-unsigned`（未签名的包系统根本装不上）；
     * 2. **与本机构建类型一致**：debug 版只下 debug 包，正式版只下 release 包 ——
     *    两者签名不同，装错会被系统拒绝（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）；
     * 3. 名字里带本机 ABI 的优先，其次 `universal` / `all`；
     * 4. 兜底：没有同类资产时退回其它已签名 APK（好过"Release 里没有可安装的 APK"）。
     */
    fun pick(
        assets: List<ReleaseAsset>,
        abiHint: String? = null,
        preferDebug: Boolean = false,
    ): ReleaseAsset? {
        if (assets.isEmpty()) return null

        // 只认 .apk（Release 里常混着校验和、changelog、.apk.zip 之类的资产）
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }.ifEmpty { assets }

        // 未签名的包根本装不上：只要有别的选择就排除它们。
        val signed = apks.filterNot { it.name.contains("unsigned", ignoreCase = true) }.ifEmpty { apks }

        // 本机是哪种签名，就下哪种包
        val sameKind = signed.filter { isDebugAsset(it.name) == preferDebug }
        val pool = sameKind.ifEmpty { signed }

        if (abiHint != null) {
            pool.firstOrNull { it.name.contains(abiHint, ignoreCase = true) }?.let { return it }
        }
        pool.firstOrNull { it.name.contains("universal", ignoreCase = true) }?.let { return it }
        pool.firstOrNull { it.name.contains("all", ignoreCase = true) }?.let { return it }
        return pool.firstOrNull()
    }

    private fun isDebugAsset(name: String): Boolean = name.contains("debug", ignoreCase = true)
}
