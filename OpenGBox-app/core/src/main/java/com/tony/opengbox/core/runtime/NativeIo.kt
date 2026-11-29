package com.tony.opengbox.core.runtime

import com.tony.opengbox.core.model.InstalledApp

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
    ): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching {
            nativeSetRules(app.packageName, guestDataDir, guestExternalDir, hostDataDir, hostExternalDir)
        }.getOrDefault(false)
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

    private external fun nativeSetHookProcMaps(enabled: Boolean): Boolean

    private external fun nativeMapPidSelfFile(name: String, enabled: Boolean): Boolean

    private external fun nativeAddNativeProp(key: String, value: String): Boolean

    private external fun nativeAddBlockPropKey(key: String): Boolean

    private external fun nativeSetRules(
        pkg: String,
        guestDataDir: String,
        guestExternalDir: String,
        hostDataDir: String,
        hostExternalDir: String,
    ): Boolean

    private external fun nativeSetEnabled(enabled: Boolean): Boolean
}
