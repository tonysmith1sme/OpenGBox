package com.tony.opengbox.core.update

/**
 * 一次 GitHub Release 的资产（当前只关心 APK）。
 *
 * 字段名与 GitHub REST v3 对齐：
 * `assets[].name / browser_download_url / size / digest`。
 * `digest` 是 GitHub 从 2024 年起提供的 `sha256:<hex>`，缺失时为 null（老 release）。
 */
data class ReleaseAsset(
    val name: String,
    val url: String,
    val size: Long,
    val sha256: String?,
)

/**
 * `GET /repos/{owner}/{repo}/releases/latest` 的解析结果。
 *
 * 只保留自更新需要的东西：版本标签、发布时间、发布说明、资产列表。
 */
data class ReleaseInfo(
    val tag: String,
    val name: String,
    val publishedAt: String,
    val notes: String,
    val prerelease: Boolean,
    val assets: List<ReleaseAsset>,
) {
    /** 可安装的 APK 资产（大小写不敏感，排除源码包）。 */
    fun apkAssets(): List<ReleaseAsset> = assets.filter { asset ->
        asset.name.endsWith(".apk", ignoreCase = true) &&
            !asset.name.contains("source", ignoreCase = true)
    }
}

/** 检查更新的结果（把"没有发布""已是最新""失败"分开，UI 才能如实显示）。 */
sealed interface UpdateCheck {

    /**
     * 仓库里还没有任何 Release。
     *
     * 这是**当前仓库的真实状态**（Release 列表为空），不是错误：
     * GitHub 对这种情况返回 404，必须和"网络失败"区分开。
     */
    data object NoRelease : UpdateCheck

    /** 拿到 Release 了，但不比本地新。 */
    data class UpToDate(val localVersion: String, val latestTag: String) : UpdateCheck

    /**
     * 有可用更新。
     *
     * @param prereleaseOnly 该 Release 是从 `/releases` 列表里取的（没有正式版，
     *        只有预发布）；这种情况下要向用户明说。
     */
    data class Available(
        val localVersion: String,
        val release: ReleaseInfo,
        val apk: ReleaseAsset,
        val prereleaseOnly: Boolean = false,
    ) : UpdateCheck

    /** 检查失败（网络 / 限流 / Release 里没有 APK）。 */
    data class Failed(val message: String) : UpdateCheck
}
