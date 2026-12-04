package com.tony.opengbox.core.engine.jni

import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.client.*

/**
 * native IO 重定向的桥（M3 native 部分）。
 *
 * 现状：**未启用**。原因与计划见 `docs/13-M3-native-IO重定向设计.md`：
 * - 需要 NDK + ByteHook（当前构建环境未安装）；
 * - 需要真机验证（本机没有可用虚拟化，无法跑模拟器）。
 *
 * 设计上保持"缺失即降级"：`System.loadLibrary` 失败时 [status] 返回 [Status.UNAVAILABLE]，
 * 上层的 Java 层隔离（[GuestStorage]）继续生效，应用不会因为缺少 so 而崩溃。
 */
object NativeIo {

    enum class Status { UNAVAILABLE, LOADED }

    private var loaded = false

    val status: Status
        get() = if (loaded) Status.LOADED else Status.UNAVAILABLE

    /** 库名固定，宿主 APK 未来打包 `libopengbox-io.so` 时自动生效。 */
    private const val LIB = "opengbox-io"

    fun ensureLoaded(): Status {
        if (loaded) return Status.LOADED
        loaded = runCatching {
            System.loadLibrary(LIB)
            true
        }.getOrDefault(false)
        return status
    }

    /**
     * 为某个 guest 建立路径映射：`/data/data/<pkg>`、`/data/user/0/<pkg>`、外部存储的
     * `Android/data|obb|media/<pkg>` → 容器目录。
     *
     * @return 是否成功下发给 native（未加载时返回 false，调用方应降级）。
     */
    fun applyRules(
        app: InstalledApp,
        guestDataDir: String,
        guestExternalDir: String,
        hostDataDir: String,
        hostExternalDir: String,
    ): Int {
        if (ensureLoaded() != Status.LOADED) return 0
        val rules = GuestPathRules.rules(
            packageName = app.packageName,
            guestDataDir = guestDataDir,
            guestExternalDir = guestExternalDir,
            hostDataDir = hostDataDir,
            hostExternalDir = hostExternalDir,
        )
        if (rules.isEmpty()) return 0
        // 先清掉该包旧规则（重装/重启后 host 目录可能变了），再逐条追加。
        // 注意：只清自己这个包，别的应用在同一进程里的规则不受影响。
        runCatching { nativeClearRules(app.packageName) }
        var applied = 0
        rules.forEach { rule ->
            if (runCatching { nativeAddRule(app.packageName, rule.guest, rule.host) }.getOrDefault(false)) {
                applied++
            }
        }
        return applied
    }

    /**
     * 声明"本进程属于哪个应用"（进程独占）。
     * @return true 表示独占；false 表示该进程已被其它应用占用（会共享 hook）
     */
    fun markProcessOwner(packageName: String): Boolean {
        if (ensureLoaded() != Status.LOADED) return true
        return runCatching { nativeSetProcessOwner(packageName) }.getOrDefault(true)
    }

