package com.tony.opengbox.core.preset

import android.content.Context
import android.net.Uri
import com.tony.opengbox.core.installer.AppInstaller
import com.tony.opengbox.core.installer.InstallOutcome
import com.tony.opengbox.core.storage.AppRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 预置组件管理：解析官方 Release → 下载 → 校验 → 装进容器（M4）。
 *
 * 设计约束（与 docs/10 一致）：
 * - 不内置 APK，只从官方仓库下载；
 * - 校验 size + sha256（GitHub 提供 digest 时），失败即中止；
 * - 安装走容器的 [AppInstaller]，与普通 APK 同一条路径。
 */
class PresetManager(
    private val context: Context,
    private val installer: AppInstaller,
    private val registry: AppRegistry,
) {

    data class Progress(val stage: String, val percent: Int = 0)

    suspend fun resolveLatest(preset: PresetPackage): Result<PresetRelease> =
        withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL(PresetCatalog.releaseApi).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "OpenGBox")
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                conn.disconnect()
                if (code !in 200..299) error("GitHub API HTTP $code：${body.take(160)}")

                val json = JSONObject(body)
                val version = json.optString("tag_name", json.optString("name", "unknown"))
                val assets = json.optJSONArray("assets") ?: error("Release 没有资产")
                val candidates = ArrayList<AssetInfo>(assets.length())
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    candidates += AssetInfo(
                        name = a.optString("name"),
                        url = a.optString("browser_download_url"),
                        size = a.optLong("size"),
                        digest = a.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
                    )
                }
                val picked = AssetSelector.select(candidates, preset)
                    ?: error("Release 中没有匹配 ${preset.assetPattern} 的 APK")
                PresetRelease(
                    preset = preset,
                    versionName = version,
                    downloadUrl = picked.url,
                    size = picked.size,
                    digest = picked.digest,
                )
            }
        }

    suspend fun download(release: PresetRelease, onProgress: (Progress) -> Unit = {}): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(context.cacheDir, "preset").apply { mkdirs() }
                val target = File(dir, "${release.preset.packageName}-${release.versionName}.apk")

                onProgress(Progress("下载 ${release.preset.displayName}"))
                val conn = (URL(release.downloadUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "OpenGBox")
                }
                if (conn.responseCode !in 200..299) error("下载失败 HTTP ${conn.responseCode}")

                val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.size
                var copied = 0L
                conn.inputStream.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            copied += read
                            if (total > 0) {
                                onProgress(Progress("下载 ${release.preset.displayName}", ((copied * 100) / total).toInt()))
                            }
                        }
                    }
                }
                conn.disconnect()

                if (release.size > 0 && target.length() != release.size) {
                    target.delete()
                    error("大小不一致：${target.length()} != ${release.size}")
                }

                release.digest?.removePrefix("sha256:")?.let { expected ->
                    val actual = sha256(target)
                    if (!actual.equals(expected, ignoreCase = true)) {
                        target.delete()
                        error("sha256 校验失败")
                    }
                }

                onProgress(Progress("校验通过"))
                target
            }
        }

    suspend fun install(preset: PresetPackage, apk: File): InstallOutcome = installer.installFile(apk)

    suspend fun installFromUri(uri: Uri): InstallOutcome = installer.install(uri)

    fun installedVersion(packageName: String): Pair<String, Long>? =
        registry.find(packageName)?.let { it.versionName to it.versionCode }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
