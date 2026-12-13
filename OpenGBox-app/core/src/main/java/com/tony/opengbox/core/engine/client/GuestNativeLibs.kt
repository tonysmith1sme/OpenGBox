package com.tony.opengbox.core.engine.client

import android.os.Build
import java.io.File
import java.util.zip.ZipFile

/**
 * guest APK 的 native 库解包。
 *
 * 为什么必须有这一步：容器里 guest 与宿主同进程，`System.loadLibrary("foo")` 走的是
 * guest 的 ClassLoader，而 `PathClassLoader` **没有** native 搜索路径。
 * microG 这种 APK 带 5 个 `.so`（每个 ABI 都有），不解出来就会在 JNI 初始化时崩。
 *
 * 做法：把 APK 里 `lib/<首选 ABI>/ *.so` 解到容器私有目录，然后把这个目录作为
 * `DexClassLoader` 的 librarySearchPath（见 [GuestLoader.create]），
 * 同时写进 guest `ApplicationInfo.nativeLibraryDir`。
 */
class GuestNativeLibs(
    private val destBase: File,
    private val supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
) {

    data class Result(
        val libDir: File?,
        /** 实际解包的 ABI；null 表示该 APK 没有可用 ABI 的库 */
        val abi: String?,
        val files: List<String>,
    ) {
        val hasLibs: Boolean get() = libDir != null && files.isNotEmpty()
    }

    fun extract(apk: File): Result = extract(listOf(apk))

    /**
     * 多 APK 版本：split 里也可能带 `lib/<abi>/`（ABI 配置 split），所以要把它们一起解。
     */
    fun extract(apks: List<File>): Result {
        val present = LinkedHashSet<String>()
        apks.forEach { apk ->
            try {
                ZipFile(apk).use { zip -> zip.entries().asSequence().mapNotNull { entryAbi(it.name) }.forEach { present += it } }
            } catch (failure: Exception) {
                throw java.io.IOException("Cannot scan native libraries in ${apk.name}", failure)
            }
        }
        if (present.isEmpty()) return Result(null, null, emptyList())

        val abi = pickAbi(supportedAbis, present.toList()) ?: return Result(null, null, emptyList())
        val dir = File(destBase, abi).apply { mkdirs() }

        val extracted = ArrayList<String>(8)
        apks.forEach { apk ->
            try {
                ZipFile(apk).use { zip ->
                    zip.entries().asSequence()
                        .filter { entryAbi(it.name) == abi && it.name.endsWith(".so") && !it.isDirectory }
                        .forEach { entry ->
                            val name = entry.name.substringAfterLast('/')
                            val target = File(dir, name)
                            val currentCrc = if (target.isFile && target.length() == entry.size) {
                                java.util.zip.CRC32().also { crc ->
                                    target.inputStream().use { input ->
                                        val buffer = ByteArray(16384)
                                        var count = input.read(buffer)
                                        while (count >= 0) {
                                            if (count > 0) crc.update(buffer, 0, count)
                                            count = input.read(buffer)
                                        }
                                    }
                                }.value
                            } else -1L
                            if (currentCrc != entry.crc) {
                                zip.getInputStream(entry).use { input ->
                                    replaceLibrary(target, input, entry.size, entry.crc)
                                }
                            }
                            // 必须可执行，否则 dlopen 会以 EACCES 失败
                            target.setReadable(true, false)
                            target.setExecutable(true, false)
                            if (name !in extracted) extracted += name
                        }
                }
            } catch (failure: Exception) {
                throw java.io.IOException("Cannot extract native libraries from ${apk.name}", failure)
            }
        }

        return Result(dir.takeIf { extracted.isNotEmpty() }, abi, extracted)
    }

    companion object {
        internal fun replaceLibrary(target: File, input: java.io.InputStream, size: Long, crc: Long) {
            val staging = File.createTempFile(".native-", ".tmp", target.parentFile)
            try {
                val checksum = java.util.zip.CRC32()
                val copied = java.io.FileOutputStream(staging).use { output ->
                    val count = java.util.zip.CheckedInputStream(input, checksum).copyTo(output)
                    output.fd.sync()
                    count
                }
                check(copied == size && checksum.value == crc) { "Native library integrity mismatch" }
                staging.setReadable(true, false)
                staging.setExecutable(true, false)
                java.nio.file.Files.move(staging.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally { staging.delete() }
        }

        /** `lib/arm64-v8a/libfoo.so` → `arm64-v8a`；不是 lib 条目返回 null。 */
        fun entryAbi(entryName: String): String? {
            if (!entryName.startsWith("lib/") || !entryName.endsWith(".so")) return null
            val parts = entryName.split('/')
            return if (parts.size == 3 && parts[1].isNotEmpty() && parts[1] != ".."
                && parts[2].isNotEmpty() && '\\' !in entryName) parts[1] else null
        }

        /** 按设备首选顺序取交集：设备最优先的 ABI 有库就用它。 */
        fun pickAbi(supported: List<String>, present: List<String>): String? =
            supported.firstOrNull { it in present }
    }
}
