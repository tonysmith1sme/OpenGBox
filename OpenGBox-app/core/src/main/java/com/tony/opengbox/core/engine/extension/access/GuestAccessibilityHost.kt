package com.tony.opengbox.core.engine.extension.access

import com.tony.opengbox.core.engine.client.GuestApkFiles
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.client.GuestAppInstance
import com.tony.opengbox.core.engine.client.GuestAppRuntime
import org.json.JSONObject
import java.util.Collections
import com.tony.opengbox.core.engine.client.*
import com.tony.opengbox.core.engine.server.virtualservice.*
import com.tony.opengbox.core.engine.logger.Logger

/**
 * 在容器进程里**代跑** guest 的 `AccessibilityService`。
 *
 * 与 [com.tony.opengbox.core.engine.server.virtualservice.GuestServiceHost] 的思路一致：容器自己 `new` 出服务实例、
 * 自己驱动生命周期，只是把"事件来源"接到宿主真实的 `AccessibilityBridgeService` 上。
 *
 * 能力边界（必须清楚）：
 * - ✅ `onAccessibilityEvent(event)`：事件是真的，来自系统；
 * - ✅ `getServiceInfo()`：我们从 guest 的 XML 配置里读出来再还给它；
 * - ⚠️ `getRootInActiveWindow()` / `findAccessibilityNodeInfosByViewId()` 等节点查询：
 *   依赖系统侧的 `IAccessibilityServiceConnection`，代跑实例没有 → 返回 null；
 * - ⚠️ `performGlobalAction()` / `performAction()`：同上 → 返回 false。
 *
 * 也就是说：**监听类**（读屏提示、输入法增强、事件统计）能工作；
 * **操作类**（自动点击、节点遍历）在代跑模式下不可用 —— 这是系统架构决定的，不是"没做完"。
 */
