package com.tony.opengbox.core.engine.spoof

/**
 * 容器内的 **蓝牙隔离**。
 *
 * 泄露面：容器与宿主共享同一个蓝牙适配器，`getBondedDevices()` 会把**已配对的耳机/手表/
 * 车机名字**原样交出去（这是很好用的设备指纹，也能反推用户拥有的硬件）。
 *
 * 做法：拦 `bluetooth_manager` 服务，只把"设备清单"类方法应答成空：
 * ```
 * getBondedDevices / getConnectedDevices / getDevicesMatchingConnectionStates → 空集合
 * ```
 * 刻意**不伪造开关状态**（`isEnabled`/`getState` 仍转发真实值）：
 * 谎报"蓝牙已开"会让应用去扫描、谎报"已关"会让设置页显示错误状态。
 *
 * 已知限制：`BluetoothDevice` 单例（`BluetoothAdapter.getRemoteDevice`）仍能构造出对象，
 * 但没有配对记录就查不到名字/绑定状态，实际可用信息很少。
 */
class BluetoothSpoofer(
    private val config: () -> SpoofConfig,
    private val log: (String) -> Unit,
) {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    private var hidden = 0

    fun status(): String = when {
        installed -> "蓝牙隔离：已接管（设备清单返回空 $hidden 次；开关状态不伪造）"
        failure != null -> "蓝牙隔离：不可用（$failure）"
        else -> "蓝牙隔离：未初始化"
    }

    @Synchronized
    fun install(): Boolean {
        if (installed) return true
        if (failure != null) return false
        val result = ServiceBinderSpoofer.install(
            serviceName = "bluetooth_manager",
            interfaceName = "android.bluetooth.IBluetoothManager",
            label = "bluetooth",
            log = log,
            fabricate = ::fabricate,
        )
        installed = result.installed
        if (!result.installed) failure = result.note
        log(status())
        return installed
    }

    private fun fabricate(
        method: String,
        args: Array<Any?>?,
        returnType: Class<*>?,
        forward: () -> Any?,
    ): ServiceBinderSpoofer.Fabricated? {
        val isDeviceList = method.startsWith("getBondedDevices") ||
            method.startsWith("getConnectedDevices") ||
            method.startsWith("getDevicesMatchingConnectionStates") ||
            method.startsWith("getRemoteDevices")
        if (!isDeviceList) return null
        val empty = CollectionShapes.empty(returnType, log) ?: return null
        hidden++
        if (hidden <= 5) log("蓝牙：已隐藏设备清单（$method）")
        return ServiceBinderSpoofer.fabricated(empty)
    }
}

/**
 * 容器内的 **快捷方式隔离**。
 *
 * 两个问题：
 * 1. guest 建桌面快捷方式时，系统按"调用方包名"校验，容器身份会被拒；
 * 2. `getShortcuts` 会读到宿主上的快捷方式（属于隔离缺口）。
 *
 * 做法：拦 `shortcut` 服务：
 * ```
 * requestPinShortcut / requestPinItem            → 应答成功（避免被拒后应用报错）
 * getShortcuts / getDynamicShortcuts / …          → 空集合
 * hasShortcutHostPermission                       → true（否则应用认为没权限，干脆不显示入口）
 * ```
 * 注意"应答成功"只代表调用没报错 —— 桌面**不会**真的多出图标（那需要一个真实可启动的组件），
 * 这一点记在 README 的边界里。
 */
class ShortcutSpoofer(
    private val config: () -> SpoofConfig,
    private val log: (String) -> Unit,
) {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    private var pinRequests = 0

    fun status(): String = when {
        installed -> "快捷方式隔离：已接管（应答建快捷方式 $pinRequests 次；列表返回空）"
        failure != null -> "快捷方式隔离：不可用（$failure）"
        else -> "快捷方式隔离：未初始化"
    }

    @Synchronized
    fun install(): Boolean {
        if (installed) return true
        if (failure != null) return false
        val result = ServiceBinderSpoofer.install(
            serviceName = "shortcut",
            interfaceName = "android.content.pm.IShortcutService",
            label = "shortcut",
            log = log,
            fabricate = ::fabricate,
        )
        installed = result.installed
        if (!result.installed) failure = result.note
        log(status())
        return installed
    }

    private fun fabricate(
        method: String,
        args: Array<Any?>?,
        returnType: Class<*>?,
        forward: () -> Any?,
    ): ServiceBinderSpoofer.Fabricated? = when {
        method.startsWith("requestPinShortcut") || method.startsWith("requestPinItem") -> {
            pinRequests++
            if (pinRequests <= 5) log("快捷方式：应答建快捷方式请求（宿主桌面不会真的多出图标）")
            ServiceBinderSpoofer.fabricated(true)
        }

        method.startsWith("getShortcuts") ||
            method.startsWith("getDynamicShortcuts") ||
            method.startsWith("getManifestShortcuts") ||
            method.startsWith("getPinnedShortcuts") ->
            CollectionShapes.empty(returnType, log)?.let { ServiceBinderSpoofer.fabricated(it) }

        method.startsWith("hasShortcutHostPermission") -> ServiceBinderSpoofer.fabricated(true)

        else -> null
    }
}
