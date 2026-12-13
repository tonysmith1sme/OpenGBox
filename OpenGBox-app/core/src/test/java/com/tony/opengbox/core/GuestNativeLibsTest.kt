package com.tony.opengbox.core

import com.tony.opengbox.core.engine.client.GuestNativeLibs
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GuestNativeLibsTest {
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