class GuestAccessibilityHost(
    private val context: Context,
    private val log: (String) -> Unit = {},
) {

    private class Running(
        val entry: AccessibilityRegistry.Entry,
        val instance: GuestAppInstance,
        val service: AccessibilityService,
        val config: AccessibilityConfig,
    )

    private val main = Handler(Looper.getMainLooper())
    private val running = Collections.synchronizedMap(HashMap<String, Running>())

    fun isRunning(key: String): Boolean = running.containsKey(key)

    fun runningKeys(): Set<String> = running.keys.toSet()

    /** 启动一个 guest 无障碍服务（宿主无障碍服务已启用时才有效）。 */
    fun start(entry: AccessibilityRegistry.Entry, config: AccessibilityConfig): Boolean {
        running[entry.key]?.let { return true }
        return runCatching {
            val engine = ContainerEngine.get(context)
            val instance = GuestAppRuntime.get(entry.app, context, log)

            val clazz = instance.loader.loadClass(entry.className)
            require(AccessibilityService::class.java.isAssignableFrom(clazz)) {
                "${entry.className} 不是 AccessibilityService"
            }
            val service = clazz.getDeclaredConstructor().newInstance() as AccessibilityService

            val info = findServiceInfo(entry) ?: ServiceInfo().apply {
                packageName = entry.app.packageName
                name = entry.className
            }
            info.applicationInfo?.let { instance.fillApplicationInfo(it) }
            attach(service, instance, info)
            // 系统侧会调 onServiceConnected；代跑模式下我们自己调
            runCatching {
                AccessibilityService::class.java
                    .getDeclaredMethod("onServiceConnected")
                    .apply { isAccessible = true }
                    .invoke(service)
            }

            running[entry.key] = Running(entry, instance, service, config)
            log("a11y guest 服务已启动：${entry.className}")
            true
        }.getOrElse { t ->
            log("a11y guest 服务启动失败 ${entry.className}：${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    fun stop(key: String) {
        val r = running.remove(key) ?: return
        runCatching { r.service.onInterrupt() }
        runCatching { r.service.onUnbind(android.content.Intent()) }
        runCatching { r.service.onDestroy() }
        log("a11y guest 服务已停止：${r.entry.className}")
    }

    fun stopAll() {
        running.keys.toList().forEach { stop(it) }
    }

    /** 宿主收到事件后调用：按每个 guest 自己的配置过滤再投递。 */
    fun dispatch(event: AccessibilityEvent) {
        if (running.isEmpty()) return
        val snapshot = running.values.toList()
        snapshot.forEach { r ->
            if (!AccessibilityFilter.accepts(r.config, event.eventType, event.packageName?.toString())) {
                return@forEach
            }
            main.post {
                runCatching {
                    val copy = AccessibilityEvent.obtain(event)
                    r.service.onAccessibilityEvent(copy)
                    copy.recycle()
                }.onFailure {
                    log("a11y 投递失败 ${r.entry.className}：${it.javaClass.simpleName}")
                }
            }
        }
    }

    // ---------------------------------------------------------------- 内部

    private fun attach(service: AccessibilityService, instance: GuestAppInstance, info: ServiceInfo) {
        val method = AccessibilityService::class.java.declaredMethods
            .filter { it.name == "attach" }
            .maxByOrNull { it.parameterTypes.size }
            ?: error("找不到 AccessibilityService.attach")

        val args = method.parameterTypes.map { type ->
            when {
                type == Context::class.java -> instance.context
                type.name.endsWith("ActivityThread") -> com.tony.opengbox.core.engine.client.ActivityThreadCompat.current()
                type == String::class.java -> info.name
                type == IBinder::class.java -> null
                type == android.app.Application::class.java -> instance.application
                type == ServiceInfo::class.java -> info
                else -> null
            }
        }.toTypedArray()

        method.isAccessible = true
        try {
            method.invoke(service, *args)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw (e.targetException ?: e)
        }
    }

    private fun findServiceInfo(entry: AccessibilityRegistry.Entry): ServiceInfo? = runCatching {
        GuestApkFiles.packageInfo(context.packageManager, entry.app, android.content.pm.PackageManager.GET_SERVICES)
            ?.services?.firstOrNull { it.name == entry.className }
    }.getOrNull()
}

/**
 * 宿主无障碍事件 → guest 服务的路由（进程内单例）。
 *
 * 由 [AccessibilityBridgeService] 在 `onAccessibilityEvent` 里调用。
 */
object AccessibilityRouter {

    @Volatile
    private var host: GuestAccessibilityHost? = null

    @Volatile
    private var store: AccessibilitySettingsStore? = null

    fun ensure(context: Context): GuestAccessibilityHost {
        host?.let {
            if (store == null) store = AccessibilitySettingsStore(context)
            return it
        }
        synchronized(this) {
            host?.let { return it }
            val created = GuestAccessibilityHost(context.applicationContext) {
                Logger.i("a11y: $it")
            }
            store = AccessibilitySettingsStore(context.applicationContext)
            host = created
            // 启动时把用户已勾选的服务拉起来
            runCatching { startEnabled(context.applicationContext, created) }
            return created
        }
    }

    fun dispatch(event: AccessibilityEvent) {
        host?.dispatch(event)
    }

    fun startEnabled(context: Context, host: GuestAccessibilityHost = ensure(context)) {
        val engine = ContainerEngine.get(context)
        val enabled = store?.enabledKeys() ?: return
        if (enabled.isEmpty()) return
        val registry = AccessibilityRegistry(context)
        engine.apps().forEach { app ->
            registry.scan(app).forEach { entry ->
                if (entry.key in enabled) {
                    host.start(entry, store?.configOf(entry.key) ?: AccessibilityConfig())
                }
            }
        }
    }

    fun refresh(context: Context) {
        val h = ensure(context)
        h.stopAll()
        startEnabled(context, h)
    }
}

/** 每个 guest 无障碍服务的启用状态与配置（XML 里读不到时用默认值）。 */
class AccessibilitySettingsStore(context: Context) {

    private val sp = context.getSharedPreferences("opengbox_accessibility", Context.MODE_PRIVATE)

    fun enabledKeys(): Set<String> =
        sp.getStringSet(KEY_ENABLED, emptySet())?.toSet().orEmpty()

    fun isEnabled(key: String): Boolean = key in enabledKeys()

    fun setEnabled(key: String, enabled: Boolean) {
        val current = enabledKeys().toMutableSet()
        if (enabled) current += key else current -= key
        sp.edit().putStringSet(KEY_ENABLED, current).apply()
    }

    fun configOf(key: String): AccessibilityConfig {
        val raw = sp.getString(KEY_CONFIG_PREFIX + key, null) ?: return AccessibilityConfig()
        return runCatching {
            val o = JSONObject(raw)
            AccessibilityConfig(
                eventTypes = o.optInt("eventTypes", 0),
                feedbackType = o.optInt("feedbackType", 0),
                flags = o.optInt("flags", 0),
                packageNames = o.optJSONArray("packageNames")?.let { arr ->
                    (0 until arr.length()).map { arr.optString(it) }
                }.orEmpty(),
                notificationTimeout = o.optLong("notificationTimeout", 0L),
            )
        }.getOrElse { AccessibilityConfig() }
    }

    fun saveConfig(key: String, config: AccessibilityConfig) {
        val json = JSONObject().apply {
            put("eventTypes", config.eventTypes)
            put("feedbackType", config.feedbackType)
            put("flags", config.flags)
            put("packageNames", org.json.JSONArray().apply { config.packageNames.forEach { put(it) } })
            put("notificationTimeout", config.notificationTimeout)
        }
        sp.edit().putString(KEY_CONFIG_PREFIX + key, json.toString()).apply()
    }

    private companion object {
        const val KEY_ENABLED = "enabled_keys"
        const val KEY_CONFIG_PREFIX = "config:"
    }
}
