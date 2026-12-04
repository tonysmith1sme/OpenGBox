package com.tony.opengbox.core.engine.context

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Resources
import android.os.Build
import android.view.LayoutInflater
import androidx.annotation.RequiresApi
import com.tony.opengbox.core.engine.gms.proxy.IntegrityBindInterceptor
import com.tony.opengbox.core.engine.servicehook.ServiceRoute
import java.io.File
import java.util.concurrent.Executor
import com.tony.opengbox.core.engine.client.*
import com.tony.opengbox.core.engine.server.virtualservice.*
import com.tony.opengbox.core.engine.client.*
import com.tony.opengbox.core.engine.proxy.*
import com.tony.opengbox.core.engine.proxy.*
import com.tony.opengbox.core.engine.servicehook.*
import com.tony.opengbox.core.engine.trace.*

/**
 * 给 guest Activity 用的 Context（M2 + M3 的 Java 层）。
 *
 * 覆盖的能力：
 * - 包名 / 类加载器 / 资源 → guest；
 * - 私有目录 → 容器内 `users/<id>/data/<pkg>/`（[GuestStorage]）；
 * - `bindService` → 完整性服务拦截（[IntegrityBindInterceptor]）；
 * - `startActivity` → 目标仍是 guest 包时，转到 [ProxyActivity] 再跑一个容器页；
 * - 其余（getSystemService、sendBroadcast、权限）先透传宿主，M4 用 Hook 接管。
 *
 * 已知限制：`Activity.startActivity()` 走 `Instrumentation.execStartActivity`（隐藏 API，SDK 不可覆写），
 * 因此 guest Activity 内部直接 startActivity 仍会打到系统 AMS；需要 M4 的框架级 Hook 才能完全接管。
 */
