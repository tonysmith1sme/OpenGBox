package com.tony.opengbox.core

import android.content.Context
import androidx.annotation.MainThread
import com.tony.opengbox.core.gms.GmsEnvironment
import com.tony.opengbox.core.integrity.IntegrityManager
import com.tony.opengbox.core.installer.ApkInspector
import com.tony.opengbox.core.installer.AppInstaller
import com.tony.opengbox.core.model.GmsStatus
import com.tony.opengbox.core.model.InstalledApp
import com.tony.opengbox.core.runtime.ContainerRuntime
import com.tony.opengbox.core.storage.AppRegistry
import com.tony.opengbox.core.storage.AppSettings
import com.tony.opengbox.core.storage.ContainerPaths

/**
 * 容器引擎门面：UI 层只跟它打交道。
 *
 * 所有路径都在应用私有目录下（`files/container/users/<id>/…`），不需要任何存储权限。
 */
class ContainerEngine private constructor(context: Context) {

    private val appContext = context.applicationContext

    val paths = ContainerPaths(appContext)
    val settings = AppSettings(appContext)
    val registry = AppRegistry(paths.registryFile(settings.currentUserId))
    val inspector = ApkInspector(appContext)
    val installer = AppInstaller(appContext, paths, registry, inspector)
    val runtime = ContainerRuntime(appContext)
    val gms = GmsEnvironment(appContext)
    val integrity = IntegrityManager(appContext)
    val presets by lazy {
        com.tony.opengbox.core.preset.PresetManager(appContext, installer, registry)
    }
    val accounts by lazy { com.tony.opengbox.core.account.AccountBridge(appContext) }
    private val hostScanner = com.tony.opengbox.core.installer.HostAppScanner(appContext)
    private val profileStore by lazy {
        com.tony.opengbox.core.storage.DeviceProfileStore(
            java.io.File(paths.userDir(settings.currentUserId), "profile.json")
        )
    }
    private val gmsProfileStore by lazy {
        com.tony.opengbox.core.gmscompat.GmsProfileStore(
            java.io.File(paths.userDir(settings.currentUserId), "gms-profile.json")
        )
    }

    /** GMS 应答策略（版本号 / FLAG_SYSTEM / 模块）。 */
    fun gmsProfile(): com.tony.opengbox.core.model.GmsProfile = gmsProfileStore.load()

    fun saveGmsProfile(profile: com.tony.opengbox.core.model.GmsProfile) = gmsProfileStore.save(profile)

    /** 供 guest 的 PackageManager 应答层使用的快照。 */
    fun gmsPackageState(): com.tony.opengbox.core.gmscompat.GmsPackageState =
        com.tony.opengbox.core.gmscompat.GmsPackageState(
            containerApps = registry.list(),
            profile = gmsProfile(),
        )

    /** 当前容器的设备信息模板（默认 = 本机真实值）。 */
    fun deviceProfile(): com.tony.opengbox.core.model.DeviceProfile = profileStore.load()

    fun saveDeviceProfile(profile: com.tony.opengbox.core.model.DeviceProfile) = profileStore.save(profile)

    fun apps(): List<InstalledApp> =
        registry.list().sortedBy { it.label.lowercase() }

    /** 宿主已安装、但还没进容器库的应用（"可克隆"列表）。 */
    fun importableHostApps(): List<com.tony.opengbox.core.installer.HostApp> {
        val installed = registry.list().map { it.packageName }.toSet()
        return hostScanner.scan(excludePackages = installed)
    }

    fun gmsStatus(): GmsStatus = gms.detect()

    // ---------------------------------------------------------------- 框架 Hook

    @Volatile
    private var amHookResult: com.tony.opengbox.core.hook.AmHook.Result? = null

    @Volatile
    private var accountInjectResult: com.tony.opengbox.core.account.AccountServiceInjector.Result? = null

    /**
     * 安装框架 Hook（幂等）。
     *
     * 1. **AM/ATMS 代理**：guest `Activity.startActivity()` 能被接管的**唯一**挂点
     *    （那条路径走 `Instrumentation.execStartActivity`，隐藏 API，不可覆写）；
     * 2. **账号服务注入**：把 `account` 服务换成 [com.tony.opengbox.core.hook.BinderTap]，
     *    让 guest 的 `AccountManager.getAccountsByType("com.google")` 能看到账号。
     */
    @Synchronized
    fun installFrameworkHooks(): com.tony.opengbox.core.hook.AmHook.Result {
        amHookResult?.let { return it }
        val hook = com.tony.opengbox.core.hook.AmHook(
            hostPackage = appContext.packageName,
            containerPackages = { runCatching { registry.list().map { it.packageName }.toSet() }.getOrDefault(emptySet()) },
            log = { android.util.Log.i("OpenGBoxTrace", "hook: $it") },
        )
        val result = hook.install()
        android.util.Log.i(
            "OpenGBoxTrace",
            "framework hook installed=${result.installed} target=${result.target} note=${result.note}",
        )
        amHookResult = result

        accountInjectResult = runCatching {
            com.tony.opengbox.core.account.AccountServiceInjector(
                accountsProvider = {
                    accounts.accounts().map { android.accounts.Account(it.name, it.type) }
                },
                log = { android.util.Log.i("OpenGBoxTrace", "hook: $it") },
            ).install()
        }.getOrElse {
            com.tony.opengbox.core.account.AccountServiceInjector.Result(
                installed = false,
                note = "${it.javaClass.simpleName}: ${it.message}",
            )
        }
        android.util.Log.i("OpenGBoxTrace", "account inject: $accountInjectResult")
        return result
    }

    fun frameworkHookStatus(): com.tony.opengbox.core.hook.AmHook.Result? = amHookResult

    fun accountHookStatus(): com.tony.opengbox.core.account.AccountServiceInjector.Result? = accountInjectResult

    /** 容器占用空间（APK + 图标）。 */
    fun usedBytes(): Long = runCatching {
        paths.appsDir(settings.currentUserId).walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }.getOrDefault(0L)

    @MainThread
    companion object {
        @Volatile
        private var instance: ContainerEngine? = null

        fun get(context: Context): ContainerEngine =
            instance ?: synchronized(this) {
                instance ?: ContainerEngine(context).also { instance = it }
            }
    }
}
