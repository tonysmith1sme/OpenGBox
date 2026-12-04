package com.tony.opengbox.core.engine.gms.proxy

import android.content.Context
import android.content.SharedPreferences

/**
 * 完整性校验的兼容策略。
 *
 * 现实约束（必须先说清楚）：Play Integrity / SafetyNet 的 verdict 由 **Google 服务器签名**，
 * 应用后端会拿 Google 公钥验签，客户端无法自行“生成”一个能过验签的 token。
 * 因此策略分三类，按可行性排序：
 *
 * 1. [PASSTHROUGH]：不接管。宿主有官方 GMS 时，请求天然可用（这是最稳的路径）。
 * 2. [REMOTE_ATTEST]：把请求转发到**用户自建的真机/云机**（有官方 GMS），拿回真 token。
 *    这是 GBox 的 DroidGuard 云机化思路，代价是需要额外设备/服务。
 * 3. [LOCAL_SHIM]：本地桩。只对“仅检查 token 非空/格式”的应用有效；
 *    对服务端验签的应用无效，且会被风控标记。默认关闭。
 */
enum class IntegrityStrategy(val id: String, val title: String, val detail: String) {
    PASSTHROUGH(
        "passthrough",
        "直通（推荐）",
        "不接管校验请求，交给系统上的官方 GMS/microG 处理。",
    ),
    REMOTE_ATTEST(
        "remote",
        "远程真机代签",
        "把完整性请求转发到你自建的真机/云机服务（需在下方填写端点）。",
    ),
    LOCAL_SHIM(
        "local",
        "本地桩（仅测试）",
        "本地返回合成 token，只对不做服务端验签的应用有效；不保证通过，且可能触发风控。",
    ),
    ;

    companion object {
        fun from(id: String?): IntegrityStrategy =
            entries.firstOrNull { it.id == id } ?: PASSTHROUGH
    }
}

/** 策略与远程端点配置。 */
class IntegritySettings(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences("opengbox_integrity", Context.MODE_PRIVATE)

    var strategy: IntegrityStrategy
        get() = IntegrityStrategy.from(sp.getString(KEY_STRATEGY, null))
        set(value) = sp.edit().putString(KEY_STRATEGY, value.id).apply()

    /** 远程代签服务地址，例如 `https://attest.example.com/v1/integrity`。 */
    var remoteEndpoint: String
        get() = sp.getString(KEY_ENDPOINT, "").orEmpty()
        set(value) = sp.edit().putString(KEY_ENDPOINT, value.trim()).apply()

    /** 访问远程服务的令牌（可选）。 */
    var remoteToken: String
        get() = sp.getString(KEY_TOKEN, "").orEmpty()
        set(value) = sp.edit().putString(KEY_TOKEN, value.trim()).apply()

    /**
     * 出站身份自洽化（uid/包名改写）。
     *
     * 开启后容器会自己 bind 真实服务并做中间人，把请求体里"guest 自述的 uid/包名"
     * 换成内核实际盖章的值，避免 `-7 APP_UID_MISMATCH` 这类"声明与事实不符"的拒绝。
     */
    var rewriteIdentity: Boolean
        get() = sp.getBoolean(KEY_REWRITE, true)
        set(value) = sp.edit().putBoolean(KEY_REWRITE, value).apply()

    fun isRemoteConfigured(): Boolean = remoteEndpoint.startsWith("http")

    private companion object {
        const val KEY_STRATEGY = "strategy"
        const val KEY_ENDPOINT = "remote_endpoint"
        const val KEY_TOKEN = "remote_token"
        const val KEY_REWRITE = "rewrite_identity"
    }
}
