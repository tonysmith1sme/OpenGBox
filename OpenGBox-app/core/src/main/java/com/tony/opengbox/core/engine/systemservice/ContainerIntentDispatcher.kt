package com.tony.opengbox.core.engine.systemservice

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import com.tony.opengbox.core.engine.context.GuestReceivers
import com.tony.opengbox.core.engine.server.virtualservice.GuestServiceHost
import java.io.File

/**
 * 把"已改写成容器页的 PendingIntent"还原成**它原本的语义**。
 *
 * 背景：guest 创建的 PendingIntent 由系统在点击时发送，而目标组件在系统里不存在，
 * 所以 `AmHook` 在创建阶段把目标改成了容器页（原 Intent 走 `EXTRA_ORIGINAL_URI`）。
 * 如果一律"打开页面"，通知按钮就变成了"打开应用"——与原生行为（后台拉起
 * Service / 发一条广播）不一样。
 *
 * 这里按组件的真实类型分流：
 * ```
 * Service   → GuestServiceHost.start(...)          后台起服务，不打开页面
 * Receiver  → GuestReceivers.deliver(...)          主线程回调 onReceive，不打开页面
 * Activity  → 返回未处理，交给调用方正常打开页面
 * ```
 * 组件类型从 APK 清单读（`getPackageArchiveInfo` 的 services/receivers/activities），
 * 按 APK 路径缓存 —— 清单在装好后不会变。
 */
class ContainerIntentDispatcher(
    private val hostContext: Context,
    private val services: () -> GuestServiceHost?,
    private val log: (String) -> Unit = {},
) {

    enum class Kind { SERVICE, RECEIVER, ACTIVITY, UNKNOWN }

    data class Result(val kind: Kind, val handled: Boolean, val detail: String)

    /** apkPath → (类名 → 类型)，避免每次点击都解析一遍清单。 */
    private val componentKinds = HashMap<String, Map<String, Kind>>()

    fun dispatch(
        packageName: String,
        apkPath: String,
        intent: Intent,
        receivers: GuestReceivers?,
    ): Result {
        val className = intent.component?.className
            ?: intent.component?.shortClassName?.let { resolve(packageName, it) }
        if (className == null) return Result(Kind.UNKNOWN, false, "没有组件（隐式 Intent）")

        val kind = kindOf(packageName, apkPath, className)
        return when (kind) {
            Kind.SERVICE -> {
                val started = services()?.start(intent, packageName)
                Result(
                    kind = kind,
                    handled = started != null,
                    detail = if (started != null) "已后台启动服务 ${started.className}" else "服务未启动（宿主未就绪）",
                )
            }

            Kind.RECEIVER -> {
                val main = Handler(Looper.getMainLooper())
                val delivered = receivers?.deliver(intent) { runnable -> main.post(runnable) } == true
                Result(
                    kind = kind,
                    handled = delivered,
                    detail = if (delivered) "已投递给容器内接收器" else "没有匹配的接收器（可能已注销）",
                )
            }

            Kind.ACTIVITY -> Result(kind, false, "目标是 Activity，交给容器页打开")
            Kind.UNKNOWN -> Result(kind, false, "组件不在 APK 清单里（$className）")
        }
    }

    /** 组件类型（带缓存）。解析失败时按 UNKNOWN 处理，不会误判成 Service/Receiver。 */
    fun kindOf(packageName: String, apkPath: String, className: String): Kind {
        val table = componentKinds.getOrPut(apkPath) { loadComponents(apkPath) }
        return table[normalize(packageName, className)] ?: Kind.UNKNOWN
    }

    private fun loadComponents(apkPath: String): Map<String, Kind> {
        val flags = PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
            PackageManager.GET_ACTIVITIES
        val info = runCatching {
            hostContext.packageManager.getPackageArchiveInfo(apkPath, flags)
        }.getOrNull() ?: run {
            log("组件表：解析失败（${File(apkPath).name}），按未知类型处理")
            return emptyMap()
        }
        val pkg = info.packageName.orEmpty()
        val table = LinkedHashMap<String, Kind>()
        info.activities?.forEach { table[normalize(pkg, it.name)] = Kind.ACTIVITY }
        info.services?.forEach { table[normalize(pkg, it.name)] = Kind.SERVICE }
        info.receivers?.forEach { table[normalize(pkg, it.name)] = Kind.RECEIVER }
        log("组件表：${File(apkPath).name} 解析到 ${table.size} 个组件（含 activity/service/receiver）")
        return table
    }

    private fun normalize(pkg: String, name: String): String =
        if (name.startsWith(".")) pkg + name else name

    private fun resolve(pkg: String, shortName: String): String = normalize(pkg, shortName)
}
