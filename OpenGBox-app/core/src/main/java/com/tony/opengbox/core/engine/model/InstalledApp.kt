package com.tony.opengbox.core.engine.model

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
    /** 多开实例号：1 = 原实例，2..N = 副本（同一包名可以有多个实例）。 */
    val instanceId: Int = 1,
    /** Manifest names aligned by index with splits; empty for legacy records. */
    val splitNames: List<String> = emptyList(),
    /** Only pre-isolation primary installs may import a package-qualified legacy preference. */
    val legacyPreferences: Boolean = false,
    /** Stable across in-place updates. Empty only for pre-migration registrations. */
    val installationId: String = "",
    val firstInstalledAt: Long = installedAt,
) {
    /** 实例级唯一键（包名相同、实例不同要区分）。 */
    val instanceKey: String
        get() = if (instanceId <= 1) packageName else "$packageName#$instanceId"

    /** The slot table is shared by all users. Preserve existing user-zero keys. */
    val processKey: String
        get() = if (userId == 0) instanceKey else "user:$userId/$instanceKey"

    fun processKeyFor(process: String?): String =
        if (process.isNullOrBlank() || process == packageName) processKey else "$processKey@process:$process"

    /** 界面上显示的名字（多开时带序号）。 */
    val displayLabel: String
        get() = if (instanceId <= 1) label else "$label (${instanceId})"

    /** 供 UI 直接显示的一行副标题。 */
    val subtitle: String
        get() = buildString {
            append(versionName.ifBlank { "未知版本" })
            if (abi.isNotBlank()) append(" · ").append(abi)
        }
}
