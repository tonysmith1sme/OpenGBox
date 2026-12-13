package com.tony.opengbox.core

import com.tony.opengbox.core.engine.client.GuestNativeLibs
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GuestNativeLibsTest {
    @Test fun corruptSplitFailsBeforeChangingExistingLibraries() {
        val root = Files.createTempDirectory("guest-libs-split").toFile()
        try {
            val apk = File(root, "base.apk")
            ZipOutputStream(apk.outputStream()).use {
                it.putNextEntry(ZipEntry("lib/x86_64/libtest.so"))
                it.write("new".toByteArray())
                it.closeEntry()
            }
            val broken = File(root, "config.apk").apply { writeText("not a zip") }
            val destination = File(root, "out/x86_64").apply { mkdirs() }
            val existing = File(destination, "libtest.so").apply { writeText("old") }
            try {
                GuestNativeLibs(File(root, "out"), listOf("x86_64")).extract(listOf(apk, broken))
                fail("Corrupt split must fail the scan")
            } catch (expected: java.io.IOException) {
                assertTrue(expected.message!!.contains("config.apk"))
            }
            assertEquals("old", existing.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun failedReplacementPreservesPreviousLibrary() {
        val root = Files.createTempDirectory("guest-libs-failure").toFile()
        try {
            val target = File(root, "libtest.so").apply { writeText("working") }
            val broken = object : java.io.InputStream() {
                override fun read(): Int = throw java.io.IOException("injected read failure")
            }
            try {
                GuestNativeLibs.replaceLibrary(target, broken, 4, 0)
                fail("Read failure must propagate")
            } catch (expected: java.io.IOException) { }
            assertEquals("working", target.readText())
            assertEquals(listOf("libtest.so"), root.listFiles()!!.map { it.name })
            try {
                GuestNativeLibs.replaceLibrary(target, "bad".byteInputStream(), 3, 0)
                fail("Checksum mismatch must reject replacement")
            } catch (expected: IllegalStateException) { }
            assertEquals("working", target.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun sameSizeUpdateReplacesNativeLibrary() {
        val root = Files.createTempDirectory("guest-libs").toFile()
        try {
            val apk = File(root, "base.apk")
            fun write(value: String) {
                ZipOutputStream(apk.outputStream()).use {
                    it.putNextEntry(ZipEntry("lib/x86_64/libtest.so"))
                    it.write(value.toByteArray())
                    it.closeEntry()
                }
            }
            val extractor = GuestNativeLibs(File(root, "out"), listOf("x86_64"))
            write("old1")
            extractor.extract(apk)
            write("new2")
            val result = extractor.extract(apk)
            assertEquals("new2", File(result.libDir, "libtest.so").readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun onlyDirectNativeLibraryEntriesSelectAbi() {
        assertNull(GuestNativeLibs.entryAbi("lib/../libbad.so"))
        assertNull(GuestNativeLibs.entryAbi("lib/arm64-v8a/nested/libbad.so"))
        assertNull(GuestNativeLibs.entryAbi("lib/arm64-v8a/readme.txt"))
        assertEquals("arm64-v8a", GuestNativeLibs.entryAbi("lib/arm64-v8a/libok.so"))
    }
}
