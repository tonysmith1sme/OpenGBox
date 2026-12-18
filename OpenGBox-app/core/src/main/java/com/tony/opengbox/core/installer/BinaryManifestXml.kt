package com.tony.opengbox.core.installer

import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/** Read the current APK inode. ResourcesManager can retain an older manifest
 * after an atomic replacement at the same path. No platform-private XML API. */
internal object BinaryManifestXml {
    private const val ANDROID = "http://schemas.android.com/apk/res/android"
    private const val MAX_BYTES = 16 * 1024 * 1024
    private const val START = 0x0102
    private const val END = 0x0103

    class Attributes internal constructor(
        private val values: Map<String, String>,
        private val android: Map<String, String>,
        private val references: Map<String, Int>,
    ) {
        operator fun get(key: String) = android[key] ?: values[key]
        fun plain(key: String) = values[key]
        fun androidResourceId(key: String): Int = references[key] ?: 0
        fun android(key: String, resolve: (Int) -> String) = references[key]?.let(resolve) ?: android[key]
    }

    fun visit(apk: File, event: (start: Boolean, depth: Int, tag: String, attrs: Attributes) -> Unit) {
        val bytes = ZipFile(apk).use { zip ->
            val entry = requireNotNull(zip.getEntry("AndroidManifest.xml"))
            require(entry.size in 8L..MAX_BYTES.toLong())
            val result = ByteArray(entry.size.toInt())
            DataInputStream(zip.getInputStream(entry)).use {
                it.readFully(result)
                require(it.read() == -1)
            }
            result
        }
        parse(bytes, event)
    }

    internal fun parse(bytes: ByteArray, event: (Boolean, Int, String, Attributes) -> Unit) {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size in 8..MAX_BYTES && buf.u16(0) == 3)
        val limit = buf.getInt(4)
        var at = buf.u16(2)
        require(at in 8..limit && limit <= bytes.size)
        var strings = emptyArray<String>()
        val stack = ArrayDeque<String>()
        val empty = Attributes(emptyMap(), emptyMap(), emptyMap())
        var root = false
        while (at < limit) {
            require(limit - at >= 8)
            val type = buf.u16(at)
            val header = buf.u16(at + 2)
            val size = buf.getInt(at + 4)
            require(header >= 8 && size in header..(limit - at))
            val end = at + size
            val ext = at + header
            when (type) {
                0x0001 -> {
                    require(strings.isEmpty() && !root)
                    strings = readPool(buf, at, header, end)
                }
                START, END -> {
                    require(header >= 16 && end - ext >= 8)
                    val name = strings[buf.getInt(ext + 4)]
                    if (type == START) {
                        require(stack.size < 256 && (!root || stack.isNotEmpty()))
                        root = true
                        stack.addLast(name)
                        event(true, stack.size, name, attributes(buf, ext, end, strings))
                    } else {
                        require(stack.lastOrNull() == name)
                        event(false, stack.size, name, empty)
                        stack.removeLast()
                    }
                }
            }
            at = end
        }
        require(root && stack.isEmpty())
    }

    private fun attributes(buf: ByteBuffer, ext: Int, end: Int, strings: Array<String>): Attributes {
        require(end - ext >= 20)
        val start = buf.u16(ext + 8)
        val size = buf.u16(ext + 10)
        val count = buf.u16(ext + 12)
        require(start >= 20 && size >= 20 && start.toLong() + count.toLong() * size <= end - ext)
        val plain = mutableMapOf<String, String>()
        val android = mutableMapOf<String, String>()
        val references = mutableMapOf<String, Int>()
        for (i in 0 until count) {
            val p = ext + start + i * size
            val ns = buf.getInt(p)
            val target = when {
                ns == -1 -> plain
                strings[ns] == ANDROID -> android
                else -> continue
            }
            val key = strings[buf.getInt(p + 4)]
            val data = buf.getInt(p + 16)
            val value = when (buf.get(p + 15).toInt() and 255) {
                0x01, 0x07 -> {
                    if (target === android) references[key] = data
                    continue
                }
                0x03 -> strings[data]
                0x10, 0x11 -> data.toString()
                0x12 -> (data != 0).toString()
                else -> strings.getOrNull(buf.getInt(p + 8)) ?: continue
            }
            target[key] = value
        }
        return Attributes(plain, android, references)
    }

    private fun ByteBuffer.u16(index: Int) = getShort(index).toInt() and 65535

    private fun readPool(buf: ByteBuffer, at: Int, header: Int, end: Int): Array<String> {
        require(header >= 28)
        val count = buf.getInt(at + 8)
        require(count in 0..524288)
        val utf8 = buf.getInt(at + 16) and 0x100 != 0
        val start = buf.getInt(at + 20)
        require(start in header..(end - at) && count in 0..((start - header) / 4))
        val strings = at + start
        var remaining = end - strings
        val decoded = HashMap<Int, String>()
        return Array(count) { i ->
            val offset = buf.getInt(at + header + i * 4)
            require(offset >= 0 && offset < end - strings)
            decoded.getOrPut(offset) {
                var pos = strings + offset
                fun length8(): Int {
                    val n = buf.get(pos++).toInt() and 255
                    return if (n < 128) n else ((n and 127) shl 8) or (buf.get(pos++).toInt() and 255)
                }
                val length = if (utf8) {
                    length8() // number of UTF-16 code units
                    length8()
                } else {
                    val n = buf.u16(pos)
                    pos += 2
                    val units = if (n < 32768) n else {
                        val low = buf.u16(pos)
                        pos += 2
                        ((n and 32767) shl 16) or low
                    }
                    require(units <= (end - pos) / 2)
                    units * 2
                }
                require(length <= end - pos && length <= remaining)
                remaining -= length
                String(buf.array(), pos, length, if (utf8) Charsets.UTF_8 else Charsets.UTF_16LE)
            }
        }
    }
}
