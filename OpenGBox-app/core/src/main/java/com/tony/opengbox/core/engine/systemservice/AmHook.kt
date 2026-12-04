package com.tony.opengbox.core.engine.systemservice

import android.content.Intent
import android.os.Build
import com.tony.opengbox.core.engine.proxy.ProxyActivity
import java.lang.reflect.Method
import com.tony.opengbox.core.engine.reflect.*
import com.tony.opengbox.core.engine.systemservice.*
import com.tony.opengbox.core.engine.proxy.*
/**
 * AM/ATMS 服务代理（多 Activity 与"guest 组件不在 manifest"问题的解决点）。
 *
 * 安装位置：宿主进程里 `android.util.Singleton` 缓存的 `IActivityTaskManager`（API 29+）
 * 或 `IActivityManager`（API 26–28）实例。因为 guest 跑在本进程内，它调
 * `ActivityTaskManager.getService()` 拿到的就是被换掉的代理。
 *
 * 拦截规则见 [GuestIntentRouter]；命中后只改**参数数组**（Intent 与 callingPackage），
 * 剩余逻辑仍由真实服务执行——不重写整套 AMS 语义。
 */
class AmHook(
    private val hostPackage: String,
    private val containerPackages: () -> Set<String>,
    /** 包名 → 槽位（决定落在哪个 `:gN` 进程）；拿不到时退回 1。 */
    private val slotOf: (String) -> Int? = { null },
    /** 包名 → 默认实例号（多开时取 1 号实例）。 */
    private val instanceOf: (String) -> Int = { 1 },
    /** 包名 → 已分配的进程下标（进程独占分配表）。 */
    private val processIndexOf: (String) -> Int = { 1 },
    private val log: (String) -> Unit,
) {

    data class Result(val installed: Boolean, val target: String, val note: String)

    private var installed: Any? = null

    fun install(): Result {
        val status = HiddenApi.status
        if (!status.usable) {
            return Result(false, "-", "Unsafe 不可用：${status.note}")
        }
        log("hidden API：${status.note}")

        // API 29+ 用 ATMS；26–28 只有 AMS。两边都试，谁成功算谁。
        if (Build.VERSION.SDK_INT >= 29) {
            val r = installInto(
                holderName = "android.app.ActivityTaskManager",
                fieldName = "IActivityTaskManagerSingleton",
                ifaceName = "android.app.IActivityTaskManager",
                label = "ATMS",
            )
            if (r.installed) return r
        }
        val legacy = installInto(
            holderName = "android.app.ActivityManager",
            fieldName = "IActivityManagerSingleton",
            ifaceName = "android.app.IActivityManager",
            label = "AMS",
        )
        if (legacy.installed) return legacy

        return Result(false, "-", "未找到可代理的 AM 单例（hidden API 受限或字段改名）")
    }

    private fun installInto(
        holderName: String,
        fieldName: String,
        ifaceName: String,
        label: String,
    ): Result {
        val holder = HiddenApi.forName(holderName)
            ?: return Result(false, label, "找不到 $holderName")
        val singleton = HiddenApi.getStaticObject(holder, fieldName)
            ?: return Result(false, label, "找不到 $holderName.$fieldName")

        val real = HiddenApi.getInstanceObject(singleton, "mInstance") ?: runCatching {
            singleton.javaClass.getMethod("get").invoke(singleton)
        }.getOrNull() ?: return Result(false, label, "$fieldName.mInstance 为空")

        val proxy = FrameworkProxy.create(ifaceName, real, label, log) { method, args ->
            intercept(method, args, label)
        } ?: return Result(false, label, "代理创建失败：$ifaceName")

        val ok = HiddenApi.setInstanceObject(singleton, "mInstance", proxy)
        if (ok) {
            installed = proxy
            log("$label 已接管（${real.javaClass.name}）")
            return Result(true, label, "ok")
        }
        return Result(false, label, "写入 mInstance 失败")
    }

    /** @return 非 null 表示由我们直接给出返回值；null 表示按改后的参数继续转发。 */
    private fun intercept(method: Method, args: Array<Any?>, label: String): Any? {
        if (!method.name.startsWith("startActivity")) return null
        val intentIdx = args.indexOfFirst { it is Intent }
        if (intentIdx < 0) return null
        val original = args[intentIdx] as? Intent ?: return null

        val containers = containerPackages()
        val callingIdx = args.indexOfFirst { it is String && it in containers }
        val spec = IntentSpec(
            componentPackage = original.component?.packageName,
            componentClass = original.component?.className,
            action = original.action,
            callingPackage = callingIdx.takeIf { it >= 0 }?.let { args[it] as? String },
        )

        when (val route = GuestIntentRouter.route(spec, containers, hostPackage)) {
            IntentRoute.PassThrough -> {
                log(". 放行: comp= " +
                    "action= pkg= caller=")
                // 仍需把"guest 自称的 callingPackage"改成宿主包名，否则 AMS 会拒绝
                if (callingIdx >= 0) args[callingIdx] = hostPackage
                return null
            }

            is IntentRoute.Guest -> {
                val proxyIntent = buildProxyIntent(route, original)
                if (proxyIntent == null) {
                    log("$label.${method.name} 改写失败（无法序列化原始 Intent），放行")
                    return null
                }
                args[intentIdx] = proxyIntent
                if (callingIdx >= 0) args[callingIdx] = hostPackage
                log(
                    "$label.${method.name} 容器跳转：${route.guestPackage}/${route.componentClass ?: "(默认)"} " +
                        "→ ProxyActivity",
                )
                return null
            }
        }
    }

    private fun buildProxyIntent(route: IntentRoute.Guest, original: Intent): Intent? {
        val encoded = runCatching {
            original.toUri(Intent.URI_INTENT_SCHEME)
        }.getOrNull()

        // 目标应用所在实例 → 对应的独立进程入口页（进程独占分配表优先）
        val instance = instanceOf(route.guestPackage)
        val index = processIndexOf(route.guestPackage)
        val page = com.tony.opengbox.core.engine.proxy.SlotProcesses
            .componentForIndex(hostPackage, index)

        return Intent().apply {
            component = page
            putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_PACKAGE, route.guestPackage)
            putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_COMPONENT, route.componentClass)
            putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_ORIGINAL_URI, encoded)
            putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_SLOT, index)
            putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_INSTANCE, instance)
            // 保持调用方期望的任务/清除行为，但不要 NEW_TASK：同任务才有正确的返回栈
            addFlags(original.flags and (Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }
}
