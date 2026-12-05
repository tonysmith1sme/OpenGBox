package com.tony.opengbox.core.engine.spoof

/**
 * 容器内的 **用户状态应答**（`user` 服务 / `IUserManager`）。
 *
 * 真机现场：Play Store 40 启动时抛
 * ```
 * com.google.android.finsky.actor.impl.ActorException: actor failed
 * Caused by: FileStorageUnavailableException: Cannot access credential-protected data from direct boot
 * ```
 * 也就是说它认为设备还停在 **direct boot**（还没解锁用户）。GMS 的文件层用
 * `UserManager.isUserUnlocked()` 判断能否读凭据保护存储；容器里这个查询没人应答，
 * 拿到 false，于是 Play Store 直接判定"数据不可访问"并在后台线程崩掉。
 *
 * 应答规则：所有"用户是否可用"类查询一律 true —— 容器里 guest 的数据目录就是普通
 * 应用私有目录，本来就是解锁后才可写的。
 */
class UserManagerSpoofer(
    private val config: () -> SpoofConfig,
    private val log: (String) -> Unit,
) {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    private var unlockQueries = 0
    private var userEnumerations = 0
    private var hits = 0

    fun status(): String = when {
        installed -> "用户状态：已接管（isUserUnlocked→true 应答 $unlockQueries 次）"
        failure != null -> "用户状态：不可用（$failure）"
        else -> "用户状态：未初始化"
    }

    @Synchronized
    fun install(): Boolean {
        if (installed) return true
        if (failure != null) return false
        val result = ServiceBinderSpoofer.install(
            serviceName = "user",
            interfaceName = "android.os.IUserManager",
            label = "user",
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
        // 诊断：user 服务到底有没有被调到（Play Store 的 query users 一直报权限错）
        hits++
        if (hits <= 12) log("用户状态：收到调用 $name")
        val unlocked = name.startsWith("isUserUnlocked") ||
            name.startsWith("isUserRunning") ||
            name.startsWith("isUserForeground") ||
            name.startsWith("isUserStarting") ||
            name.startsWith("isUserSwitcherEnabled")
        if (unlocked) {
            unlockQueries++
            if (unlockQueries <= 5) log("用户状态：$name → true（否则 Play Store 会以为还在 direct boot）")
            return ServiceBinderSpoofer.fabricated(true)
        }

        // 枚举用户需要 MANAGE_USERS / CREATE_USERS 权限，guest 用的是宿主 uid，必然被拒
        // （Play Store 启动时直接 FATAL：SecurityException … to: query users）。
        if (name.startsWith("queryUsers") || name == "getUsers" || name.startsWith("getUsers")) {
            userEnumerations++
            if (userEnumerations <= 5) log("用户状态：$name → 空列表（枚举用户需要 MANAGE_USERS）")
            return CollectionShapes.empty(returnType, log)?.let { ServiceBinderSpoofer.fabricated(it) }
        }
        return null
    }
}
