package com.tony.opengbox.core.engine.spoof

/**
 * 容器内的 **设备管理（DevicePolicy）应答**。
 *
 * 真机现场：Play Store 启动时 `DevicePolicyManager.getDeviceOwnerComponentOnAnyUser()`
 * → `IDevicePolicyManager.getDeviceOwnerComponent(...)` 抛
 * ```
 * java.lang.SecurityException: Calling identity is not authorized
 *   at android.app.admin.IDevicePolicyManager$Stub$Proxy.getDeviceOwnerComponent
 *   at kxx.U(PG:92)  ← Finsky 的设备策略检查
 * ```
 * 容器里的 guest 用宿主 uid，没有 MANAGE_DEVICE_ADMINS / INTERACT_ACROSS_USERS，
 * 这类查询必然被拒。容器里也不存在"设备所有者"，一律应答"没有"即可。
 */
class DevicePolicySpoofer(
    private val log: (String) -> Unit,
) {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    private var answered = 0

    fun status(): String = when {
        installed -> "设备管理应答：已接管（应答 $answered 次）"
        failure != null -> "设备管理应答：不可用（$failure）"
        else -> "设备管理应答：未初始化"
    }

    @Synchronized
    fun install(): Boolean {
        if (installed) return true
        if (failure != null) return false
        val result = ServiceBinderSpoofer.install(
            serviceName = "device_policy",
            interfaceName = "android.app.admin.IDevicePolicyManager",
            label = "device_policy",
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
        val name = method
        // 设备所有者 / 资料所有者：容器里没有 → null
        if (name.startsWith("getDeviceOwner") || name.startsWith("getProfileOwner")) {
            answered++
            if (answered <= 5) log("设备管理应答：$name → null")
            return ServiceBinderSpoofer.fabricated(null)
        }
        // 各种布尔判断：没有托管、没有设备所有者、不是设备管理器
        if (name.startsWith("isDeviceManaged") ||
            name.startsWith("isDeviceOwner") ||
            name.startsWith("isProfileOwner") ||
            name.startsWith("isAdminActive") ||
            name.startsWith("isDeviceProvisioned") ||
            name.startsWith("hasDeviceOwner") ||
            name.startsWith("hasProfileOwner")
        ) {
            answered++
            if (answered <= 5) log("设备管理应答：$name → false")
            return ServiceBinderSpoofer.fabricated(false)
        }
        // 管理员列表：空
        if (name.startsWith("getActiveAdmins") ||
            name.startsWith("getDeviceOwner") ||
            name.startsWith("listAllAdmins") ||
            name.startsWith("getProfileOwner")
        ) {
            return CollectionShapes.empty(returnType, log)?.let { ServiceBinderSpoofer.fabricated(it) }
        }
        // 枚举用户同样需要 MANAGE_USERS / INTERACT_ACROSS_USERS
        if (name.startsWith("queryUsers") || name.startsWith("getUsers")) {
            return CollectionShapes.empty(returnType, log)?.let { ServiceBinderSpoofer.fabricated(it) }
        }
        return null
    }
}
