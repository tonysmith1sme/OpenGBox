package com.tony.opengbox.core.engine.systemservice

/**
 * PendingIntent 改写用到的纯逻辑（可 JVM 单测）。
 *
 * 背景：guest 创建的 PendingIntent 由**系统**在点击时发送，不经过我们进程里的 AM 代理；
 * 而它指向的 guest 组件在系统里并不存在。所以必须在"创建时"就把目标换成本容器页
 * （见 [AmHook.interceptPendingIntentCreation]），这里只放"该不该改写""要带哪些 extra"的判定。
 */
object PendingIntentRoute {
    // IActivityManager intent sender kinds. Type 3 is an Activity result token.
    const val BROADCAST = 1
    const val ACTIVITY = 2
    const val SERVICE = 4
    const val FOREGROUND_SERVICE = 5
    const val KEY_KIND = "opengbox.extra.sender_kind"
    const val KEY_USER = "opengbox.extra.sender_user"
    const val KEY_CREATOR = "opengbox.extra.sender_creator"
    const val KEY_PROCESS = "opengbox.extra.sender_process"
    const val KEY_INSTALLATION = "opengbox.extra.target_installation"
    const val KEY_CREATOR_INSTALLATION = "opengbox.extra.creator_installation"

    data class Target(
        val packageName: String, val instance: Int, val user: Int, val index: Int,
        val creator: String, val process: String? = null,
        val installation: String = "", val creatorInstallation: String? = null,
    )

    /** Known AOSP prefix; do not scan arbitrary String arguments for package names. */
    fun callerPackageIndex(parameterTypes: List<String>): Int? =
        if (parameterTypes.getOrNull(0) == "int" && parameterTypes.getOrNull(1) == "java.lang.String") 1 else null

    /** 容器页 extras 的键（与 `ProxyActivity.EXTRA_*` 保持同值，集中在一处便于单测）。 */
    const val KEY_PACKAGE = "opengbox.extra.package"
    const val KEY_COMPONENT = "opengbox.extra.component"
    const val KEY_ORIGINAL_URI = "opengbox.extra.original_uri"
    const val KEY_SLOT = "opengbox.extra.slot"
    const val KEY_INSTANCE = "opengbox.extra.instance"
    const val KEY_FROM_PENDING_INTENT = "opengbox.extra.from_pending_intent"

    /**
     * 这个 Intent 是否该被改写成"打开容器页"。
     *
     * @return 命中的 guest 包名；null 表示不是容器内的目标（放行）
     */
    fun guestPackage(
        componentPackage: String?,
        intentPackage: String?,
        containers: Set<String>,
    ): String? {
        val pkg = componentPackage ?: intentPackage ?: return null
        return pkg.takeIf { it in containers }
    }

    /** 改写后要带进容器页的 extras（原 Intent 走 URI，其余是路由信息）。 */
    fun extras(
        guestPackage: String,
        componentClass: String?,
        originalUri: String?,
        slot: Int,
        instance: Int,
    ): Map<String, Any> = buildMap {
        put(KEY_PACKAGE, guestPackage)
        if (!componentClass.isNullOrBlank()) put(KEY_COMPONENT, componentClass)
        if (!originalUri.isNullOrBlank()) put(KEY_ORIGINAL_URI, originalUri)
        put(KEY_SLOT, slot)
        put(KEY_INSTANCE, instance)
        put(KEY_FROM_PENDING_INTENT, true)
    }
}
