package com.tony.opengbox.core.engine.spoof

import android.content.Context
import java.io.File

/**
 * 容器内的 **存储容量隔离**。
 *
 * 现状：`StorageStatsManager.getTotalBytes/getFreeBytes` 报的是**整机**容量与剩余，
 * 应用据此判断"够不够下载"、"是不是低空间设备"，也把它当设备指纹的一部分。
 *
 * 做法：[ServiceBinderSpoofer] 换掉 `storagestats` 服务，按容器配额应答：
 * ```
 * 总容量 = 64 GiB（常量，够绝大多数应用判断"不是小存储设备"）
 * 剩余   = 总容量 - 容器已用（容器目录实际占用，30s 内复用）
 * ```
 *
 * 已知限制：走 **文件系统** 的查询（`StatFs`、`File.getUsableSpace()`、
 * `StorageManager.getAllocatableBytes()`）拿到的仍是真实磁盘数字 —— 那些是 native 调用，
 * 需要 native hook 才能改。
 */
class StorageSpoofer(
    private val hostContext: Context,
    private val config: () -> SpoofConfig,
    private val log: (String) -> Unit,
) {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    @Volatile
    private var usedBytes: Long = -1L

    @Volatile
    private var usedAt: Long = 0L

    fun status(): String = when {
        installed -> "存储伪造：已接管（配额 ${quotaBytes() / GB} GiB，已用 ${usedContainerBytes() / MB} MB）"
        failure != null -> "存储伪造：不可用（$failure）"
        else -> "存储伪造：未初始化"
    }

    @Synchronized
    fun install(): Boolean {
        if (installed) return true
        if (failure != null) return false
        val result = ServiceBinderSpoofer.install(
            serviceName = "storagestats",
            interfaceName = "android.app.usage.IStorageStatsManager",
            label = "storage",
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
        method.startsWith("queryStatsFor") -> {
            val parcel = android.os.Parcel.obtain()
            val stats = try {
                parcel.writeLong(usedContainerBytes())
                parcel.writeLong(0L)
                parcel.writeLong(0L)
                parcel.setDataPosition(0)
                android.app.usage.StorageStats.CREATOR.createFromParcel(parcel)
            } finally { parcel.recycle() }
            ServiceBinderSpoofer.fabricated(stats)
        }
        method.startsWith("getTotalBytes") -> ServiceBinderSpoofer.fabricated(quotaBytes())
        method.startsWith("getFreeBytes") ->
            ServiceBinderSpoofer.fabricated((quotaBytes() - usedContainerBytes()).coerceAtLeast(0L))

        method.startsWith("getCacheBytes") || method.startsWith("getCacheQuotaBytes") ->
            ServiceBinderSpoofer.fabricated(usedContainerBytes())

        else -> null
    }

    fun quotaBytes(): Long = QUOTA_GB * GB

    /** 容器数据目录的占用（30 秒内复用；统计类调用可能很频繁）。 */
    fun usedContainerBytes(): Long {
        val now = System.currentTimeMillis()
        val cached = usedBytes
        if (cached >= 0 && now - usedAt < 30_000) return cached
        val root = runCatching { File(hostContext.filesDir, "container") }.getOrNull()
        val used = runCatching {
            root?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
        }.getOrDefault(0L)
        usedBytes = used
        usedAt = now
        return used
    }

    private companion object {
        const val GB = 1024L * 1024L * 1024L
        const val MB = 1024L * 1024L

        /** 容器对外报的总容量。 */
        const val QUOTA_GB = 64L
    }
}
