package com.tony.opengbox.core.engine.spoof

/**
 * 容器内服务的伪造配置（位置 / 运营商 / 设备标识）。
 *
 * 默认全开：
 * - 位置——容器里不该泄露宿主的真实位置（且模拟器上常常根本没有定位源）；
 * - 运营商——模拟器/无 SIM 设备上 `telephony` 服务几乎全是空值，应用会当成异常环境。
 */
data class SpoofConfig(
    val fakeLocation: Boolean = true,
    val fakeTelephony: Boolean = true,
    val fakeWifi: Boolean = true,
    val fakeStorage: Boolean = true,
    /** 网络状态隔离（抹掉 SSID、收敛网络枚举；不改在线状态）。 */
    val fakeConnectivity: Boolean = true,
    /** 剪贴板隔离（容器内独立剪贴板）。 */
    val fakeClipboard: Boolean = true,
    /** 蓝牙设备清单隔离（已配对/已连接设备返回空；开关状态不伪造）。 */
    val fakeBluetooth: Boolean = true,
    /** 快捷方式隔离（建快捷方式应答成功、列表返回空）。 */
    val fakeShortcut: Boolean = true,
    val operator: OperatorInfo = OperatorInfo.DEFAULT,
    /** 假坐标（默认北京天安门附近，国内应用最常见的"默认位置"）。 */
    val latitude: Double = 39.908722,
    val longitude: Double = 116.397499,
    val accuracyMeters: Float = 20f,
) {
    companion object {
        val DEFAULT = SpoofConfig()

        /** 全部关闭（宿主真实数据）。 */
        val OFF = SpoofConfig(
            fakeLocation = false,
            fakeTelephony = false,
            fakeWifi = false,
            fakeStorage = false,
            fakeConnectivity = false,
            fakeClipboard = false,
            fakeBluetooth = false,
            fakeShortcut = false,
        )
    }
}
