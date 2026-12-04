package com.tony.opengbox.core.model

/**
 * 容器库中一个"已安装"应用的登记信息。
 *
 * 注意：这里的"安装"只是把 APK 复制进 OpenGBox 的私有目录并登记，**不进入系统 PackageManager**，
 * 与 GBox 的容器模型一致（见 docs/02-运行架构总览.md）。
 */
data class InstalledApp(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val userId: Int,
    val virtualUid: Int,
    val slot: Int,
    val abi: String,
    val minSdk: Int,
    val targetSdk: Int,
    val installedAt: Long,
    val apkPath: String,
    val iconPath: String?,
    val launchComponent: String?,
    val signatures: List<String>,
    val sizeBytes: Long,
    /** 配置 split（Play 分发的应用常见）；按安装顺序保存绝对路径。 */
    val splits: List<String> = emptyList(),
) {
    /** 供 UI 直接显示的一行副标题。 */
    val subtitle: String
        get() = buildString {
            append(versionName.ifBlank { "未知版本" })
            if (abi.isNotBlank()) append(" · ").append(abi)
        }
}
