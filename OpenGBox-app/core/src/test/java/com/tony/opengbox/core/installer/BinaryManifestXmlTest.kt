package com.tony.opengbox.core.installer

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BinaryManifestXmlTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun utf8AndUtf16KeepTheSameNamespaceAndElementOrder() {
        for (utf8 in listOf(true, false)) {
            var depth = 0
            val names = mutableListOf<String>()
            BinaryManifestXml.parse(manifest(utf8)) { start, level, tag, attrs ->
                if (start) {
                    assertEquals(++depth, level)
                    if (tag == "manifest") assertEquals("fixture.app", attrs.plain("package"))
                    if (tag == "activity") {
                        assertNull(attrs.plain("name"))
                        names += requireNotNull(attrs.android("name") { error("unexpected resource") })
                    }
                } else assertEquals(depth--, level)
            }
            assertEquals(0, depth)
            assertEquals(listOf(".首页", ".Main"), names)
        }
    }

    @Test fun requireBothLauncherConditionsInOneFilter() {
        val file = dir.newFile("launcher.apk")
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("AndroidManifest.xml"))
            it.write(manifest(true))
            it.closeEntry()
        }
        assertEquals("fixture.app/fixture.app.Main", ManifestLauncher.resolve(file).component)
    }

    @Test fun rejectInvalidHeadersAndIncompleteHierarchy() {
        val valid = manifest(true)
        fun rejected(bytes: ByteArray) {
            assertTrue(runCatching { BinaryManifestXml.parse(bytes) { _, _, _, _ -> } }.isFailure)
        }
        rejected(valid.copyOf(7))
        rejected(valid.copyOf(valid.size - 1))
        rejected(valid.clone().also { it[10] = 0 }) // pool header
        rejected(valid.clone().also { it[19] = 127 }) // impossible string count
        rejected(valid.copyOf(valid.size - 24).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(4, it.size)
        })
    }

    /** Small independent AXML writer for both string encodings. */
    private fun manifest(utf8: Boolean): ByteArray {
        val ns = "http://schemas.android.com/apk/res/android"
        val main = "android.intent.action.MAIN"
        val category = "android.intent.category.LAUNCHER"
        val pool = listOf(ns, "manifest", "package", "fixture.app", "application", "activity",
            ".首页", ".Main", "name", "action", "category", "intent-filter", main, category)
        val b = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
        fun u16(n: Int) { b.putShort(n.toShort()) }
        fun int(n: Int) { b.putInt(n) }
        fun id(s: String) = pool.indexOf(s).also { check(it >= 0) }
        u16(3); u16(8); int(0)
        val start = b.position()
        u16(1); u16(28); int(0); int(pool.size); int(0); int(if (utf8) 256 else 0)
        val offset = 28 + pool.size * 4
        int(offset); int(0)
        b.position(start + offset)
        pool.forEachIndexed { i, s ->
            b.putInt(start + 28 + 4 * i, b.position() - start - offset)
            if (utf8) {
                val bytes = s.toByteArray()
                b.put(s.length.toByte()).put(bytes.size.toByte()).put(bytes).put(0)
            } else {
                u16(s.length); b.put(s.toByteArray(Charsets.UTF_16LE)); u16(0)
            }
        }
        while (b.position() % 4 != 0) b.put(0)
        b.putInt(start + 4, b.position() - start)
        fun tag(name: String, value: String? = null, children: () -> Unit = {}) {
            u16(0x102); u16(16); int(if (value == null) 36 else 56)
            int(1); int(-1); int(-1); int(id(name))
            u16(20); u16(20); u16(if (value == null) 0 else 1); u16(0); u16(0); u16(0)
            if (value != null) {
                val plain = name == "manifest"
                int(if (plain) -1 else id(ns)); int(id(if (plain) "package" else "name"))
                int(-1); u16(8); b.put(0).put(3); int(id(value))
            }
            children()
            u16(0x103); u16(16); int(24); int(1); int(-1); int(-1); int(id(name))
        }
        tag("manifest", "fixture.app") {
            tag("application") {
                tag("activity", ".首页") {
                    tag("intent-filter") { tag("action", main) }
                    tag("intent-filter") { tag("category", category) }
                }
                tag("activity", ".Main") {
                    tag("intent-filter") { tag("action", main); tag("category", category) }
                }
            }
        }
        b.putInt(4, b.position())
        return b.array().copyOf(b.position())
    }
}
