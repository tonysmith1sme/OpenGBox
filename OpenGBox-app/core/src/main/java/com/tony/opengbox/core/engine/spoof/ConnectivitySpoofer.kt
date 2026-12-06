package com.tony.opengbox.core.engine.spoof

import android.net.Network
import android.net.NetworkInfo

/**
 * 容器内的 **网络状态隔离**。
 *
 * 现状：容器与宿主共用同一张网卡，`ConnectivityManager` 返回的是宿主的真实网络 ——
 * 其中最能定位到人的是 `NetworkInfo.getExtraInfo()`：在老 API 上它直接是 **WiFi SSID**，
 * 其次是 `getAllNetworks()`：把热点 / VPN / 副卡等"这台设备还有哪些网络"全暴露出来。
 *
 * 做法上刻意**不伪造"在线/离线"**，因为那会直接坑用户：
 * - 谎报在线 → 应用去请求，实际失败；
 * - 谎报离线 → 明明能上网却提示断网；
 * - 把 metered 说成不限流量 → 容器里的下载悄悄吃掉蜂窝流量。
 *
 * 所以只做两件"去掉身份线索、不改变可达性"的事：
 * 1. `getActiveNetworkInfo` / `getNetworkInfo`：保留真实连接状态与类型，
 *    只把 `extraInfo`（SSID）抹掉 —— 用公开构造 + `setDetailedState` 重建一份；
 * 2. `getAllNetworks`：只返回当前活动网络（`getActiveNetwork` 的结果会被记住），
 *    隐藏热点/VPN/副卡的存在。
 *
 * 已知限制：`getLinkProperties`（DNS、网段、接口名）与 `NetworkCapabilities` 的
 * transport 位没有安全的伪造手段（构造出来的对象会让应用误判离线/VPN），仍转发真实值。
 */
class ConnectivitySpoofer(
    private val config: () -> SpoofConfig,
    private val log: (String) -> Unit,
) {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    /** 最近一次 `getActiveNetwork` 的结果（用于过滤 getActiveNetworkInfo 之外的网络枚举）。 */
    @Volatile
    private var activeNetwork: Network? = null

    private var sanitized = 0
    private var filteredNetworks = 0

    fun status(): String = when {
        installed -> "网络隔离：已接管（抹掉 SSID ${sanitized} 次，收敛网络列表 ${filteredNetworks} 次；在线状态不伪造）"
        failure != null -> "网络隔离：不可用（$failure）"
        else -> "网络隔离：未初始化"
    }

    @Synchronized
    fun install(): Boolean {
        if (installed) return true
        if (failure != null) return false
        val result = ServiceBinderSpoofer.install(
            serviceName = "connectivity",
            interfaceName = "android.net.IConnectivityManager",
            label = "connectivity",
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
        // 记住当前活动网络（后面过滤枚举要用）
        method == "getActiveNetwork" || method == "getActiveNetworkForUid" -> {
            val real = runCatching { forward() }.getOrNull()
            activeNetwork = real as? Network
            null
        }

        // 单个网络的详情：保留状态/类型，抹掉 extraInfo（SSID）
        method == "getActiveNetworkInfo" ||
            method == "getActiveNetworkInfoForUid" ||
            method == "getNetworkInfo" ||
            method == "getNetworkInfoForUid" -> {
            val real = runCatching { forward() }.getOrNull() as? NetworkInfo
            val cleaned = sanitize(real)
            if (cleaned != null) sanitized++
            ServiceBinderSpoofer.fabricated(cleaned ?: real)
        }

        // 网络枚举：只留活动网络，隐藏热点/VPN/副卡
        method == "getAllNetworks" -> {
            val real = runCatching { forward() }.getOrNull() as? Array<*> ?: return null
            val active = activeNetwork
            // 必须是 Array<Network>：AIDL 声明返回 `Network[]`，给 Object[] 会在客户端代理里
            // 直接 `ClassCastException: Couldn't convert result of type java.lang.Object[]`
            // （Play Store 的 Cronet 初始化就是这么被我们弄死的：进程被杀 → 首页永远转圈）。
            val kept: Array<Network> = if (active == null) {
                // 没拿到活动网络时保守处理：一个都不返回会误导"没有网络"，所以全转发
                return null
            } else {
                real.filterIsInstance<Network>().filter { it == active }.toTypedArray()
            }
            if (kept.size != real.size) filteredNetworks++
            ServiceBinderSpoofer.fabricated(kept)
        }

        else -> null
    }

    /**
     * 用公开构造 + `setDetailedState` 重建一份 NetworkInfo：
     * 连接状态、类型都沿真实值，`extraInfo` 置空。
     */
    /**
     * 只抹 `extraInfo`（SSID），**原对象原地改**，不重建。
     *
     * 重建过一版 `NetworkInfo(type, subtype, typeName, subtypeName)` + `setDetailedState`，
     * 结果是 Play Store 认为"没网"：首页永远显示"请重试"，而设备其实能直连
     * `play.googleapis.com`（宿主自检 200 / 199ms）。原因在于新建对象丢了
     * `mIsAvailable` / `mExtraInfo` 之类的内部位，跨 binder 回包后客户端拿到的
     * 连接状态和系统本来给的**不是同一个东西**。
     *
     * 现在的原则就一条：**在线/离线一律沿用系统的真实值**，只把身份线索（SSID）清掉。
     */
    private fun sanitize(real: NetworkInfo?): NetworkInfo? {
        if (real == null) return null
        runCatching {
            val f = NetworkInfo::class.java.getDeclaredField("mExtraInfo")
            f.isAccessible = true
            if (f.get(real) != null) f.set(real, null)
        }.onFailure { log("网络隔离：抹 extraInfo 失败 ${it.javaClass.simpleName}: ${it.message}") }
        return real
    }
}
