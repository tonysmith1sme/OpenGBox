package com.tony.opengbox.core.onboarding

import android.content.Context
import com.tony.opengbox.core.installer.InstallOutcome
import com.tony.opengbox.core.preset.BundledPreset
import com.tony.opengbox.core.preset.PresetCatalog
import com.tony.opengbox.core.preset.PresetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 首次引导里的"一键装商店"。
 *
 * 两个渠道各有各的固定来源：
 *
 * - **Play Store**：优先用内置包（{@code assets/preset}，离线也能装，装完就有 GMS 服务）；
 *   没有内置包时回落到 microG 官方 Release。
 * - **Aurora Store**：F-Droid 官方仓库。先去包页面解析出当前版本的 APK 直链，
 *   而不是把版本号写死 —— 否则 F-Droid 一升级就 404。
 *
 * 下载完都会校验：大小、APK 魔数、以及用 `PackageManager.getPackageArchiveInfo`
 * 确认包名确实是预期的那个，避免把 HTML 错误页当 APK 装进容器。
 */
class StoreInstaller(private val context: Context) {

    /** 进度回调：stage 是给人看的文案，percent < 0 表示无进度可报。 */
    data class Progress(val stage: String, val percent: Int = -1)

    private val presetManager by lazy { com.tony.opengbox.core.ContainerEngine.get(context).presets }

    /**
     * 当前渠道是否已经在容器里了（已装则直接算成功，不重复下载）。
     *
     * Play Store 需要额外判一次：microG 的商店伴侣**同样叫 `com.android.vending`**，
     * 而它通常在内置预置包里已经装进容器了。只看包名会导致"点一下直接说已安装"，
     * 真的 Google Play Store 永远下不下来。
     *
     * 两者的版本号格式差别明显：microG 是 `0.3.18.xxxxx-hw`，Google 的是 `54.x.y`。
     */
    fun installedVersion(channel: StoreChannel): String? {
        val installed = presetManager.installedVersion(channel.packageName)?.first ?: return null
        return when (channel) {
            StoreChannel.PLAY_STORE ->
                installed.takeIf { isGooglePlayStoreVersion(it) }

            StoreChannel.AURORA -> installed
        }
    }

    /** 主版本号 ≥ 20 视为 Google 官方版（microG 伴侣是 0.x）。 */
    private fun isGooglePlayStoreVersion(versionName: String): Boolean {
        val major = versionName.substringBefore('.').toIntOrNull() ?: return false
        return major >= 20
    }

    suspend fun install(
        channel: StoreChannel,
        onProgress: (Progress) -> Unit = {},
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            installedVersion(channel)?.let { return@runCatching "${channel.displayName} $it 已经在容器里" }
            when (channel) {
                StoreChannel.PLAY_STORE -> installPlayStore(onProgress)
                StoreChannel.AURORA -> installAurora(onProgress)
            }
        }
    }

    // ---------------------------------------------------------------- Play Store

    /**
     * Google 官方 Play Store：从 APKMirror 抓最新版本、下载、校验后装进容器。
     *
     * 这条链路走的是 APKMirror 的 HTML（四跳解析，见 [ApkMirrorResolver]），
     * 因为它没有公开 API。任何一跳失败都抛出明确原因，UI 会提示改用「自行导入」。
     */
    private suspend fun installPlayStore(onProgress: (Progress) -> Unit): String {
        val resolver = ApkMirrorResolver { line ->
            // 解析过程的细节只在内部记录，UI 上显示的是下面的阶段文案
            android.util.Log.d("OpenGBoxOnboarding", line)
        }
        val resolved = runCatching {
            resolver.resolvePlayStore { stage -> onProgress(Progress(stage)) }
        }.getOrElse { e ->
            // Cloudflare 拒绝程序化访问：交给 UI 用系统浏览器打开，下载完再走「自行导入」
            val text = e.message.orEmpty()
            if (text.contains("403") || text.contains("HTTP 4")) {
                throw BrowserFallbackRequired(
                    url = "https://www.apkmirror.com/apk/google-inc/google-play-store/",
                    message = "APKMirror 拒绝程序化访问（Cloudflare），已改用浏览器",
                )
            }
            throw e
        }

        val dir = File(context.cacheDir, "onboarding").apply { mkdirs() }
        val target = File(dir, "play-store-${resolved.version}.apk")
        try {
            onProgress(Progress("下载 Play Store ${resolved.version}"))
            resolver.download(resolved, target) { percent ->
                onProgress(Progress("下载 Play Store ${resolved.version}", percent))
            }

            onProgress(Progress("校验安装包"))
            verifyApk(target, StoreChannel.PLAY_STORE.packageName)

            onProgress(Progress("安装到容器"))
            return when (val outcome = com.tony.opengbox.core.ContainerEngine.get(context)
                .installer.installFile(target)) {
                is InstallOutcome.Success -> {
                    onProgress(Progress("完成", 100))
                    "已安装 Play Store ${resolved.version}"
                }

                is InstallOutcome.Failure -> error(outcome.reason)
            }
        } finally {
            target.delete()
        }
    }

    // ---------------------------------------------------------------- Aurora

    private suspend fun installAurora(onProgress: (Progress) -> Unit): String {
        onProgress(Progress("查询 F-Droid 上的最新版本"))
        val url = resolveLatestApkUrl(FDROID_PAGE, FDROID_APK_PREFIX)
            ?: error("没能从 F-Droid 解析到 APK 链接，请改用「自行导入」")

        val dir = File(context.cacheDir, "onboarding").apply { mkdirs() }
        val target = File(dir, "aurora-${System.currentTimeMillis()}.apk")

        try {
            onProgress(Progress("下载 Aurora Store"))
            download(url, target) { percent -> onProgress(Progress("下载 Aurora Store", percent)) }

            onProgress(Progress("校验安装包"))
            verifyApk(target, StoreChannel.AURORA.packageName)

            onProgress(Progress("安装到容器"))
            return when (val outcome = com.tony.opengbox.core.ContainerEngine.get(context)
                .installer.installFile(target)) {
                is InstallOutcome.Success -> {
                    onProgress(Progress("完成", 100))
                    "已安装 ${outcome.app.label} ${outcome.app.versionName}"
                }

                is InstallOutcome.Failure -> error(outcome.reason)
            }
        } finally {
            target.delete()
        }
    }

    /** 从 F-Droid 包页面里取当前版本的 APK 直链（页面上第一个匹配即最新版）。 */
    private fun resolveLatestApkUrl(page: String, prefix: String): String? = runCatching {
        val conn = (URL(page).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "OpenGBox")
        }
        try {
            if (conn.responseCode !in 200..299) return null
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            Regex(Regex.escape(prefix) + """\d+\.apk""").find(html)?.value
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun download(url: String, target: File, onProgress: (Int) -> Unit) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "OpenGBox")
        }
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
    }

    /** APK 魔数 + 包名双重校验：防止把 HTML 错误页当成安装包装进容器。 */
    private fun verifyApk(apk: File, expectedPackage: String) {
        val head = ByteArray(4)
        apk.inputStream().use { it.read(head) }
        val isZip = head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() // "PK"
        if (!isZip) error("下载到的不是 APK（文件头不是 ZIP）")

        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
            ?: error("无法解析 APK，可能文件不完整")
        if (info.packageName != expectedPackage) {
            error("包名不符：期望 $expectedPackage，实际 ${info.packageName}")
        }
    }

    private companion object {
        const val FDROID_PAGE = "https://f-droid.org/packages/com.aurora.store/"
        const val FDROID_APK_PREFIX = "https://f-droid.org/repo/com.aurora.store_"
    }
}
