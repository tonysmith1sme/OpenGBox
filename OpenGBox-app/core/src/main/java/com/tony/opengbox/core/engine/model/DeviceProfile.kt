package com.tony.opengbox.core.engine.model

/**
 * 容器内的"设备信息模板"。
 *
 * 复刻说明：GBox 通过 `DeviceOverrideImpl` 把这些字段注入容器内应用（见 docs/03 §9.10）。
 * 当前里程碑只持久化模板并在设置页展示，尚未注入到 guest 进程。
 */
data class DeviceProfile(
    val id: String,
    val label: String,
    val brand: String,
    val manufacturer: String,
    val model: String,
    val device: String,
    val sdkInt: Int,
    val release: String,
    val locale: String,
    val timezone: String,
) {
    companion object {
        fun default(): DeviceProfile = DeviceProfile(
            id = "default",
            label = "跟随本机",
            brand = "",
            manufacturer = "",
            model = "",
            device = "",
            sdkInt = 0,
            release = "",
            locale = "zh-CN",
            timezone = "Asia/Shanghai",
        )
    }
}
