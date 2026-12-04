package com.tony.opengbox.core.engine.utils.antidetect

/**
 * 厂商定制属性伪装。
 *
 * 很多风控会拿「厂商属性」与 `Build.MANUFACTURER` 做一致性校验：
 * 例如属性里同时出现 EMUI、MIUI、ColorOS 三家的键，就说明这是被改造过的环境；
 * 或者反过来 —— `Build.MANUFACTURER` 说自己是华为，但 `ro.build.version.emui` 读不到，
 * 同样可疑。
 *
 * GBox 对这批属性用的是 `Native.addNativeProp` / `addBlockPropKey` 组合
 * （`p000/a.java`）。这里的做法是**成套处理**：选定一个厂商档位后，
 * 覆盖该厂商的键、同时屏蔽其它厂商的键，保证属性集合自洽。
 *
 * 属性键取自 GBox 里唯一明文可见的那几个（`ro.build.version.emui`、
 * `ro.miui.ui.version.code`、`ro.build.version.opporom`、`ro.vivo.os.build.display.id` 等）。
 */
enum class VendorProfile(val label: String) {
    /** 跟随宿主厂商（识别不出就退回 [NATIVE]）。 */
    AUTO("自动"),
    /** 屏蔽全部厂商属性 —— 表现得像原生 AOSP。 */
    NATIVE("原生 AOSP"),
    HUAWEI("华为 EMUI"),
    XIAOMI("小米 MIUI"),
    OPPO("OPPO ColorOS"),
    VIVO("vivo FuntouchOS"),
}

/** 一次伪装要下发给 native 的内容。 */
data class VendorSpoof(
    /** 覆盖成指定值的属性。 */
    val overrides: Map<String, String> = emptyMap(),
    /** 屏蔽掉的属性（读取返回空串）。 */
    val blockedKeys: List<String> = emptyList(),
    /** 实际生效的档位（AUTO 解析后的结果）。 */
    val effective: VendorProfile = VendorProfile.NATIVE,
    /** 给人看的说明。 */
    val note: String = "",
)

object VendorProps {

    /** 所有厂商定制属性键。 */
    val VENDOR_KEYS: List<String> = listOf(
        "ro.build.version.emui",
        "ro.build.hw_emui_api_level",
        "ro.build.uiversion",
        "ro.miui.ui.version.code",
        "ro.miui.ui.version.name",
        "ro.build.version.opporom",
        "ro.vivo.os.build.display.id",
    )

    private val HUAWEI_KEYS = listOf(
        "ro.build.version.emui",
        "ro.build.hw_emui_api_level",
        "ro.build.uiversion",
    )
    private val XIAOMI_KEYS = listOf(
        "ro.miui.ui.version.code",
        "ro.miui.ui.version.name",
    )
    private val OPPO_KEYS = listOf("ro.build.version.opporom")
    private val VIVO_KEYS = listOf("ro.vivo.os.build.display.id")

    /**
     * @param hostManufacturer 宿主 `Build.MANUFACTURER`
     * @param hostBrand 宿主 `Build.BRAND`
     */
    fun resolve(
        profile: VendorProfile,
        hostManufacturer: String = "",
        hostBrand: String = "",
    ): VendorSpoof {
        val effective =
            if (profile == VendorProfile.AUTO) detect(hostManufacturer, hostBrand) else profile

        fun spoof(
            keys: List<String>,
            values: Map<String, String>,
            label: String,
        ): VendorSpoof = VendorSpoof(
            overrides = values,
            // 只保留本厂商的键，其它厂商的一律屏蔽 —— 否则会出现"三家 ROM 同时存在"
            blockedKeys = VENDOR_KEYS.filter { it !in keys },
            effective = effective,
            note = label,
        )

        return when (effective) {
            VendorProfile.HUAWEI -> spoof(
                HUAWEI_KEYS,
                mapOf(
                    "ro.build.version.emui" to "EmotionUI_13.0.0",
                    "ro.build.hw_emui_api_level" to "33",
                    "ro.build.uiversion" to "EmotionUI_13.0.0",
                ),
                "伪装华为 EMUI 13.0.0",
            )

            VendorProfile.XIAOMI -> spoof(
                XIAOMI_KEYS,
                mapOf(
                    "ro.miui.ui.version.code" to "14",
                    "ro.miui.ui.version.name" to "V140",
                ),
                "伪装小米 MIUI 14",
            )

            VendorProfile.OPPO -> spoof(
                OPPO_KEYS,
                mapOf("ro.build.version.opporom" to "V13.1"),
                "伪装 OPPO ColorOS V13.1",
            )

            VendorProfile.VIVO -> spoof(
                VIVO_KEYS,
                mapOf("ro.vivo.os.build.display.id" to "PD2181_A_13.0.1"),
                "伪装 vivo FuntouchOS 13",
            )

            // AUTO 落到这里说明宿主不是那四家，或者是显式 NATIVE
            VendorProfile.AUTO, VendorProfile.NATIVE -> VendorSpoof(
                overrides = emptyMap(),
                blockedKeys = VENDOR_KEYS,
                effective = VendorProfile.NATIVE,
                note = "屏蔽全部厂商属性（按原生 AOSP 呈现）",
            )
        }
    }

    /** 从宿主厂商/品牌推断该伪装成哪一家。 */
    fun detect(manufacturer: String, brand: String): VendorProfile {
        val hay = "$manufacturer|$brand".lowercase()
        return when {
            hay.contains("huawei") || hay.contains("honor") -> VendorProfile.HUAWEI
            hay.contains("xiaomi") || hay.contains("redmi") || hay.contains("poco") ->
                VendorProfile.XIAOMI

            hay.contains("oppo") || hay.contains("realme") || hay.contains("oneplus") ->
                VendorProfile.OPPO

            hay.contains("vivo") || hay.contains("iqoo") -> VendorProfile.VIVO
            else -> VendorProfile.NATIVE
        }
    }
}