    fun processOwner(): String? {
        if (ensureLoaded() != Status.LOADED) return null
        return runCatching { nativeProcessOwner() }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** 清掉某个包的全部规则（卸载/重建实例时用）。 */
    fun clearRules(packageName: String): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeClearRules(packageName) }.getOrDefault(false)
    }

    /**
     * 设置本进程对外暴露的 uid。
     *
     * 用途：容器里多个 guest 共用宿主 uid，应用用 `getuid()` 一比对就能看出
     * "多个实例跑在同一个 uid 下"。给它一个稳定的伪值即可。
     *
     * @return true 表示 native 侧已接受；native 不可用时返回 false（不影响其他功能）
     */
    fun setFakeUid(uid: Int): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeSetFakeUid(uid) }.getOrDefault(false)
    }

    /** 真实 uid（内核盖章值），用于诊断对比。 */
    fun realUid(): Int? {
        if (ensureLoaded() != Status.LOADED) return null
        return runCatching { nativeGetUid() }.getOrNull()
    }

    fun setEnabled(enabled: Boolean): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeSetEnabled(enabled) }.getOrDefault(false)
    }

    // ---- 反检测（照搬 GBox 的 native 开关）----

    /** 等价 `Native.setHookProcMaps(boolean)`：隐藏 inline hook 改动过的 maps 页。 */
    fun setHookProcMaps(enabled: Boolean): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeSetHookProcMaps(enabled) }.getOrDefault(false)
    }

    /** 等价 `Native.mapPidSelfFile(name, boolean)`：伪造 `/proc/self/<name>`。 */
    fun mapPidSelfFile(name: String, enabled: Boolean): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeMapPidSelfFile(name, enabled) }.getOrDefault(false)
    }

    /** 等价 `Native.addNativeProp(k, v)`：覆盖系统属性。 */
    fun addNativeProp(key: String, value: String): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeAddNativeProp(key, value) }.getOrDefault(false)
    }

    /** 等价 `Native.addBlockPropKey(k)`：读取时返回空/默认值。 */
    fun addBlockedPropKey(key: String): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeAddBlockPropKey(key) }.getOrDefault(false)
    }

    /**
     * 读一个属性的**最终呈现值**（经过 override / block 规则）。
     *
     * 不经过 libc，所以能直接反映规则表的效果，不会被 art 的属性缓存掩盖。
     */
    fun readProp(key: String): String? {
        if (ensureLoaded() != Status.LOADED) return null
        return runCatching { nativeReadProp(key) }.getOrNull()
    }

    private external fun nativeReadProp(key: String): String

    /**
     * 下发一条网络黑名单（CIDR），命中时 `connect` 直接返回 ECONNREFUSED。
     *
     * 对应 GBox 的 `Native.addBlockedInetAddress`。风控常靠"能否连上内网/回环"
     * 判断运行环境，阻断后这些探测会表现为连接失败。
     */
    fun blockCidr(cidr: String): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeBlockCidr(cidr) }.getOrDefault(false)
    }

    fun clearBlockedCidrs() {
        if (ensureLoaded() != Status.LOADED) return
        runCatching { nativeClearBlockedCidrs() }
    }

    fun blockedCidrCount(): Int {
        if (ensureLoaded() != Status.LOADED) return 0
        return runCatching { nativeBlockedCidrCount() }.getOrDefault(0)
    }

    /** 自检：尝试连一个地址，返回 errno（0=成功，111=ECONNREFUSED 表示被拦）。 */
    fun testConnect(host: String, port: Int): Int {
        if (ensureLoaded() != Status.LOADED) return -1
        return runCatching { nativeTestConnect(host, port) }.getOrDefault(-1)
    }

    private external fun nativeBlockCidr(cidr: String): Boolean

    private external fun nativeClearBlockedCidrs()

    private external fun nativeBlockedCidrCount(): Int

    private external fun nativeTestConnect(host: String, port: Int): Int

    /**
     * 隐藏一个目录项名：`opendir` + `readdir` 遍历时跳过它。
     *
     * 对应 GBox 的 `Native.addFilterPath`。文件仍然存在（能被 `open` 打开），
     * 只是枚举目录时看不到。
     */
    fun addHideName(name: String): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeAddHideName(name) }.getOrDefault(false)
    }

    fun clearHideNames() {
        if (ensureLoaded() != Status.LOADED) return
        runCatching { nativeClearHideNames() }
    }

    fun hideNameCount(): Int {
        if (ensureLoaded() != Status.LOADED) return 0
        return runCatching { nativeHideNameCount() }.getOrDefault(0)
    }

    private external fun nativeAddHideName(name: String): Boolean

    private external fun nativeClearHideNames()

    private external fun nativeHideNameCount(): Int

    /**
     * 伪造 `/proc/self/cmdline`。
     *
     * 容器里这个文件的真实内容是宿主进程名（`com.tony.opengbox:g1`），
     * 一眼就能看出运行在容器里。伪装成 guest 自己的包名。
     */
    fun setFakeCmdline(value: String): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeSetFakeCmdline(value) }.getOrDefault(false)
    }

    /**
     * 隐藏 frida 注入痕迹（maps 里的 frida / gum-js-loop / gadget / linjector 行）。
     *
     * 对应 GBox 的 `Native.setFidaHookEnabled`。
     */
    fun setFridaHide(enabled: Boolean) {
        if (ensureLoaded() != Status.LOADED) return
        runCatching { nativeSetFridaHide(enabled) }
    }

    fun isFridaHide(): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeIsFridaHide() }.getOrDefault(false)
    }

    private external fun nativeSetFakeCmdline(value: String): Boolean

    private external fun nativeSetFridaHide(enabled: Boolean)

    private external fun nativeIsFridaHide(): Boolean

    private external fun nativeSetHookProcMaps(enabled: Boolean): Boolean

    private external fun nativeMapPidSelfFile(name: String, enabled: Boolean): Boolean

    private external fun nativeAddNativeProp(key: String, value: String): Boolean

    private external fun nativeAddBlockPropKey(key: String): Boolean

    private external fun nativeSetProcessOwner(pkg: String): Boolean

    private external fun nativeProcessOwner(): String

    private external fun nativeAddRule(pkg: String, guestPath: String, hostPath: String): Boolean

    private external fun nativeClearRules(pkg: String): Boolean

    private external fun nativeSetEnabled(enabled: Boolean): Boolean

    /** 设置本进程对外暴露的 uid（-1 恢复真实值）。 */
    private external fun nativeSetFakeUid(uid: Int): Boolean

    /** 真实 uid（内核盖章值）。 */
    private external fun nativeGetUid(): Int
}
