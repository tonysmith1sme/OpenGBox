package com.tony.opengbox.core.engine.gms.proxy

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * 远程代签客户端（骨架）。
 *
 * 协议约定（可自建实现，见 docs/13）：
 * ```
 * POST {endpoint}
 * Authorization: Bearer {token}
 * Content-Type: application/json
 * { "package": "com.example", "nonce": "base64", "api": "play_integrity" }
 *
 * 200 → { "token": "<Play Integrity token（JWS）>", "expiresAt": 1764300000000 }
 * ```
 *
 * 服务端应运行在**具备官方 GMS 的真机或云机**上，调用 Play Integrity API 取真 token 后返回。
 * 客户端不伪造 verdict，只做转发。
 */
class RemoteAttestClient(private val settings: IntegritySettings) {

    data class Result(val ok: Boolean, val token: String?, val message: String)

    suspend fun requestToken(packageName: String, nonce: String, api: String): Result =
        withContext(Dispatchers.IO) {
            val endpoint = settings.remoteEndpoint
            if (!settings.isRemoteConfigured()) {
                return@withContext Result(false, null, "未配置远程代签端点")
            }
            runCatching {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    settings.remoteToken.takeIf { it.isNotBlank() }?.let {
                        setRequestProperty("Authorization", "Bearer $it")
                    }
                }
                val body = """{"package":"$packageName","nonce":"$nonce","api":"$api"}"""
                conn.outputStream.use { it.write(body.toByteArray()) }

                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                conn.disconnect()

                if (code !in 200..299) {
                    Result(false, null, "代签服务返回 HTTP $code：${text.take(200)}")
                } else {
                    val token = Regex("\"token\"\\s*:\\s*\"([^\"]+)\"")
                        .find(text)?.groupValues?.getOrNull(1)
                    if (token.isNullOrBlank()) {
                        Result(false, null, "代签服务响应缺少 token 字段")
                    } else {
                        Result(true, token, "ok")
                    }
                }
            }.getOrElse { t ->
                Result(false, null, "请求失败：${t.javaClass.simpleName}: ${t.message}")
            }
        }
}
