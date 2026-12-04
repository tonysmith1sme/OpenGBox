package com.tony.opengbox.core.engine.jni

import com.tony.opengbox.core.engine.proxy.*

/**
 * 构造 native IO 重定向的规则表（**纯逻辑**，可 JVM 单测）。
 *
 * 规则的语义：guest 看到的路径前缀 → 容器私有目录。
 * 之所以要在 Kotlin 侧把规则一条条算出来，而不是在 C++ 里拼：
 *
 * 1. 规则是**按包名分组**下发的（`nativeAddRule(pkg, guest, host)`），
 *    同一进程里跑多个应用时互不覆盖；
 * 2. 具体有哪些前缀（`/data/data`、`/data/user/N`、`/data/user_de/N`、
 *    `Android/{data,obb,media}`、`/sdcard` 别名）是纯字符串逻辑，放在这里能单测。
 *
 * 多开说明：两个实例的 guest 前缀**完全相同**，靠 native 分组是分不开的 ——
 * 所以同包名的不同实例必须落到不同进程（见 `SlotProcesses.indexForInstance`）。
 */
object GuestPathRules {

    data class Rule(val guest: String, val host: String)

    /**
     * guest 可能看到的 Android 用户号范围。
     *
     * 真机上 `/data/user/0` 与 `/data/user_de/0` 是主用户，工作资料/多用户会用到 10+；
     * 容器里 guest 调 `Environment.getExternalStorageDirectory()` 等 API 时拿到的可能
     * 是宿主的 userId，所以整段枚举比"只做 0"稳。
     */
    val USER_IDS: IntRange = 0..4

    /** 外部存储的等价根：物理上是同一个卷，路径写法有三种。 */
    private val EXTERNAL_ALIASES = listOf("/sdcard", "/storage/self/primary")

    /**
     * @param packageName guest 包名（用于拼 `/data/user/N/<pkg>` 等）
     * @param guestDataDir 例如 `/data/data/com.foo`
     * @param guestExternalDir 例如 `/storage/emulated/0/Android/data/com.foo`
     * @param hostDataDir 例如 `…/files/container/users/0/data/com.foo`
     * @param hostExternalDir 例如 `…/files/container/users/0/data/com.foo/external`
     */
    fun rules(
        packageName: String,
        guestDataDir: String,
        guestExternalDir: String,
        hostDataDir: String,
        hostExternalDir: String,
        userIds: IntRange = USER_IDS,
    ): List<Rule> {
        // 用 LinkedHashMap 去重：多用户枚举会重复产出同一个前缀
        val out = LinkedHashMap<String, Rule>()

        fun add(guest: String, host: String) {
            if (guest.isEmpty() || host.isEmpty()) return
            out[guest] = Rule(guest, host)
        }

        // ---- 1) 私有目录 ----
        if (hostDataDir.isNotEmpty()) {
            add(guestDataDir, hostDataDir)
            // /data/data/<pkg>、/data/user/N/<pkg>、/data/user_de/N/<pkg> 指向同一份数据
            if (guestDataDir.startsWith("/data/data/")) {
                for (uid in userIds) {
                    add("/data/user/$uid/$packageName", hostDataDir)
                    add("/data/user_de/$uid/$packageName", hostDataDir)
                }
            }
        }

        // ---- 2) 外部存储（Android/data|obb|media 三处都要，SDK 30 起 media 也算）----
        val marker = "/Android/data/"
        val pos = guestExternalDir.indexOf(marker)
        if (pos >= 0 && hostExternalDir.isNotEmpty()) {
            val roots = LinkedHashSet<String>()
            roots += guestExternalDir.substring(0, pos) // 例如 /storage/emulated/0
            for (uid in userIds) roots += "/storage/emulated/$uid"
            roots += EXTERNAL_ALIASES
            roots.forEach { root ->
                add("$root/Android/data/$packageName", hostExternalDir)
                add("$root/Android/obb/$packageName", "$hostExternalDir/obb")
                add("$root/Android/media/$packageName", "$hostExternalDir/media")
            }
        }

        return out.values.toList()
    }

    /**
     * 绝不能被重定向的路径前缀。
     *
     * 目前规则全部是"guest 包名相关"的精确前缀，理论上不会误伤；但一旦后续放宽成
     * 目录级规则（例如整个 `/storage/emulated/0`），这张表就是安全网：
     * 最要紧的是**容器自己的目录**，被重定向回去会造成无限递归。
     *
     * @param hostPackage 宿主包名（容器自身）
     */
    fun exemptions(hostPackage: String): List<String> = buildList {
        add("/proc")
        add("/dev")
        add("/system")
        add("/vendor")
        add("/apex")
        add("/data/app")
        add("/data/misc")
        add("/data/local/tmp")
        if (hostPackage.isNotEmpty()) {
            add("/data/data/$hostPackage")
            add("/data/user/0/$hostPackage")
            add("/storage/emulated/0/Android/data/$hostPackage")
        }
    }
}
