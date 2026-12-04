package com.tony.opengbox.core.engine.gms.proxy

import java.io.File
import java.util.zip.ZipFile

/**
 * 轻量 dex 字符串扫描器：直接解析 `classes*.dex` 的 string_ids 表，按关键字命中。
 *
 * 用途：在不运行应用的前提下，判断它用了哪些校验 SDK（Play Integrity / SafetyNet / DroidGuard /
 * Key Attestation / LVL / Widevine），从而决定用哪种兼容策略。
 */
object DexStringScanner {

    fun scan(apk: File, keywords: List<String>): Map<String, Int> {
        val hits = LinkedHashMap<String, Int>()
        runCatching {
            ZipFile(apk).use { zip ->
                zip.entries().asSequence()
                    .filter { it.name.matches(Regex("classes\\d*\\.dex")) }
                    .forEach { entry ->
                        val bytes = zip.getInputStream(entry).use { it.readBytes() }
                        scanDex(bytes, keywords, hits)
                    }
            }
        }
        return hits
    }

    private fun scanDex(bytes: ByteArray, keywords: List<String>, hits: MutableMap<String, Int>) {
        if (bytes.size < 0x70) return
        // header: string_ids_size @0x38, string_ids_off @0x3C
        val size = readInt(bytes, 0x38)
        val off = readInt(bytes, 0x3C)
        if (size <= 0 || off <= 0 || off + size * 4 > bytes.size) return

        for (i in 0 until size) {
            val stringOff = readInt(bytes, off + i * 4)
            if (stringOff <= 0 || stringOff >= bytes.size) continue

            val (len, dataStart) = readUleb128(bytes, stringOff)
            if (len <= 0 || dataStart + len > bytes.size) continue

            val text = String(bytes, dataStart, len, Charsets.UTF_8)
            keywords.forEach { kw ->
                if (text.contains(kw, ignoreCase = true)) {
                    hits[kw] = (hits[kw] ?: 0) + 1
                }
            }
        }
    }

    private fun readInt(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun readUleb128(b: ByteArray, off: Int): Pair<Int, Int> {
        var result = 0
        var shift = 0
        var index = off
        while (index < b.size) {
            val byte = b[index].toInt() and 0xFF
            result = result or ((byte and 0x7F) shl shift)
            index++
            if (byte and 0x80 == 0) break
            shift += 7
            if (shift > 28) break
        }
        return result to index
    }
}
