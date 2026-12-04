package com.tony.opengbox.core.engine.gms.proxy

/** 应用可能使用的“环境/完整性校验”类型。 */
enum class IntegrityApi(val label: String, val note: String) {
    PLAY_INTEGRITY(
        "Play Integrity",
        "Google Play 完整性 API。verdict 由 Google 服务器签发，客户端只做透传/本地前置检查。",
    ),
    PLAY_INTEGRITY_EXPRESS(
        "Play Integrity (Express)",
        "精简版完整性接口，常见于游戏/金融类 SDK。",
    ),
    SAFETYNET(
        "SafetyNet Attestation",
        "老一代证明接口（已弃用但仍被存量 SDK 使用）。",
    ),
    DROIDGUARD(
        "DroidGuard",
        "Play 服务的底层完整性探针，常被 SafetyNet/Integrity 间接调用。",
    ),
    KEY_ATTESTATION(
        "Key Attestation",
        "Android Keystore 硬件密钥证明，用于判断设备是否被篡改/Root。",
    ),
    PLAY_LICENSING(
        "Play Licensing (LVL)",
        "老式付费校验，检查购买状态。",
    ),
    DRM(
        "Widevine DRM",
        "流媒体版权保护，L1/L3 等级与设备证明相关。",
    ),
    GMS_BROKER(
        "GMS Service Broker",
        "GMS 的统一服务入口（IGmsServiceBroker）：SafetyNet/DroidGuard/Auth 都从这里取服务句柄。",
    ),
}

/** 单个 APK 的扫描结论。 */
data class IntegrityFinding(
    val api: IntegrityApi,
    val hits: Int,
    val samples: List<String>,
)

data class IntegrityReport(
    val packageName: String,
    val findings: List<IntegrityFinding>,
    val scannedDexCount: Int,
    val elapsedMs: Long,
) {
    val hasAny: Boolean get() = findings.isNotEmpty()

    /** 是否“大概率需要服务端校验”（本地伪造无效）。当前按 API 类型给保守判断。 */
    val likelyServerVerified: Boolean
        get() = findings.any {
            it.api == IntegrityApi.PLAY_INTEGRITY ||
                it.api == IntegrityApi.PLAY_INTEGRITY_EXPRESS ||
                it.api == IntegrityApi.SAFETYNET
        }

    fun summary(): String = if (!hasAny) {
        "未发现常见的完整性校验特征（可能仍存在自定义校验）。"
    } else {
        buildString {
            append("发现 ${findings.size} 类校验：")
            append(findings.joinToString("、") { "${it.api.label}(${it.hits})" })
            if (likelyServerVerified) {
                append("\n其中包含服务端签发型校验（Play Integrity / SafetyNet）：")
                append("客户端无法自行伪造 verdict，需要“真机/云机代签”或在具备官方 GMS 的环境运行。")
            }
        }
    }
}
