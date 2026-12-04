package com.tony.opengbox.core.store

import com.tony.opengbox.core.engine.utils.Hashes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 下载管线：把 [PlannedDownload] 取成本地文件。
 *
 * 约定（每一条都为了"装坏包"这件事不发生）：
 * 1. 先写 `*.part`，**边下载边算 sha256**，校验通过才 rename 成正式文件名；
 * 2. 目录里给了 size 就再核对长度；
 * 3. 支持 `https://` / `http://` / `file://`（本地分发与自测）；
 * 4. 失败即删除半成品，不留垃圾。
 */
class DownloadPipeline(
    private val log: (String) -> Unit = {},
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 120_000,
) {

    data class Result(val file: File?, val bytes: Long, val note: String)

    suspend fun download(
        plan: PlannedDownload,
        destDir: File,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): kotlin.Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            destDir.mkdirs()
            val target = File(destDir, plan.targetName)
            target.parentFile?.mkdirs()
            if (target.isFile && isComplete(target, plan)) {
                onProgress(target.length(), target.length())
                log("已存在且校验通过：${plan.targetName}")
                return@runCatching target
            }

            val part = File(target.parentFile, target.name + ".part")
            part.delete()

            val actualHash = open(plan.url).use { input ->
                val total = plan.size.takeIf { it > 0 } ?: 0L
                Hashes.copyAndHash(input, part) { copied -> onProgress(copied, total) }
            }

            if (plan.sha256 != null && actualHash != plan.sha256) {
                part.delete()
                error("sha256 不匹配（${plan.targetName}）：期望 ${plan.sha256}，实际 $actualHash")
            }
            if (plan.size > 0 && part.length() != plan.size) {
                part.delete()
                error("大小不匹配（${plan.targetName}）：期望 ${plan.size}，实际 ${part.length()}")
            }

            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                error("重命名失败：${part.name} → ${target.name}")
            }
            log("下载完成：${plan.targetName}（${target.length()} 字节）")
            target
        }
    }

    private fun isComplete(file: File, plan: PlannedDownload): Boolean {
        if (plan.size > 0 && file.length() != plan.size) return false
        val expected = plan.sha256 ?: return true
        return runCatching { Hashes.sha256(file) }.getOrNull() == expected
    }

    private fun open(url: String): java.io.InputStream {
        if (url.startsWith("file://")) {
            val path = url.removePrefix("file://")
            val f = File(path)
            require(f.isFile) { "本地文件不存在：$path" }
            return f.inputStream()
        }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "OpenGBox")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            error("HTTP $code：$url")
        }
        return conn.inputStream
    }
}
