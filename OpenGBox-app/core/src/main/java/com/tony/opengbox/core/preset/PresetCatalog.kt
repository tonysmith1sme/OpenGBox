package com.tony.opengbox.core.preset

/**
 * 预置组件目录（M4）。
 *
 * 只指向**官方 microG 仓库**的 Release 资产，不内置任何 APK；下载后校验大小与摘要再装进容器。
 */
data class PresetPackage(
    val packageName: String,
    val displayName: String,
    val description: String,
    val assetPattern: Regex,
    val required: Boolean,
)

data class PresetRelease(
    val preset: PresetPackage,
    val versionName: String,
    val downloadUrl: String,
    val size: Long,
    val digest: String?,
)

object PresetCatalog {

    private const val REPO = "microg/GmsCore"

    val MICROG_SERVICES = PresetPackage(
        packageName = "com.google.android.gms",
        displayName = "microG Services (GMS)",
        description = "提供 GMS 服务的开源实现，安装后容器内应用才有 Google 服务。",
        assetPattern = Regex("(?i).*(gmscore|gms).*\\.apk$"),
        required = true,
    )

    val MICROG_COMPANION = PresetPackage(
        packageName = "com.android.vending",
        displayName = "microG Companion",
        description = "microG 的配套商店/设置组件（可选）。",
        assetPattern = Regex("(?i).*(companion|fakestore|vending).*\\.apk$"),
        required = false,
    )

    val ALL: List<PresetPackage> = listOf(MICROG_SERVICES, MICROG_COMPANION)

    val releaseApi: String = "https://api.github.com/repos/$REPO/releases/latest"
}
