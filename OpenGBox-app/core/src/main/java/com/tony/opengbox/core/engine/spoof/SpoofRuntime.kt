package com.tony.opengbox.core.engine.spoof

import android.content.Context
import android.location.LocationManager
import android.telephony.TelephonyManager

/**
 * 位置 / 运营商伪造的**进程级入口**。
 *
 * 为什么必须是"进程级、越早越好"：
 * `LocationManager` / `TelephonyManager` 在**构造时**就把服务 Binder 抓进字段，
 * 之后不再查 `ServiceManager`。所以必须赶在任何人第一次 `getSystemService` 之前
 * 把 `ServiceManager.sCache` 换掉 —— 晚一步（例如等 guest 的 ContentProvider 都
 * 初始化完）就会出现"接管成功但 guest 读到的还是真实值"（真机实测过这个现象）。
 *
 * 因此：
 * - 引擎初始化（[com.tony.opengbox.core.ContainerEngine]）时就调用 [install]；
 * - guest 包名 / 配置用 [activate] 在创建 guest 实例时更新，
 *   伪造逻辑本身按需读取（同一进程只跑一个 guest，不存在串台）。
 */
object SpoofRuntime {

    @Volatile
    private var packageName: String = "com.tony.opengbox"

    @Volatile
    private var config: SpoofConfig = SpoofConfig.DEFAULT

    /** 当前容器实例号（多开用；剪贴板按实例分组）。 */
    @Volatile
    private var instanceId: Int = 1

    @Volatile
    private var location: LocationSpoofer? = null

    @Volatile
    private var telephony: TelephonySpoofer? = null

    @Volatile
    private var wifi: WifiSpoofer? = null

    @Volatile
    private var storage: StorageSpoofer? = null

    @Volatile
    private var connectivity: ConnectivitySpoofer? = null

    @Volatile
    private var bluetooth: BluetoothSpoofer? = null

    @Volatile
    private var shortcut: ShortcutSpoofer? = null

    @Volatile
    private var userManager: UserManagerSpoofer? = null

    @Volatile
    private var packageService: PackageServiceSpoofer? = null

    @Volatile
    private var activityService: ActivityServiceSpoofer? = null

    @Volatile
    private var devicePolicy: DevicePolicySpoofer? = null

    @Volatile
    private var networkManagement: NetworkManagementSpoofer? = null

    @Volatile
    private var clipboard: ClipboardSpoofer? = null

    @Volatile
    private var guestServicesInstalled = false

    @Volatile
    private var installed: Boolean = false

    /** 哪个 guest 正在这个进程里跑（决定派生出来的 IMEI/IMSI）。 */
    fun activate(pkg: String, cfg: SpoofConfig = config, instance: Int = instanceId) {
        packageName = pkg
        config = cfg
        instanceId = instance
    }

    /** 当前实例号（剪贴板按实例分组，见 [ClipboardSpoofer]）。 */
    fun currentInstance(): Int = instanceId

    fun currentPackage(): String = packageName

    fun currentConfig(): SpoofConfig = config

