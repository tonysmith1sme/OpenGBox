package com.tony.opengbox.core.engine.spoof

import android.content.Context
import android.net.wifi.WifiManager
import java.lang.reflect.Method

/**
 * 容器内的 **WiFi 隔离**。
 *
 * 真机上容器与宿主共享同一张网卡，所以"WiFi 开了没、扫到哪些网络、连过哪些热点"
 * 拿到的全是宿主的真实数据 —— 其中 **扫描结果与已保存网络** 是最直接的指纹/位置线索
 * （邻居 SSID 能反推地理位置）。
 *
 * 做法：[ServiceBinderSpoofer] 换掉 `wifi` 服务，按方法名应答：
 * - `getScanResults*` / `getConfiguredNetworks*` → 空列表
 * - `getWifiEnabledState` / `isWifiEnabled` → 已启用
 * - `getConnectionInfo*` → **仍转发真实值**：`WifiInfo` 在 SDK 里没有公开构造函数，
 *   字段也是非 SDK 成员（hidden API 会过滤），造不出可信对象。这条是已知限制。
 *
 * 坑：wifi 接口里列表方法的返回值不是 `List`，而是 **`ParceledListSlice`**
 * （而且模块化之后是 wifi apex 自己 repackage 的那份类）。返回 `emptyList()` 会直接
 * ClassCastException —— 所以这里按**接口声明的返回类型**反射构造对象。
 */
class WifiSpoofer(
    private val hostContext: Context,
    private val config: () -> SpoofConfig,
    private val log: (String) -> Unit,
) {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    fun status(): String = when {
        installed -> "WiFi 隔离：已接管（扫描结果/已保存网络返回空；SSID 仍来自宿主）"
        failure != null -> "WiFi 隔离：不可用（$failure）"
        else -> "WiFi 隔离：未初始化"
    }

    @Synchronized
    fun manager(): WifiManager? {
        if (!installed && failure == null) {
            val result = ServiceBinderSpoofer.install(
                serviceName = "wifi",
                interfaceName = "android.net.wifi.IWifiManager",
                label = "wifi",
                log = log,
                fabricate = ::fabricate,
            )
            installed = result.installed
            if (!result.installed) failure = result.note
            log(status())
        }
        if (failure != null) return null
        return runCatching {
            hostContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        }.getOrNull()
    }

    private fun fabricate(
        method: String,
        args: Array<Any?>?,
        returnType: Class<*>?,
        forward: () -> Any?,
    ): ServiceBinderSpoofer.Fabricated? = when {
        method.startsWith("getScanResults") ||
            method.startsWith("getConfiguredNetworks") ||
            method.startsWith("getWifiConfigs") ||
            method.startsWith("getNetworkSuggestions") ->
            ServiceBinderSpoofer.fabricated(emptyListFor(returnType))

        method.startsWith("getWifiEnabledState") ->
            ServiceBinderSpoofer.fabricated(ENABLED_STATE)

        method.startsWith("isWifiEnabled") ||
            method.startsWith("isScanAlwaysAvailable") ||
            method.startsWith("isEnhancedPowerReportingSupported") ->
            ServiceBinderSpoofer.fabricated(true)

        else -> null
    }

    /**
     * 按返回类型给"空集合"：接口要 `ParceledListSlice` 就反射造一个，
     * 要 `List` 就给空表，其它类型不伪造（返回 null → 转发真实服务，避免类型错）。
     */
    private fun emptyListFor(returnType: Class<*>?): Any? {
        if (returnType == null) return emptyList<Any>()
        if (returnType == List::class.java || returnType == java.util.List::class.java) {
            return emptyList<Any>()
        }
        if (!returnType.name.endsWith("ParceledListSlice")) return null
        // 不同版本构造函数签名不同：(MutableList) / (List)；两个都试，都失败才记日志
        val attempts = listOf(MutableList::class.java, List::class.java)
        for (paramType in attempts) {
            val created = runCatching {
                val ctor = returnType.getConstructor(paramType)
                ctor.isAccessible = true
                ctor.newInstance(ArrayList<Any>())
            }.getOrNull()
            if (created != null) return created
        }
        log("wifi: 构造 ${returnType.simpleName} 失败（尝试了 MutableList/List 两种构造函数）")
        return null
    }

    private companion object {
        /** `WifiManager.WIFI_STATE_ENABLED`。 */
        const val ENABLED_STATE = 3

        @Suppress("unused")
        fun unused(method: Method) = method
    }
}
