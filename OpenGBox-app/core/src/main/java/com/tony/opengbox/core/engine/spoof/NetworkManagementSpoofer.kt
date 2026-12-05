package com.tony.opengbox.core.engine.spoof

/**
 * 容器内的 `network_management` 服务应答（只为放行 WebView）。
 *
 * 真机现场：microG 的登录页要建 WebView，加载 provider 时框架会走
 * `LoadedApk.setVmPolicy → StrictMode.setVmPolicy → INetworkManagementService
 * .setUidCleartextNetworkPolicy`，而我们（宿主 uid）没有
 * `NETWORK_STACK / MAINLINE_NETWORK_STACK` 权限：
 * ```
 * E WebViewFactory: error instantiating provider
 *   java.lang.SecurityException: Requires one of the following permissions:
 *   android.permission.NETWORK_STACK, android.permission.MAINLINE_NETWORK_STACK.
 * ```
 * 这条策略只是"给这个 uid 设明文流量策略"，容器里没有实际意义 —— 应答成功即可。
 */
class NetworkManagementSpoofer(
    private val log: (String) -> Unit,
) {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    private var cleared = 0

    fun status(): String = when {
        installed -> "网络管理应答：已接管（明文策略放行 $cleared 次）"
        failure != null -> "网络管理应答：不可用（$failure）"
        else -> "网络管理应答：未初始化"
    }

    @Synchronized
    fun install(): Boolean {
        if (installed) return true
        if (failure != null) return false
        val result = ServiceBinderSpoofer.install(
            serviceName = "network_management",
            interfaceName = "android.os.INetworkManagementService",
            label = "network_management",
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
        if (!method.startsWith("setUidCleartextNetworkPolicy")) return null
        cleared++
        if (cleared <= 3) log("网络管理应答：$method → 放行（WebView 需要）")
        return ServiceBinderSpoofer.fabricated(null)
    }
}
