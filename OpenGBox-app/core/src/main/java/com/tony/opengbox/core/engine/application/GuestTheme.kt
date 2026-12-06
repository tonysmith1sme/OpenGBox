package com.tony.opengbox.core.engine.application

import java.io.File
import java.util.zip.ZipFile

/**
 * 从 guest APK 的二进制清单里读 `<activity>` / `<application>` 的 `android:theme`。
 *
 * 为什么要自己解析：托管路径下系统是按**桩**的 manifest 解析主题的（桩只声明了一个
 * framework 主题），于是一进 guest 的 `onCreate` 就是
 * `IllegalStateException: You need to use a Theme.AppCompat theme (or descendant)`
 * —— Play Store 的每个界面都要求自己声明的 AppCompat 系主题。
 *
 * `ActivityInfo.theme` / `getThemeResource()` 都是 @hide 且我们自己的 PM 应答层不填，
 * 所以直接读 APK 里的 AXML 最稳。
 */
object GuestTheme {

    private const val ATTR_NAME = 0x01010003
    private const val ATTR_THEME = 0x01010000

    /** `application` 级主题（所有未显式声明 theme 的组件都用它）。 */
    fun applicationTheme(apk: File): Int? = parse(apk, null)

    /** 指定 Activity 的主题；它没声明就退回 application 级。 */
    fun activityTheme(apk: File, activityClass: String): Int? =
        parse(apk, activityClass) ?: applicationTheme(apk)

    private fun parse(apk: File, activityClass: String?): Int? = runCatching {
        ZipFile(apk).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml")
                ?: return@use null
            val bytes = zip.getInputStream(entry).readBytes()
            scan(bytes, activityClass)
        }
    }.onFailure {
        android.util.Log.i("OpenGBoxTheme", "解析清单失败：${it.javaClass.simpleName}: ${it.message}")
    }.getOrNull()

    private fun scan(b: ByteArray, activityClass: String?): Int? {
        val pool = stringPool(b)
        if (pool.isEmpty()) return null

        fun u16(i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
        fun u32(i: Int) = u16(i) or (u16(i + 2) shl 16)

        var applicationTheme: Int? = null
        var p = 8
        while (p + 8 <= b.size) {
            val type = u16(p)
            val size = u32(p + 4)
            if (size <= 0 || p + size > b.size) return applicationTheme
            if (type == 0x0102) { // START_TAG
                val ext = p + 16
                if (ext + 20 > b.size) return applicationTheme
                val nameIdx = u32(ext + 4)
                val attrStart = u16(ext + 8)
                val attrSize = u16(ext + 10)
                val attrCount = u16(ext + 12)
                val tag = pool.getOrNull(nameIdx) ?: ""
                if (tag == "application" || tag == "activity") {
                    var name: String? = null
                    var theme = 0
                    val attrBase = ext + attrStart
                    for (i in 0 until attrCount) {
                        val a = attrBase + i * attrSize
                        if (a + 20 > b.size) break
                        val nameRes = u32(a + 4)          // attr 的资源 id
                        val rawIdx = u32(a + 8)
                        val dataType = b[a + 15].toInt() and 0xFF
                        val data = u32(a + 16)
                        // 名字优先按资源 id 认（混淆过的清单里字符串池可能没有 "name"/"theme"）
                        val key = when (nameRes) {
                            ATTR_NAME -> "name"
                            ATTR_THEME -> "theme"
                            else -> rawIdx.takeIf { it != -1 }?.let { pool.getOrNull(it) }
                        }
                        when (key) {
                            "name" -> name = if (rawIdx != -1) pool.getOrNull(rawIdx) else pool.getOrNull(data)
                            "theme" -> theme = if (dataType == 0x01 /* REFERENCE */) data else -1
                        }
                    }
                    if (tag == "application" && theme > 0) applicationTheme = theme
                    if (tag == "activity" && activityClass != null && name == activityClass && theme > 0) {
                        return theme
                    }
                }
            }
            p += size
        }
        return applicationTheme
    }

    /** AXML 字符串池（UTF-8 与 UTF-16 两种编码都要处理）。 */
    private fun stringPool(b: ByteArray): List<String> {
        fun u16(i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
        fun u32(i: Int) = u16(i) or (u16(i + 2) shl 16)

        var p = 8
        while (p + 8 <= b.size) {
            val type = u16(p)
            val size = u32(p + 4)
            if (size <= 0 || p + size > b.size) break
            if (type == 0x0001) { // STRING_POOL
                val count = u32(p + 8)
                val flags = u32(p + 16)
                val stringsStart = u32(p + 20)
                val utf8 = (flags and 0x100) != 0
                val out = ArrayList<String>(count)
                for (i in 0 until count) {
                    val off = p + stringsStart + u32(p + 28 + i * 4)
                    if (off >= b.size) break
                    if (utf8) {
                        var q = off
                        var len = b[q].toInt() and 0xFF
                        if (len and 0x80 != 0) { q += 1; len = ((len and 0x7F) shl 8) or (b[q].toInt() and 0xFF) }
                        q += 1
                        var blen = b[q].toInt() and 0xFF
                        if (blen and 0x80 != 0) { q += 1; blen = ((blen and 0x7F) shl 8) or (b[q].toInt() and 0xFF) }
                        q += 1
                        out += String(b, q, blen.coerceAtMost(b.size - q), Charsets.UTF_8)
                    } else {
                        var q = off
                        var len = u16(q)
                        if (len and 0x8000 != 0) { len = ((len and 0x7FFF) shl 16) or u16(q + 2); q += 4 } else q += 2
                        out += String(b, q, (len * 2).coerceAtMost(b.size - q), Charsets.UTF_16LE)
                    }
                }
                return out
            }
            p += size
        }
        return emptyList()
    }
}
