package com.tony.opengbox.core.store

import org.json.JSONObject

/**
 * 商店管线（对应 GBox 的"商店/下载"能力，docs/05）的**数据层**。
 *
 * 设计取向：把"从哪拿包"和"怎么把包装进容器"分开。
 *
 * ```
 * StoreCatalog（目录 JSON）  →  StorePlanner（下载计划）  →  DownloadPipeline（取文件）
 *                                                        →  StoreInstaller（装进容器，含 split/OBB）
 * ```
 *
 * 目录是一份普通 JSON，`url` 支持 `https://` 与 `file://`，所以：
 * - 想接官方商店协议：把目录换成"协议客户端产出的 JSON"即可（`StoreCatalog` 不用改）；
 * - 想内网/本地分发：`file://` 或自建静态站即可；
 * - 不在本项目里内置任何商店协议实现与专有 APK 源。
 */
enum class FileKind {
    /** 主 APK（base.apk）。 */
    BASE,

    /** 配置 split（密度/语言/ABI），Play 分发的应用基本都有。 */
    SPLIT,

    /** OBB 扩展包。 */
    OBB,
    ;

    companion object {
        fun from(value: String?): FileKind = when (value?.uppercase()) {
            "SPLIT" -> SPLIT
            "OBB" -> OBB
            else -> BASE
        }
    }
}

data class StoreFile(
    val url: String,
    val kind: FileKind,
    val sha256: String? = null,
    val size: Long = 0L,
)

data class StoreApp(
    val id: String,
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val description: String = "",
    val iconUrl: String? = null,
    val minSdk: Int = 0,
    val files: List<StoreFile> = emptyList(),
) {
    val baseFile: StoreFile? get() = files.firstOrNull { it.kind == FileKind.BASE }
    val totalBytes: Long get() = files.sumOf { it.size }
}

/** 目录 JSON 解析（纯逻辑，可 JVM 单测）。 */
object StoreCatalog {

    data class Catalog(val releaseTag: String, val apps: List<StoreApp>)

    fun parse(json: String): Catalog {
        val root = JSONObject(json)
        val arr = root.optJSONArray("apps") ?: return Catalog(root.optString("releaseTag"), emptyList())
        val apps = ArrayList<StoreApp>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val pkg = o.optString("packageName")
            if (pkg.isEmpty()) continue
            val files = ArrayList<StoreFile>(3)
            o.optJSONArray("files")?.let { fa ->
                for (j in 0 until fa.length()) {
                    val f = fa.optJSONObject(j) ?: continue
                    val url = f.optString("url")
                    if (url.isEmpty()) continue
                    files += StoreFile(
                        url = url,
                        kind = FileKind.from(f.optString("kind")),
                        sha256 = f.optString("sha256").takeIf { it.isNotEmpty() }?.lowercase(),
                        size = f.optLong("size"),
                    )
                }
            }
            // 必须有一个 BASE，否则这条目录项是废的
            if (files.none { it.kind == FileKind.BASE }) continue
            apps += StoreApp(
                id = o.optString("id", pkg),
                packageName = pkg,
                label = o.optString("label", pkg),
                versionName = o.optString("versionName", "unknown"),
                versionCode = o.optLong("versionCode"),
                description = o.optString("description"),
                iconUrl = o.optString("iconUrl").takeIf { it.isNotEmpty() },
                minSdk = o.optInt("minSdk", 0),
                files = files,
            )
        }
        return Catalog(root.optString("releaseTag"), apps)
    }
}

/** 一个待下载文件（不含本地目录，保持纯逻辑）。 */
data class PlannedDownload(
    val url: String,
    val targetName: String,
    val kind: FileKind,
    val sha256: String?,
    val size: Long,
)

/** 把目录项变成下载计划：基名固定、split 编号、OBB 进 `obb/` 子目录。 */
object StorePlanner {

    fun plan(app: StoreApp): List<PlannedDownload> {
        val out = ArrayList<PlannedDownload>(app.files.size)
        var splitIndex = 0
        app.files.forEach { file ->
            val name = when (file.kind) {
                FileKind.BASE -> "base.apk"
                FileKind.SPLIT -> "split-${splitIndex++}.apk"
                FileKind.OBB -> "obb/${fileNameOf(file.url)}"
            }
            out += PlannedDownload(
                url = file.url,
                targetName = name,
                kind = file.kind,
                sha256 = file.sha256,
                size = file.size,
            )
        }
        return out
    }

    fun fileNameOf(url: String): String {
        val noQuery = url.substringBefore('?').substringBefore('#')
        return noQuery.substringAfterLast('/').takeIf { it.isNotEmpty() } ?: "download.bin"
    }
}