class GuestContext(
    hostContext: Context,
    private val guestPackage: String,
    /** 多开实例号（1 = 原实例）。决定同包名服务落到哪个实例、以及数据目录。 */
    private val instanceId: Int = 1,
    private val guestClassLoader: ClassLoader,
    private val guestResources: Resources,
    private val storage: GuestStorage? = null,
    private val integrityInterceptor: IntegrityBindInterceptor? = null,
    private val packageManagerOverride: PackageManager? = null,
    private val traceSink: com.tony.opengbox.core.engine.trace.TraceSink? = null,
    /** 容器库里的包名集合（用于判断一次 bind 是本进程还是跨进程）。 */
    private val containerPackages: () -> Set<String> = { emptySet() },
    private val onLog: (String) -> Unit = {},
) : ContextWrapper(hostContext) {

    private val guestInflater: LayoutInflater by lazy {
        LayoutInflater.from(baseContext).cloneInContext(this)
    }

    /** 容器内的 Service 宿主（由 [GuestActivityHost] 在启动时挂上）。 */
    var serviceHost: GuestServiceHost? = null

    // 实验：Android 12+ 的 Toast 直接 addWindow，系统用 getPackageName 判断
    // “调用方是否前台”，返回 guest 包名必然判定为后台 -> 拒绝加窗口 -> 杀宿主 UI 线程。
    override fun getPackageName(): String = baseContext.packageName

    // Toast / NotificationManager 会拿它做 caller 校验（checkCallerIsSameApp）：
    // 返回 guest 包名必然与我们的 uid 不匹配 → RemoteException → guest onCreate 中断、UI 建不出来。
    // 返回宿主包名（uid 真正对应的包）即可通过校验。
    override fun getOpPackageName(): String = baseContext.packageName

    override fun getClassLoader(): ClassLoader = guestClassLoader

    override fun getResources(): Resources = guestResources

    override fun getAssets(): AssetManager = guestResources.assets

    override fun getApplicationContext(): Context = this

    override fun getPackageManager(): PackageManager = packageManagerOverride ?: baseContext.packageManager

    // ---- M3：私有目录隔离 ----

    override fun getFilesDir(): File = storage?.ensure()?.files ?: super.getFilesDir()

    override fun getCacheDir(): File = storage?.ensure()?.cache ?: super.getCacheDir()

    override fun getDir(name: String, mode: Int): File = storage?.dir(name) ?: super.getDir(name, mode)

    override fun getDatabasePath(name: String): File =
        storage?.database(name) ?: super.getDatabasePath(name)

    override fun getExternalFilesDir(type: String?): File? =
        storage?.ensure()?.let { File(it.external, type ?: "") } ?: super.getExternalFilesDir(type)

    // ---- T2.5：完整性服务拦截 ----

    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
        if (integrityInterceptor?.intercept(service, conn, this, guestPackage, flags) == true) return true
        when (routeOf(service)) {
            ServiceRoute.Kind.SAME_PROCESS ->
                if (serviceHost?.bind(service, conn, guestPackage, instanceId) == true) return true

            ServiceRoute.Kind.CROSS_PROCESS -> {
                val target = service.component?.packageName ?: service.`package`
                if (target != null) {
                    onLog("bindService 跨进程：$target/${service.component?.className}")
                    crossProc().bind(service, conn, guestPackage, target)
                    return true
                }
            }

            ServiceRoute.Kind.SYSTEM -> Unit
        }
        return super.bindService(service, trace(conn, service), flags)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun bindService(
        service: Intent,
        flags: Int,
        executor: Executor,
        conn: ServiceConnection,
    ): Boolean {
        if (integrityInterceptor?.intercept(service, conn, this, guestPackage, flags) == true) return true
        when (routeOf(service)) {
            ServiceRoute.Kind.SAME_PROCESS ->
                if (serviceHost?.bind(service, conn, guestPackage, instanceId) == true) return true

            ServiceRoute.Kind.CROSS_PROCESS -> {
                val target = service.component?.packageName ?: service.`package`
                if (target != null) {
                    crossProc().bind(service, conn, guestPackage, target)
                    return true
                }
            }

            ServiceRoute.Kind.SYSTEM -> Unit
        }
        return super.bindService(service, flags, executor, trace(conn, service))
    }

    private fun routeOf(service: Intent): ServiceRoute.Kind {
        val target = service.component?.packageName ?: service.`package`
        return ServiceRoute.decide(target, guestPackage, containerPackages())
    }

    private fun crossProc(): com.tony.opengbox.core.engine.servicehook.CrossProcClient =
        com.tony.opengbox.core.engine.servicehook.CrossProcClient.of(baseContext) { onLog(it) }

    // ---- M3.6：容器内 Service 启动/停止 ----

    override fun startService(service: Intent): ComponentName? {
        val target = service.component?.packageName ?: service.`package`
        if (ServiceRoute.decide(target, guestPackage, containerPackages()) == ServiceRoute.Kind.CROSS_PROCESS) {
            target?.let {
                onLog("startService 跨进程：$it/${service.component?.className}")
                crossProc().start(service, guestPackage, it)
                return ComponentName(it, service.component?.className ?: "")
            }
        }
        serviceHost?.start(service, guestPackage, instanceId)?.let {
            onLog("startService → 容器内：${it.flattenToShortString()}")
            return it
        }
        return super.startService(service)
    }

    override fun stopService(service: Intent): Boolean {
        if (serviceHost?.stop(service) == true) return true
        return super.stopService(service)
    }

    private fun trace(conn: ServiceConnection, intent: Intent): ServiceConnection {
        val sink = traceSink ?: return conn
        val tag = intent.action ?: intent.component?.className ?: "bindService"
        onLog("trace: $tag")
        return com.tony.opengbox.core.engine.trace.TracingConnection(conn, tag, sink)
    }

    override fun unbindService(conn: ServiceConnection) {
        integrityInterceptor?.unbind(conn)
        if (serviceHost?.unbind(conn) == true) return
        runCatching { super.unbindService(conn) }
    }

    // ---- M2 续：Activity 跳转（Context 路径）----

    override fun startActivity(intent: Intent) {
        startActivity(intent, null)
    }

    override fun startActivity(intent: Intent, options: android.os.Bundle?) {
        val target = intent.component
        if (target != null && target.packageName == guestPackage) {
            // guest 内部页面：再开一个代理页承载
            val proxy = Intent().apply {
                setClassName(baseContext, ProxyActivity::class.java.name)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(ProxyActivity.EXTRA_PACKAGE, guestPackage)
                putExtra(ProxyActivity.EXTRA_COMPONENT, target.flattenToString())
            }
            onLog("startActivity → 容器代理：${target.flattenToShortString()}")
            runCatching { baseContext.startActivity(proxy) }
                .onFailure { onLog("启动代理失败：${it.javaClass.simpleName}") }
            return
        }

        // 目标在容器外：交给宿主
        runCatching {
            baseContext.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
        }.onFailure {
            if (it is ActivityNotFoundException) onLog("容器外没有可处理的应用：${intent.action}")
        }
    }

    /** guest 的 LayoutInflater 必须绑定 guest Resources，否则布局里的自定义 View 找不到。 */
    fun inflater(): LayoutInflater = guestInflater
}
