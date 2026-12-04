package com.tony.opengbox.core.installer

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import java.io.File
import java.util.zip.ZipFile

/**
 * 从「APK 容器」里解出 base APK 与 split APK。
 *
 * 第三方商店和备份工具会把 App Bundle 的产物打成一个压缩包，常见几种：
 *
 * - `.apks`：bundletool 产物（内含 toc.pb，base 通常是 splits/base-master.apk 或 universal.apk）
 * - `.apks`：SAI / App Manager 打包（内含 meta.sai_v*.json 或 info.json，base 是 base.apk）
 * - `.xapk`：APKPure / APKCombo（内含 manifest.json，base 记在清单里）
 * - `.apkm`：APKMirror（内含 info.json，base 是 base.apk）
 * - `.apkx`：没有公开规范的扩展名，结构同 xapk
 *
 * 实现上**不解析这些清单元数据**，而是扫描压缩包里的全部 apk 条目，
 * 用 PackageManager.getPackageArchiveInfo 读出每个的 splitNames：
 * base 的 splitNames 为空，split 的有名字。
 *
 * 这样清单格式怎么变、甚至清单缺失都不影响识别，没有公开规范的 .apkx 也照样能开。
 */
class BundleExtractor(private val context: Context) {

    enum class Kind(val label: String) {
        APKS("APKS"),
        XAPK("XAPK"),
        APKM("APKM"),
        APKX("APKX"),
        ZIP("ZIP"),
    }

    data class Bundle(
        val base: File,
        val splits: List<File>,
        val kind: Kind,
        val packageName: String,
        val workDir: File,
        val splitNames: List<String> = emptyList(),
        // .xapk 常带游戏数据包（Android/obb/<pkg>/*.obb）
        val obb: List<File> = emptyList(),
    ) {
        /** 删除解压出来的临时文件。 */
        fun cleanup() {
            runCatching { workDir.deleteRecursively() }
        }
    }

    /**
     * 若是容器则返回解出的内容；普通单 APK 返回 null（交给原安装流程）。
     */
    fun extractIfContainer(file: File, workDir: File): Result<Bundle?> = runCatching {
        val kind = kindOf(file) ?: return@runCatching null

        val entries = ArrayList<String>()
        val obbEntries = ArrayList<String>()
        runCatching {
            ZipFile(file).use { zip ->
                zip.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
                    when {
                        e.name.endsWith(".apk", ignoreCase = true) -> entries += e.name
                        e.name.endsWith(".obb", ignoreCase = true) -> obbEntries += e.name
                    }
                }
            }
        }

        // 普通 APK 内部没有 apk 条目 → 不是容器
        if (entries.isEmpty()) return@runCatching null

        workDir.mkdirs()
        val extracted = ArrayList<Extracted>(entries.size)
        val obbFiles = ArrayList<File>(obbEntries.size)
        ZipFile(file).use { zip ->
            entries.forEachIndexed { index, name ->
                // 防 ZipSlip：条目名里的目录层级一律丢掉，只保留文件名
                val safeName = "part-$index-" + name.substringAfterLast('/')
                val target = File(workDir, safeName)
                zip.getInputStream(zip.getEntry(name)).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                extracted += Extracted(entryName = name, file = target, info = archiveInfo(target))
            }

            // OBB 与 APK 分开存放：安装时它们不去包目录，而是进容器的 external/obb
            obbEntries.forEach { name ->
                // OBB 与 APK 扩展名不同，直接用原名即可，安装时也按原名落盘
                val safeName = name.substringAfterLast('/')
                val target = File(workDir, safeName)
                zip.getInputStream(zip.getEntry(name)).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                obbFiles += target
            }
        }

        val baseCandidates = extracted.filter { it.info != null && isBase(it.info) }
        // 诊断：逐个报出条目名与解析结果，定位"找不到 base"到底是解析失败还是被当成 split
        extracted.forEach {
            android.util.Log.d(
                "OpenGBoxBundle",
                "entry=${it.entryName} size=${it.file.length()} " +
                    "info=${it.info?.packageName ?: "null"} split=${splitNameOf(it.info)}",
            )
        }
        val base = pickBase(baseCandidates)
            ?: error("压缩包里没有可用的 base APK（可能只含 split，或安装包损坏）")

        val packageName = base.info?.packageName
            ?: error("无法读取 base APK 的包名")

        val splits = extracted
            .filter { it.file != base.file }
            .filter { it.info?.packageName == packageName }
            .map { it.file }

        val splitNames = extracted
            .filter { it.file != base.file }
            .map { splitNameOf(it.info) }
            .filter { it.isNotEmpty() }

        // 其它包的、重复的 APK 直接删掉，别占着临时目录
        extracted.filter { it.file != base.file && it.file !in splits }
            .forEach { runCatching { it.file.delete() } }

        Bundle(
            base = base.file,
            splits = splits,
            kind = kind,
            packageName = packageName,
            workDir = workDir,
            splitNames = splitNames,
            obb = obbFiles,
        )
    }

    private class Extracted(
        val entryName: String,
        val file: File,
        val info: PackageInfo?,
    )

    private fun kindOf(file: File): Kind? = when (file.extension.lowercase()) {
        "apks" -> Kind.APKS
        "xapk" -> Kind.XAPK
        "apkm" -> Kind.APKM
        "apkx" -> Kind.APKX
        // 普通 APK 也会走到这里：里面没有 apk 条目时上面的判断会返回 null，
        // 所以列上它没有副作用，好处是"容器被改成 .apk"也能识别。
        "apk", "zip" -> Kind.ZIP
        else -> null
    }

    private fun archiveInfo(apk: File): PackageInfo? = runCatching {
        context.packageManager.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_ACTIVITIES)
    }.getOrNull()

    private fun isBase(info: PackageInfo?): Boolean = splitNameOf(info).isEmpty()

    private fun splitNameOf(info: PackageInfo?): String {
        if (info == null) return ""
        return BundleSplitRules.firstSplitName(
            packageSplitNames = info.splitNames,
            appSplitNames = info.applicationInfo?.splitNames,
        )
    }

    /**
     * 从候选里挑 base：优先各家约定好的文件名，命中不了再退回任意非 split 的 APK。
     */
    private fun pickBase(candidates: List<Extracted>): Extracted? {
        if (candidates.isEmpty()) return null
        return candidates.maxByOrNull { score(it.entryName) }
    }

    private fun score(entryName: String): Int {
        val lower = entryName.lowercase()
        return when {
            lower.endsWith("base-master.apk") -> 100
            lower == "base.apk" || lower.endsWith("/base.apk") -> 90
            lower.endsWith("universal.apk") -> 80
            lower.startsWith("standalones/") -> 70
            else -> 10
        }
    }
}
