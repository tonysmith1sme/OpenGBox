package com.tony.opengbox.core.preset

import android.content.Context
import com.tony.opengbox.core.engine.utils.Hashes
import org.json.JSONObject
import java.io.File

/**
 * **内置**预置包（microG）。
 *
 * 为什么要在 APK 里带：有些环境**禁止安装外部 APK**——典型是华为鸿蒙 NEXT 上
 * 通过卓易通运行的 Android 容器：你既不能装 microG，也不能装任何"来源不明"的包。
 * 而 OpenGBox 的容器模型本来就不走系统 PackageManager（APK 只是被复制到自己私有目录，
 * 再用独立的 ClassLoader 加载），所以"随 APK 自带 + 运行时解出来装进容器"这条路是通的。
 *
 * 具体做法：
 * 1. 构建期由 `tools/fetch_bundled_presets.ps1` 把官方 `-hw` 变体放进 `assets/preset/`
 *    并生成 `index.json`（含 sha256 / 版本 / 大小，见 `tools/preset.lock.json`）；
 * 2. 运行时读 `index.json`，把 asset 流式复制到缓存目录，**边复制边算 sha256**；
 * 3. 校验通过才交给 `AppInstaller` 装进容器，装完删掉缓存副本（不占双份空间）。
 *
 * 注意：microG 官方对华为/鸿蒙原厂系统的建议就是 `-hw` 变体，
 * 因此锁定表里只有 `-hw`，避免装错变体。
 */
data class BundledPreset(
    val id: String,
    val packageName: String,
    val displayName: String,
    val description: String,
    val fileName: String,
    val versionName: String,
    val versionCode: Long,
    val sha256: String,
    val size: Long,
    val required: Boolean,
)

/** `index.json` 的纯解析（可 JVM 单测，不碰 assets）。 */
object BundledPresetIndex {

    data class Index(val releaseTag: String, val presets: List<BundledPreset>)

    fun parse(json: String): Index {
        val root = JSONObject(json)
        val arr = root.optJSONArray("entries") ?: return Index(root.optString("releaseTag"), emptyList())
        val list = ArrayList<BundledPreset>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val fileName = o.optString("fileName")
            val sha = o.optString("sha256")
            val pkg = o.optString("packageName")
            if (fileName.isEmpty() || sha.isEmpty() || pkg.isEmpty()) continue
            list += BundledPreset(
                id = o.optString("id", pkg),
                packageName = pkg,
                displayName = o.optString("displayName", pkg),
                description = o.optString("description"),
                fileName = fileName,
                versionName = o.optString("versionName", "unknown"),
                versionCode = o.optLong("versionCode", 0L),
                sha256 = sha.lowercase(),
                size = o.optLong("size", 0L),
                required = o.optBoolean("required", false),
            )
        }
        return Index(root.optString("releaseTag"), list)
    }
}

/** 从 assets 里读内置预置包（构建时没抓取则视为"未内置"）。 */
class BundledPresetSource(private val context: Context) {

    private var cached: BundledPresetIndex.Index? = null

    /** @return null 表示这个 APK 没有内置预置包 */
    fun index(): BundledPresetIndex.Index? {
        cached?.let { return it }
        val text = runCatching {
            context.assets.open("$ASSET_DIR/$INDEX_NAME").bufferedReader().use { it.readText() }
        }.getOrNull() ?: return null
        val parsed = runCatching { BundledPresetIndex.parse(text) }.getOrNull() ?: return null
        // 资产可能只拷了 index.json（例如本地临时删掉了大 APK）：过滤掉实际打不开的
        val present = parsed.presets.filter { hasAsset(it) }
        return BundledPresetIndex.Index(parsed.releaseTag, present).also { cached = it }
    }

    fun presets(): List<BundledPreset> = index()?.presets.orEmpty()

    fun isAvailable(): Boolean = presets().isNotEmpty()

    fun hasAsset(preset: BundledPreset): Boolean = runCatching {
        context.assets.open("$ASSET_DIR/${preset.fileName}").close()
        true
    }.getOrDefault(false)

    /**
     * 把 asset 里的 APK 解到 [destDir]，并**边复制边校验 sha256**。
     *
     * @throws IllegalStateException 校验失败（此时已删除半成品，不会留下坏包）
     */
    fun materialize(
        preset: BundledPreset,
        destDir: File,
        onProgress: (Int) -> Unit = {},
    ): File {
        destDir.mkdirs()
        val target = File(destDir, preset.fileName)
        if (target.isFile && target.length() == preset.size &&
            runCatching { Hashes.sha256(target) }.getOrNull() == preset.sha256
        ) {
            onProgress(100)
            return target
        }

        val total = preset.size.takeIf { it > 0 }
        val actual = runCatching {
            context.assets.open("$ASSET_DIR/${preset.fileName}").use { input ->
                Hashes.copyAndHash(input, target) { copied ->
                    if (total != null) onProgress(((copied * 100) / total).toInt().coerceIn(0, 100))
                }
            }
        }.getOrElse { t ->
            target.delete()
            throw IllegalStateException("解出内置包失败：${t.javaClass.simpleName}: ${t.message}", t)
        }

        if (actual != preset.sha256) {
            target.delete()
            throw IllegalStateException("内置包 sha256 不匹配（可能被篡改或损坏）：${preset.fileName}")
        }
        if (preset.size > 0 && target.length() != preset.size) {
            target.delete()
            throw IllegalStateException("内置包大小不匹配：${target.length()} != ${preset.size}")
        }
        onProgress(100)
        return target
    }

    companion object {
        const val ASSET_DIR = "preset"
        const val INDEX_NAME = "index.json"
    }
}
