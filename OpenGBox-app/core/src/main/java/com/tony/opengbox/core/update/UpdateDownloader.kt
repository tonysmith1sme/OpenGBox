package com.tony.opengbox.core.update

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Release APK 下载器。
 *
 * 与容器安装路径的区别：这里落的是**宿主自己的** APK（自更新），
 * 所以走系统安装器，不进容器。
 *
 * 校验：GitHub 的 `digest`（`sha256:`）存在时必须一致；同时核对 `size`。
 * 任一不符就删文件报错 —— 半截的 APK 装上去只会得到一个"解析失败"。
 */
class UpdateDownloader(private val context: Context) {

    data class Progress(
        val stage: String,
        val percent: Int,
        val bytes: Long = 0L,
        val total: Long = 0L,
    )

    /** 下载目录（同时被 FileProvider 的 `cache-path` 暴露给安装器）。 */
    fun updateDir(): File = File(context.cacheDir, DIR).apply { mkdirs() }

    suspend fun download(
        release: ReleaseInfo,
        apk: ReleaseAsset,
        onProgress: (Progress) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val tag = release.tag.ifBlank { "latest" }.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val target = File(updateDir(), "OpenGBox-$tag.apk")
            if (target.isFile && target.length() > 0 && apk.size > 0 && target.length() == apk.size) {
                onProgress(Progress("已有完整下载包", 100, target.length(), apk.size))
                return@runCatching target
            }

            onProgress(Progress("连接中", 0))
            val conn = (java.net.URL(apk.url).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "OpenGBox-Updater")
                setRequestProperty("Accept", "application/octet-stream")
            }
            val code = conn.responseCode
            if (code !in 200..299) error("下载失败 HTTP $code")

            val total = conn.contentLengthLong.takeIf { it > 0 } ?: apk.size
            var copied = 0L
            val tmp = File(updateDir(), target.name + ".part")
            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        val percent = if (total > 0) ((copied * 100) / total).toInt() else 0
                        onProgress(Progress("下载中", percent, copied, total))
                    }
                }
            }
            runCatching { conn.disconnect() }

            if (apk.size > 0 && tmp.length() != apk.size) {
                tmp.delete()
                error("大小不一致：${tmp.length()} != ${apk.size}")
            }
            apk.sha256?.let { expected ->
                val actual = sha256(tmp)
                if (!actual.equals(expected, ignoreCase = true)) {
                    tmp.delete()
                    error("sha256 校验失败")
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            onProgress(Progress("下载完成", 100, target.length(), total))
            target
        }
    }

    fun clear() {
        runCatching { updateDir().listFiles()?.forEach { it.delete() } }
    }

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

    companion object {
        const val DIR = "update"

        /** FileProvider authority（manifest 里用 `${applicationId}.updates` 声明）。 */
        fun authorityFor(packageName: String): String = "$packageName.updates"
    }
}
