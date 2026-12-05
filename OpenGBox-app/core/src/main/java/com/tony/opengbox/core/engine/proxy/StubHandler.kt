package com.tony.opengbox.core.engine.proxy

import android.app.Activity
import android.app.Service
import android.content.ContentProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.os.IBinder
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.logger.Logger

/**
 * 组件桩 → 容器 的实接线（[StubDispatch.Handler] 的实现）。
 *
 * 背景：`ComponentProxyStubs` 声明了 1200 个桩（8 个 Activity 族 × 100、3 个 Service 族、
 * 1 个 Provider 族），它们在系统眼里是"真实存在的组件"，这是 guest 组件能被系统接受的前提。
 * 但桩本身**不知道该接管谁**——必须由容器在运行时告诉它。
 *
 * 约定（GBox `com.vlite.sdk.proxy.ComponentProxyStubs` 同思路）：
 * ```
 * Intent.putExtra(EXTRA_GUEST_COMPONENT, "com.example/.FakeService")
 * ```
 * 桩被系统拉起后，这里解析出 guest 组件，交给 [com.tony.opengbox.core.engine.server.virtualservice.GuestServiceHost]
 * 在容器里跑真正的实现。
 *
 * 现状：
 * - **Activity 桩**：不接管（页面统一由 [ProxyActivity] 承载，桩只做"占位 + 立即结束"，
 *   避免留下空壳任务）。返回 false 让 [StubDispatch] 结束它。
 * - **Service 桩**：接管 start/bind/stop，落到容器里的 guest Service。
 * - **Provider 桩**：不接管（容器内的 provider 走 `GuestProviderRegistry` + AMS 应答）。
 */
class StubHandler(
    private val engine: ContainerEngine,
    private val hostContext: Context,
) : StubDispatch.Handler {

    override fun onActivityCreated(activity: Activity, intent: Intent?): Boolean {
        val target = intent?.getStringExtra(EXTRA_GUEST_COMPONENT)
        Logger.i(
            "桩 Activity ${activity.javaClass.simpleName}：" +
                if (target.isNullOrBlank()) "无 guest 目标（结束）" else "目标 $target（页面统一走 ProxyActivity）",
        )
        return false
    }

    override fun onActivityNewIntent(activity: Activity, intent: Intent?) = Unit

    override fun onServiceStart(service: Service, intent: Intent?) {
        val cn = resolve(intent) ?: return
        val started = engine.services.start(guestIntent(cn, intent), cn.packageName)
        Logger.i("桩 Service start → 容器：${cn.flattenToShortString()} ok=${started != null}")
    }

    override fun onServiceBind(service: Service, intent: Intent?): IBinder? {
        val cn = resolve(intent) ?: return null
        val binder = runCatching { engine.services.bindAndGet(guestIntent(cn, intent), cn.packageName) }
            .getOrNull()
        Logger.i("桩 Service bind → 容器：${cn.flattenToShortString()} binder=${binder != null}")
        return binder
    }

    override fun onProviderCreate(provider: ContentProvider): Boolean {
        Logger.i("桩 Provider ${provider.javaClass.simpleName}：容器内 provider 走 GuestProviderRegistry，桩不接管")
        return false
    }

    override fun onProviderQuery(uri: android.net.Uri): Cursor? = null

    private fun resolve(intent: Intent?): ComponentName? {
        val raw = intent?.getStringExtra(EXTRA_GUEST_COMPONENT)?.takeIf { it.isNotBlank() } ?: return null
        return ComponentName.unflattenFromString(raw)
            ?: runCatching { ComponentName(hostContext.packageName, raw) }.getOrNull()
    }

    /** 把桩收到的 Intent 换成"面向 guest 组件"的 Intent（保留 action / extras）。 */
    private fun guestIntent(cn: ComponentName, original: Intent?): Intent =
        Intent(original ?: Intent()).apply {
            component = cn
            removeExtra(EXTRA_GUEST_COMPONENT)
        }

    companion object {
        /** 桩 Intent 里携带的 guest 组件（`pkg/cls`）。 */
        const val EXTRA_GUEST_COMPONENT = "opengbox.extra.guest_component"
    }
}
