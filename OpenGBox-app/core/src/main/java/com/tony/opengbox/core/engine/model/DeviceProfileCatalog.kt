package com.tony.opengbox.core.engine.model

/**
 * 内置机型模板（10 个主流机型）。
 *
 * 为什么要模板：容器的"设备指纹"如果永远等于宿主真机，就等于把真实身份原样交给
 * 容器内应用；而手动填字段又容易填出"型号与 brand 不匹配"这种一眼假的组合。
 * 这里每条的 brand/manufacturer/model/device 都按厂商真实命名规则给，直接选即可。
 *
 * 注意：`sdkInt` / `release` 只用于展示与判断，**不会**注入到 `Build.VERSION`
 * （改运行期 SDK_INT 会让框架里的版本分支错乱）；[DeviceEnvInjector] 只改机型相关字段。
 */
object DeviceProfileCatalog {

    private fun profile(
        id: String,
        label: String,
        brand: String,
        manufacturer: String,
        model: String,
        device: String,
        sdkInt: Int,
        release: String,
        locale: String = "zh-CN",
        timezone: String = "Asia/Shanghai",
    ) = DeviceProfile(
        id = id,
        label = label,
        brand = brand,
        manufacturer = manufacturer,
        model = model,
        device = device,
        sdkInt = sdkInt,
        release = release,
        locale = locale,
        timezone = timezone,
    )

    val PRESETS: List<DeviceProfile> = listOf(
        profile("xiaomi14", "小米 14", "Xiaomi", "Xiaomi", "23127PN0CC", "houji", 34, "14"),
        profile("redmik70", "Redmi K70", "Redmi", "Xiaomi", "23113RKC6C", "vermeer", 34, "14"),
        profile("oppofindx7", "OPPO Find X7", "OPPO", "OPPO", "PHZ110", "PHZ110", 34, "14"),
        profile("vivox100", "vivo X100", "vivo", "vivo", "V2309A", "PD2309", 34, "14"),
        profile("mate60", "HUAWEI Mate 60", "HUAWEI", "HUAWEI", "ALN-AL00", "ALN", 31, "12"),
        profile("honormagic6", "荣耀 Magic6", "HONOR", "HONOR", "BVL-AN00", "BVL", 34, "14"),
        profile("oneplus12", "一加 12", "OnePlus", "OnePlus", "PJD110", "waffle", 34, "14"),
        profile("galaxys23", "三星 Galaxy S23", "samsung", "samsung", "SM-S9110", "dm1q", 34, "14"),
        profile("pixel8", "Google Pixel 8", "google", "Google", "Pixel 8", "shiba", 34, "14", "en-US", "America/Los_Angeles"),
        profile("realmegt5", "realme GT5", "realme", "realme", "RMX3820", "RE58B2", 34, "14"),
    )

    fun byId(id: String): DeviceProfile? = PRESETS.firstOrNull { it.id == id }

    /** 是否是内置模板（"跟随本机"不在其中）。 */
    fun isPreset(profile: DeviceProfile): Boolean = PRESETS.any { it.id == profile.id }
}
