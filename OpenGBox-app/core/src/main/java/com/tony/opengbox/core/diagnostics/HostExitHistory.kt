package com.tony.opengbox.core.diagnostics

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.tony.opengbox.core.engine.proxy.SlotProcesses

/** 进程在 Java 异常处理器之前退出时，只读系统为 OpenGBox 保留的退出摘要。 */
object HostExitHistory {
    data class Exit(val time: Long, val process: String, val reason: String)

    // Settings runs in the host. Keep the guest-side answer unchanged, even for
    // guest code that explicitly asks for the host package.
    private val reading = ThreadLocal<Boolean>()

    internal fun isOwnQuery(requested: Any?, host: String): Boolean =
        reading.get() == true && requested == host

    fun recent(context: Context): List<Exit>? {
        if (Build.VERSION.SDK_INT < 30) return null
        val host = context.packageName
        return runCatching {
            if (Application.getProcessName() != host) return null
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            reading.set(true)
            val records = try {
                am.getHistoricalProcessExitReasons(host, 0, 24)
            } finally {
                reading.remove()
            }
            records.mapNotNull { record ->
                val reason = describe(record.reason, record.status) ?: return@mapNotNull null
                val process = processLabel(host, record.processName) ?: return@mapNotNull null
                Exit(record.timestamp, process, reason)
            }.sortedByDescending { it.time }.take(3)
        }.getOrNull()
    }

    internal fun processLabel(host: String, process: String?): String? {
        if (process == host) return "主进程"
        if (process == null || !process.startsWith("$host:g")) return null
        val slot = process.substring(host.length + 2).toIntOrNull() ?: return null
        return if (slot in 1..SlotProcesses.COUNT && process == "$host:g$slot") ":g$slot" else null
    }

    internal fun describe(reason: Int, status: Int): String? = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> if (status == 0) null else "进程自行退出（状态码 $status）"
        ApplicationExitInfo.REASON_CRASH -> "应用崩溃"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生代码崩溃"
        ApplicationExitInfo.REASON_ANR -> "应用无响应"
        ApplicationExitInfo.REASON_SIGNALED -> "进程收到信号 $status"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "系统内存不足"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "进程初始化失败"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "资源使用过高"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "依赖进程退出"
        else -> null
    }
}
