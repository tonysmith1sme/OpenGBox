package com.tony.opengbox.core.engine.client

import java.security.MessageDigest

/** The primary WebView already uses the instance's private getDir("webview").
 * A second Android process cannot concurrently lock that same directory. */
internal object GuestWebProfile {
    fun secondarySuffix(instance: String, packageName: String, process: String?): String? {
        if (process.isNullOrBlank() || process == packageName) return null
        val hash = MessageDigest.getInstance("SHA-256").digest("$instance\u0000$process".toByteArray())
        return buildString {
            append("ogb_")
            for (i in 0 until 16) {
                val n = hash[i].toInt() and 255
                append(HEX[n ushr 4])
                append(HEX[n and 15])
            }
        }
    }

    private const val HEX = "0123456789abcdef"
}
