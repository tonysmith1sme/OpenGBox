package com.tony.opengbox.core.engine.utils

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** SHA-256 计算（纯 JDK，不依赖 Android，可 JVM 单测）。 */
object Hashes {

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha256(file: File): String = file.inputStream().use { sha256(it) }

    fun sha256(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
        return hex(md.digest())
    }

    /** 复制的同时算摘要，避免为了校验再读一遍 95 MB。 */
    fun copyAndHash(input: InputStream, target: File, onProgress: (Long) -> Unit = {}): String {
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        target.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
                out.write(buf, 0, n)
                total += n
                onProgress(total)
            }
        }
        return hex(md.digest())
    }

    private fun hex(digest: ByteArray): String = digest.joinToString("") { "%02x".format(it) }
}
