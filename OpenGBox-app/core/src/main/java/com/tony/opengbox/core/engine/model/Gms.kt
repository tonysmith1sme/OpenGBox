package com.tony.opengbox.core.engine.model

/** 宿主设备上 GMS 相关环境的探测结果。 */
data class GmsStatus(
    val kind: Kind,
    val versionName: String = "",
    val versionCode: Long = 0L,
    val label: String = "",
) {
    enum class Kind {
        /** 没有 com.google.android.gms。 */
        NONE,

        /** 有 GMS，且表现为官方 Google 版本（宿主系统）。 */
        GOOGLE,

        /** 宿主上的 GMS 表现为 microG（版本号远小于官方）。 */
        MICROG,

        /** 容器内自带 microG（内置预置包，不需要设备上装任何东西）。 */
        CONTAINER,
    }

    val installed: Boolean get() = kind != Kind.NONE
}

/**
 * GMS 兼容策略：容器层向 guest 应用"报"的版本与模块信息。
 *
 * 复刻说明：GBox 是把这些值写进 microG 的清单（构建期）；OpenGBox 改为运行期由容器应答，
 * 因此 microG 可以保持官方发布包（见 docs/07 §10 路线 A）。
 */
data class GmsProfile(
    val reportedVersionCode: Long = 2_509_520_00L,
    val reportedVersionName: String = "25.09.52",
    val reportSystemApp: Boolean = true,
    val enabledModules: List<String> = DEFAULT_MODULES,
) {
    companion object {
        val DEFAULT_MODULES = listOf(
            "auth", "gcm", "location", "maps", "games",
            "nearby", "phenotype", "droidguard", "wallet",
        )
    }
}