    /**
     * 安装伪造（幂等）。**必须在 guest 代码第一次取系统服务之前调用。**
     *
     * @return 每一步的结果（日志/诊断用）
     */
    @Synchronized
    fun install(context: Context, log: (String) -> Unit): List<String> {
        if (installed) return emptyList()
        installed = true
        val notes = ArrayList<String>()

        val locationSpoofer = LocationSpoofer(context.applicationContext ?: context, { config }) { line ->
            log(line)
            notes += line
        }
        val telephonySpoofer = TelephonySpoofer(
            context.applicationContext ?: context,
            { config },
            { packageName },
        ) { line ->
            log(line)
            notes += line
        }
        location = locationSpoofer
        telephony = telephonySpoofer

        val wifiSpoofer = WifiSpoofer(context.applicationContext ?: context, { config }) { line ->
            log(line)
            notes += line
        }
        val storageSpoofer = StorageSpoofer(context.applicationContext ?: context, { config }) { line ->
            log(line)
            notes += line
        }
        wifi = wifiSpoofer
        storage = storageSpoofer

        val networkManagementSpoofer = NetworkManagementSpoofer { line ->
            log(line)
            notes += line
        }
        networkManagement = networkManagementSpoofer

        val devicePolicySpoofer = DevicePolicySpoofer { line ->
            log(line)
            notes += line
        }
        devicePolicy = devicePolicySpoofer

        val activityServiceSpoofer = ActivityServiceSpoofer { line ->
            log(line)
            notes += line
        }
        activityService = activityServiceSpoofer

        val packageServiceSpoofer = PackageServiceSpoofer(context) { line ->
            log(line)
            notes += line
        }
        packageService = packageServiceSpoofer

        val userManagerSpoofer = UserManagerSpoofer({ config }) { line ->
            log(line)
            notes += line
        }
        userManager = userManagerSpoofer

        val bluetoothSpoofer = BluetoothSpoofer({ config }) { line ->
            log(line)
            notes += line
        }
        val shortcutSpoofer = ShortcutSpoofer({ config }) { line ->
            log(line)
            notes += line
        }
        bluetooth = bluetoothSpoofer
        shortcut = shortcutSpoofer

        runCatching { PowerServiceAdapter.install(context.packageName, log) }
            .onFailure { notes += "电源归因适配安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { locationSpoofer.manager() }
            .onFailure { notes += "位置伪造安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { telephonySpoofer.manager() }
            .onFailure { notes += "运营商伪造安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { wifiSpoofer.manager() }
            .onFailure { notes += "WiFi 隔离安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { storageSpoofer.install() }
            .onFailure { notes += "存储伪造安装异常：${it.javaClass.simpleName}: ${it.message}" }
        // 装完代理后清掉系统服务缓存：之前取过的 UserManager / PackageManager 会一直握着
        // 原始 binder，导致我们的 sCache 代理一次都收不到调用（Play Store 的 query users 就是这样）
        val evicted = com.tony.opengbox.core.engine.reflect.ServiceCacheEvictor.evictAll(context)
        notes += "系统服务缓存：${if (evicted) "已清空（下次 getSystemService 会拿到代理）" else "清理失败（${com.tony.opengbox.core.engine.reflect.ServiceCacheEvictor.lastNote}）"}"

        runCatching { networkManagementSpoofer.install() }
            .onFailure { notes += "网络管理应答安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { devicePolicySpoofer.install() }
            .onFailure { notes += "设备管理应答安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { activityServiceSpoofer.install() }
            .onFailure { notes += "activity 直连应答安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { packageServiceSpoofer.install() }
            .onFailure { notes += "包管理应答安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { userManagerSpoofer.install() }
            .onFailure { notes += "用户状态应答安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { bluetoothSpoofer.install() }
            .onFailure { notes += "蓝牙隔离安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { shortcutSpoofer.install() }
            .onFailure { notes += "快捷方式隔离安装异常：${it.javaClass.simpleName}: ${it.message}" }
        return notes
    }

    fun isInstalled(): Boolean = installed

    /**
     * **只在跑 guest 的进程里**安装的两项：网络状态隔离、剪贴板隔离。
     *
     * 为什么不能放进 [install]（那个会在所有进程里跑）：
     * - 剪贴板必须保留宿主主进程的真实实现，否则应用自己的「复制」按钮就废了；
     * - 宿主界面也要用真实的网络状态判断。
     */
    @Synchronized
    fun installGuestServices(context: Context, log: (String) -> Unit): List<String> {
        if (guestServicesInstalled) return emptyList()
        guestServicesInstalled = true
        val notes = ArrayList<String>()

        val connectivitySpoofer = ConnectivitySpoofer({ config }) { line ->
            log(line)
            notes += line
        }
        val clipboardSpoofer = ClipboardSpoofer(
            context = context,
            config = { config },
            // 多开分组：每个实例一份剪贴板（同一实例内的不同应用共享）
            dirProvider = { java.io.File(context.filesDir, "clipboard/inst-$instanceId") },
        ) { line ->
            log(line)
            notes += line
        }
        connectivity = connectivitySpoofer
        clipboard = clipboardSpoofer

        // 之前 `fakeConnectivity` 只用于状态显示，安装是无条件的 —— 开关形同虚设。
        // 现在让它真正控制安装：排查"Play Store 连不上网是不是我们伪装造成的"
        // 需要能一键关掉这个 hook 做对照实验。
        if (config.fakeConnectivity) {
            runCatching { connectivitySpoofer.install() }
                .onFailure { notes += "网络隔离安装异常：${it.javaClass.simpleName}: ${it.message}" }
        } else {
            notes += "网络隔离：已按配置关闭（不做 connectivity hook）"
        }
        runCatching { clipboardSpoofer.install() }
            .onFailure { notes += "剪贴板隔离安装异常：${it.javaClass.simpleName}: ${it.message}" }
        return notes
    }

    /** 剪贴板状态（诊断用）。 */
    fun clipboardState(): String = clipboard?.containerState() ?: "剪贴板隔离：未初始化"

    /** 容器剪贴板里的文本（供跨进程共享自检）。 */
    fun clipboardText(): String? = clipboard?.peekText()

    /** 给 guest 用的管理器（没装成功时返回 null，调用方退回宿主实例）。 */
    fun locationManager(): LocationManager? = location?.manager()

    fun telephonyManager(): TelephonyManager? = telephony?.manager()

    fun wifiManager(): Any? = wifi?.manager()

    /** 伪造状态（诊断/设置页）。 */
    fun status(): List<String> = buildList {
        if (config.fakeLocation) add(location?.status() ?: "位置伪造：未初始化")
        if (config.fakeTelephony) add(telephony?.status() ?: "运营商伪造：未初始化")
        if (config.fakeWifi) add(wifi?.status() ?: "WiFi 隔离：未初始化")
        if (config.fakeStorage) add(storage?.status() ?: "存储伪造：未初始化")
        if (config.fakeConnectivity) add(connectivity?.status() ?: "网络隔离：未初始化")
        if (config.fakeClipboard) add(clipboard?.status() ?: "剪贴板隔离：未初始化")
        if (config.fakeBluetooth) add(bluetooth?.status() ?: "蓝牙隔离：未初始化")
        if (config.fakeShortcut) add(shortcut?.status() ?: "快捷方式隔离：未初始化")
        add(userManager?.status() ?: "用户状态：未初始化")
        add(packageService?.status() ?: "包管理应答：未初始化")
        add(activityService?.status() ?: "activity 直连应答：未初始化")
        add(devicePolicy?.status() ?: "设备管理应答：未初始化")
        add(networkManagement?.status() ?: "网络管理应答：未初始化")
    }
}
