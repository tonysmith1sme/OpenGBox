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
 * 2. 具体有哪些前缀（`/data/data`、`/data/user/0`、`/data/user_de/0`、
 *    `Android/{data,obb,media}`）是纯字符串逻辑，放在这里能单测。
 *
 * 多开说明：两个实例的 guest 前缀**完全相同**，靠 native 分组是分不开的 ——
 * 所以同包名的不同实例必须落到不同进程（见 `SlotProcesses.indexForInstance`）。
 */
object GuestPathRules {

    data class Rule(val guest: String, val host: String)

    /**
     * @param packageName guest 包名（用于拼 `/data/user/0/<pkg>` 等）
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
    ): List<Rule> {
        val out = ArrayList<Rule>(6)
        if (guestDataDir.isNotEmpty() && hostDataDir.isNotEmpty()) {
            out += Rule(guestDataDir, hostDataDir)
            // /data/user/0/<pkg>、/data/user_de/0/<pkg> 与 /data/data/<pkg> 是同一处
            if (guestDataDir.startsWith("/data/data/")) {
                out += Rule("/data/user/0/$packageName", hostDataDir)
                out += Rule("/data/user_de/0/$packageName", hostDataDir)
            }
        }
        if (guestExternalDir.isNotEmpty() && hostExternalDir.isNotEmpty()) {
            out += Rule(guestExternalDir, hostExternalDir)
            val marker = "/Android/data/"
            val pos = guestExternalDir.indexOf(marker)
            if (pos >= 0) {
                val root = guestExternalDir.substring(0, pos)
                out += Rule("$root/Android/obb/$packageName", "$hostExternalDir/obb")
                out += Rule("$root/Android/media/$packageName", "$hostExternalDir/media")
            }
        }
        return out
    }
}
