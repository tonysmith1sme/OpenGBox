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

    @Volatile
    private var location: LocationSpoofer? = null

    @Volatile
    private var telephony: TelephonySpoofer? = null

    @Volatile
    private var wifi: WifiSpoofer? = null

    @Volatile
    private var storage: StorageSpoofer? = null

    @Volatile
    private var installed: Boolean = false

    /** 哪个 guest 正在这个进程里跑（决定派生出来的 IMEI/IMSI）。 */
    fun activate(pkg: String, cfg: SpoofConfig = config) {
        packageName = pkg
        config = cfg
    }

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

        runCatching { locationSpoofer.manager() }
            .onFailure { notes += "位置伪造安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { telephonySpoofer.manager() }
            .onFailure { notes += "运营商伪造安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { wifiSpoofer.manager() }
            .onFailure { notes += "WiFi 隔离安装异常：${it.javaClass.simpleName}: ${it.message}" }
        runCatching { storageSpoofer.install() }
            .onFailure { notes += "存储伪造安装异常：${it.javaClass.simpleName}: ${it.message}" }
        return notes
    }

    fun isInstalled(): Boolean = installed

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
    }
}
