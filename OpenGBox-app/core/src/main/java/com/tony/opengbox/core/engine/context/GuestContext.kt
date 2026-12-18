package com.tony.opengbox.core.engine.context

import com.tony.opengbox.core.engine.client.GuestApkFiles
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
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
    /**
     * 位置 / 运营商 / 设备标识伪造配置。
     *
     * 默认全开：容器里不该泄露宿主真实位置，且无 SIM 设备上 telephony 全是空值，
     * 应用会把它当成异常环境。
     */
    private val spoof: com.tony.opengbox.core.engine.spoof.SpoofConfig =
        com.tony.opengbox.core.engine.spoof.SpoofConfig.DEFAULT,
    private val onLog: (String) -> Unit = {},
    private val alarmOwner: com.tony.opengbox.core.engine.model.InstalledApp? = null,
) : ContextWrapper(hostContext) {
    private val alarms by lazy {
        val system = baseContext.getSystemService(android.app.AlarmManager::class.java)
        if (system == null || alarmOwner == null) system else try {
            com.tony.opengbox.core.engine.systemservice.GuestAlarmManager.create(baseContext, system, alarmOwner)
        } catch (failure: Exception) {
            onLog("Alarm manager unavailable: ${failure.javaClass.simpleName}")
            null
        }
    }

    /**
     * 只替换 Resources 的轻量 Context。
     *
     * `createConfigurationContext` 的语义就是"同一份资产、换一份 Configuration"，
     * 所以在资产仍是 guest 的前提下，只需要把 Resources 与 Theme 指过去。
     */
    private class ResourceOverrideContext(
        base: Context,
        private val res: Resources,
    ) : ContextWrapper(base) {
        private val overriddenTheme: Resources.Theme by lazy {
            res.newTheme().also { theme ->
                runCatching { theme.setTo(base.theme) }
            }
        }

        override fun getResources(): Resources = res

        override fun getAssets(): AssetManager = res.assets

        override fun getTheme(): Resources.Theme = overriddenTheme
    }

    private val guestInflater: LayoutInflater by lazy {
        LayoutInflater.from(baseContext).cloneInContext(this)
    }

    /** window 服务请求计数（诊断日志限流）。 */
    private var windowProbe = 0

    /** 容器内的 Service 宿主（由 [GuestActivityHost] 在启动时挂上）。 */
    var serviceHost: GuestServiceHost? = null

    override fun getPackageName(): String = guestPackage

    // Toast / NotificationManager 会拿它做 caller 校验（checkCallerIsSameApp）：
    // 返回 guest 包名必然与我们的 uid 不匹配 → RemoteException → guest onCreate 中断、UI 建不出来。
    // 返回宿主包名（uid 真正对应的包）即可通过校验。
    override fun getOpPackageName(): String = baseContext.packageName

    override fun getClassLoader(): ClassLoader = guestClassLoader

    override fun getResources(): Resources = guestResources
    override fun getAssets(): AssetManager = guestResources.assets

    @Volatile private var pinnedTags: String = ""
    private var previouslyPinned = false

    /** Change only this application's Resources. Other guests and the host may
     * share the process, so changing the JVM default would affect them too. */
    internal fun applyLanguage(override: String, profile: String) {
        val tags = override.ifBlank { profile }
        pinnedTags = tags
        if (tags.isNotBlank()) {
            DeviceEnvInjector.applyLocale(guestResources, tags)
        } else if (previouslyPinned) {
            DeviceEnvInjector.applyLocale(guestResources, baseContext.resources.configuration.locales.toLanguageTags())
        }
        previouslyPinned = tags.isNotBlank()
    }

    @Suppress("DEPRECATION")
    internal fun applyGuestConfiguration(incoming: Configuration): Configuration {
        val adjusted = Configuration(incoming)
        val tags = pinnedTags
        if (tags.isNotBlank()) {
            runCatching { com.tony.opengbox.core.storage.GuestLocaleStore.normalize(tags) }.getOrNull()
                ?.let { adjusted.setLocales(android.os.LocaleList.forLanguageTags(it)) }
        }
        guestResources.updateConfiguration(adjusted, guestResources.displayMetrics)
        return adjusted
    }

    // Views query this on every construction. Parsing the APK here per call can
    // stall a large layout for minutes. Keep the snapshot with this loaded app,
    // like ContextImpl, and leave explicit PackageManager queries uncached.
    private val loadedApplicationInfo by lazy {
        val source = packageManager.getApplicationInfo(guestPackage, PackageManager.GET_META_DATA)
        android.content.pm.ApplicationInfo(source).apply {
            metaData = source.metaData?.let { android.os.Bundle(it) }
            storage?.let { dataDir = it.base.absolutePath }
        }
    }

    override fun getApplicationInfo(): android.content.pm.ApplicationInfo = loadedApplicationInfo

    override fun getPackageCodePath(): String = applicationInfo.sourceDir

    override fun getPackageResourcePath(): String = applicationInfo.publicSourceDir

    override fun createPackageContext(packageName: String, flags: Int): Context {
        // The host PMS cannot create a Context for a package installed only in
        // the container. Self lookup must preserve the guest resource/code view.
        if (packageName == guestPackage) return this
        return super.createPackageContext(packageName, flags)
    }

    /**
     * Activity / AppCompat 在 `applyOverrideConfiguration`、`createConfigurationContext`
     * 这类调用里会"基于当前 Context 派生一个新 Context"。
     *
     * 不覆写的话，这一路会转发到宿主 `ContextImpl`，用**宿主的 AssetManager**
     * 新建 Resources —— guest 的 Activity 于是拿到一张没有 guest 资源的表。
     * 现象极具迷惑性：AssetManager 探针能读到 guest 资源，但 AppCompat 的
     * `ResourceManagerInternal.createDrawableIfNeeded` 取 `R.drawable.abc_vector_test`
     * 会抛 `Resources$NotFoundException`（栈里只有库代码，看不出是资源表换了）。
     */
    override fun createConfigurationContext(overrideConfiguration: Configuration): Context {
        val cfg = Configuration(guestResources.configuration)
        cfg.updateFrom(overrideConfiguration)
        val res = Resources(guestResources.assets, guestResources.displayMetrics, cfg)
        return ResourceOverrideContext(this, res)
    }

    /** 同上，密度/尺寸维度也要留在 guest 资源表上。 */
    override fun createDisplayContext(display: Display): Context {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display.getMetrics(metrics)
        val cfg = Configuration(guestResources.configuration)
        val res = Resources(guestResources.assets, metrics, cfg)
        return ResourceOverrideContext(this, res)
    }

    override fun getApplicationContext(): Context = guestApplication ?: this

    /**
     * guest 自己的 Application 实例（`attach` 到本 Context 上）。
     *
     * 为什么必须暴露它：不少应用（典型是 Play Store）在 `Application.onCreate` 里做
     * `DispatchingAndroidInjector` 之类的检查，要求"组件持有者"是自己 Application 的实例。
     * 以前这里返回 GuestContext，guest 拿到的是宿主 Application，直接抛
     * `IllegalStateException: Given component holder class com.tony.opengbox.OpenGBoxApp
     * does not implement interface …` 然后整个应用起不来。
     */
    @Volatile
    var guestApplication: android.app.Application? = null

    // ---- 运行时权限应答（见 PermissionPolicy）----
    // 不覆盖的话 guest 拿到的是宿主的授权状态：宿主没申请过的权限一律 DENIED，
    // 相机/定位/通知/联系人在容器里就都用不了。

    override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
        PermissionPolicy.check(permission, baseContext)

    override fun checkCallingPermission(permission: String): Int =
        PermissionPolicy.check(permission, baseContext)

    override fun checkCallingOrSelfPermission(permission: String): Int =
        PermissionPolicy.check(permission, baseContext)

    override fun checkSelfPermission(permission: String): Int =
        PermissionPolicy.check(permission, baseContext)

    // 注意：ContextWrapper 的 enforcePermission / enforceCalling*Permission 不可覆盖
    //（编译器报 overrides nothing）。实际调用面里绝大多数是 checkSelfPermission /
    // checkPermission，上面四个已覆盖；enforce* 若走到宿主会按宿主状态抛异常，
    // 这条链路留给后续用 PackageManager 应答补齐。

    override fun getPackageManager(): PackageManager = packageManagerOverride ?: baseContext.packageManager

    init {
        (packageManagerOverride as? com.tony.opengbox.core.engine.gms.compat.GuestPackageManager)
            ?.attachCaller(this)
    }

    /**
     * 让容器里的系统 `Settings` **写入**不因权限被拒。
     *
     * guest 跑在宿主进程里，写 `Settings.Global/Secure` 会带着**宿主真实 uid** 打到
     * 系统 SettingsProvider，那边按 `WRITE_SECURE_SETTINGS` 做检查，宿主没申请过就抛：
     *
     * ```
     * SecurityException: Permission denial, must have one of:
     *   [android.permission.WRITE_SECURE_SETTINGS]
     *   at SettingsProvider.enforceHasAtLeastOnePermission(SettingsProvider.java:2435)
     *   at SettingsProvider.mutateGlobalSetting(SettingsProvider.java:1547)
     *   at SettingsProvider.insertGlobalSetting(SettingsProvider.java:1501)
     *   at SettingsProvider.call(SettingsProvider.java:469)
     * ```
     *
     * 实测 Play Store 每轮启动约 60 秒后撞上这条（`VerifyApps: Error occurred while
     * updating consent`），而它恰好是 Play Store **最后一次主动活动** —— 之后彻底静默，
     * 再没有任何网络请求。
     *
     * 实现方式：`ContentResolver.call` 是 final 不能覆盖，但 `Settings.*` 的写操作
     * 都走 `ContentResolver.call` → `acquireProvider("settings")`。这里把 Settings 的
     * 写入路径整体接管 —— 写进我们自己的 `SharedPreferences`，读也从那里读，
     * 对 guest 来说就是"写成功了"。
     *
     * 为什么这么做是对的：真机上 Play Store 有 WRITE_SECURE_SETTINGS，写一定成功；
     * 容器里返回 SecurityException 会让它进入错误分支。而设置值本身在容器里本来就
     * 应该是隔离的（不能污染宿主）。
     */
    private fun settingsOverlay(): android.content.SharedPreferences =
        baseContext.getSharedPreferences("container_settings_overlay", android.content.Context.MODE_PRIVATE)

    /** 记录放行次数（诊断）。 */
    private var settingsWrites = 0

    internal fun noteSettingsWrite(key: String, value: Any?) {
        if (settingsWrites++ < 8) {
            onLog("设置写入放行：$key=$value（容器内隔离存储）")
        }
        runCatching {
            val p = settingsOverlay().edit()
            when (value) {
                null -> p.remove(key)
                is Int -> p.putInt(key, value)
                is Long -> p.putLong(key, value)
                is Float -> p.putFloat(key, value)
                is Boolean -> p.putBoolean(key, value)
                else -> p.putString(key, value.toString())
            }
            p.apply()
        }
    }

    /** 读回容器里写过的值（没有就返回 null，调用方退回系统）。 */
    internal fun readSettingsOverlay(key: String): Any? = runCatching {
        val p = settingsOverlay()
        @Suppress("UNCHECKED_CAST")
        val all = p.all as Map<String, Any?>
        all[key]
    }.getOrNull()

    /**
     * Toast 的窗口请求必须被吞掉（见 [SilentToastWindowManager]）。
     *
     * 只对 `ToastPresenter` 的调用链生效：其它代码取 `WINDOW_SERVICE` 时仍拿到真实实例，
     * Dialog / PopupWindow / 输入法不受影响。
     */
    override fun getSystemService(name: String): Any? {
        if (name == Context.LAYOUT_INFLATER_SERVICE) return guestInflater
        if (name == Context.ALARM_SERVICE && Build.VERSION.SDK_INT >= 34 && alarmOwner != null) return alarms
        val service = super.getSystemService(name)
        if (name == Context.JOB_SCHEDULER_SERVICE && service != null) {
            return com.tony.opengbox.core.engine.systemservice.GuestJobScheduler(
                baseContext, guestPackage, service as android.app.job.JobScheduler,
                userId = storage?.userId ?: 0, instanceId = instanceId,
            )
        }
        // 位置 / 运营商：用进程级的伪造实例（真实实例不动，宿主不受影响）
        if (name == Context.LOCATION_SERVICE && spoof.fakeLocation) {
            com.tony.opengbox.core.engine.spoof.SpoofRuntime.locationManager()?.let { return it }
        }
        if (name == Context.TELEPHONY_SERVICE && spoof.fakeTelephony) {
            com.tony.opengbox.core.engine.spoof.SpoofRuntime.telephonyManager()?.let { return it }
        }
        if (name == Context.WIFI_SERVICE && spoof.fakeWifi) {
            com.tony.opengbox.core.engine.spoof.SpoofRuntime.wifiManager()?.let { return it }
        }
        if (name == android.content.Context.WINDOW_SERVICE) {
            val toast = isToastPresenterCaller()
            windowProbe++
            if (windowProbe <= 30) {
                val frames = Thread.currentThread().stackTrace
                    .take(6).joinToString(" < ") { it.className.substringAfterLast('.') }
                onLog("window 服务请求 #$windowProbe toast=$toast 栈=$frames")
            }
            if (service is android.view.WindowManager && toast) {
                return SilentToastWindowManager(service)
            }
        }
        return service
    }

    // ---- Per-instance files and SQLite ----

    private fun File.directory(): File = apply { if (!isDirectory) mkdirs() }

    override fun getDataDir(): File = storage?.base?.directory() ?: super.getDataDir()
    private val preferenceAccess = storage?.let { GuestPreferences.Access(baseContext, it) }

    override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences =
        preferenceAccess?.get(name, mode, false)
            ?: super.getSharedPreferences(name, mode)

    override fun deleteSharedPreferences(name: String): Boolean =
        storage?.let { GuestPreferences.delete(it, name, false) } ?: super.deleteSharedPreferences(name)

    private fun movePreferences(source: Context, name: String, device: Boolean): Boolean {
        val store = storage ?: return super.moveSharedPreferencesFrom(source, name)
        if (source.packageName != guestPackage || source.dataDir.canonicalFile != store.base.canonicalFile) {
            return false
        }
        return GuestPreferences.move(baseContext, store, name, source.isDeviceProtectedStorage, device)
    }

    override fun moveSharedPreferencesFrom(sourceContext: Context, name: String) =
        movePreferences(sourceContext, name, false)

    override fun getFilesDir(): File = storage?.files?.directory() ?: super.getFilesDir()
    override fun getCacheDir(): File = storage?.cache?.directory() ?: super.getCacheDir()
    override fun getNoBackupFilesDir(): File = storage?.noBackup?.directory() ?: super.getNoBackupFilesDir()
    override fun getCodeCacheDir(): File = storage?.codeCache?.directory() ?: super.getCodeCacheDir()
    override fun getDir(name: String, mode: Int): File = storage?.dir(name) ?: super.getDir(name, mode)

    override fun getFileStreamPath(name: String): File =
        storage?.stream(name) ?: super.getFileStreamPath(name)

    override fun openFileInput(name: String): java.io.FileInputStream =
        storage?.let { java.io.FileInputStream(it.stream(name)) } ?: super.openFileInput(name)

    @Suppress("DEPRECATION")
    private fun checkPrivateMode(mode: Int) {
        if (mode and (MODE_WORLD_READABLE or MODE_WORLD_WRITEABLE) != 0) {
            throw SecurityException("World-accessible guest files are not supported")
        }
    }

    override fun openFileOutput(name: String, mode: Int): java.io.FileOutputStream {
        val owner = storage ?: return super.openFileOutput(name, mode)
        checkPrivateMode(mode)
        return java.io.FileOutputStream(owner.stream(name), mode and MODE_APPEND != 0)
    }

    override fun deleteFile(name: String): Boolean =
        storage?.stream(name)?.delete() ?: super.deleteFile(name)

    override fun fileList(): Array<String> =
        if (storage == null) super.fileList() else filesDir.list() ?: emptyArray()

    override fun getDatabasePath(name: String): File =
        storage?.database(name) ?: super.getDatabasePath(name)

    override fun databaseList(): Array<String> =
        if (storage == null) super.databaseList() else storage.databases.list() ?: emptyArray()

    override fun openOrCreateDatabase(
        name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
    ): SQLiteDatabase = openOrCreateDatabase(name, mode, factory, null)

    override fun openOrCreateDatabase(
        name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
        errorHandler: android.database.DatabaseErrorHandler?,
    ): SQLiteDatabase {
        val owner = storage ?: return super.openOrCreateDatabase(name, mode, factory, errorHandler)
        checkPrivateMode(mode)
        var flags = SQLiteDatabase.CREATE_IF_NECESSARY
        if (mode and MODE_ENABLE_WRITE_AHEAD_LOGGING != 0) flags = flags or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
        if (mode and MODE_NO_LOCALIZED_COLLATORS != 0) flags = flags or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        return SQLiteDatabase.openDatabase(owner.database(name).absolutePath, factory, flags, errorHandler)
    }

    override fun deleteDatabase(name: String): Boolean =
        storage?.let { SQLiteDatabase.deleteDatabase(it.database(name)) } ?: super.deleteDatabase(name)

    override fun moveDatabaseFrom(sourceContext: Context, name: String): Boolean {
        if (storage == null) return super.moveDatabaseFrom(sourceContext, name)
        // Both direct-boot contexts currently share this instance's storage.
        // Never let ContextWrapper move another guest's database into the host.
        return sourceContext.getDatabasePath(name) == storage.database(name)
    }

    override fun getExternalFilesDir(type: String?): File? =
        storage?.externalFiles(type) ?: super.getExternalFilesDir(type)

    override fun getExternalFilesDirs(type: String?): Array<File> =
        storage?.let { arrayOf(it.externalFiles(type)) } ?: super.getExternalFilesDirs(type)

    override fun getExternalCacheDir(): File? =
        storage?.externalCache?.directory() ?: super.getExternalCacheDir()

    override fun getExternalCacheDirs(): Array<File> =
        storage?.let { arrayOf(it.externalCache.directory()) } ?: super.getExternalCacheDirs()

    @Suppress("DEPRECATION")
    override fun getExternalMediaDirs(): Array<File> =
        storage?.let { arrayOf(it.media.directory()) } ?: super.getExternalMediaDirs()

    override fun getObbDir(): File = storage?.obb?.directory() ?: super.getObbDir()

    override fun getObbDirs(): Array<File> =
        storage?.let { arrayOf(it.obb.directory()) } ?: super.getObbDirs()

    // ---- 直接启动（direct boot）语义 ----

    /**
     * 设备保护存储的 Context。
     *
     * GMS 的文件层有一段"能不能读凭据保护存储"的判断（`apaf.b`）：
     * ```
     * val deDir = aozk.g(ctx.createDeviceProtectedStorageContext()).parentFile.absolutePath
     * if (!file.absolutePath.startsWith(deDir)) throw FileStorageUnavailableException(
     *     "Cannot access credential-protected data from direct boot")
     * ```
     * 容器里所有数据都在同一个容器目录下，如果这里转发给宿主，宿主 de 目录是
     * `/data/user_de/0/com.tony.opengbox`，而 guest 的文件路径是
     * `/data/user/0/com.android.vending/...` —— 前缀对不上就直接抛异常，
     * Play Store 的后台 Actor 因此崩溃。
     *
     * 所以：设备保护存储也映射到**同一套 guest 路径**（native IO 会把它们重定向到容器目录），
     * 前缀自然一致，判断通过。
     */
    private inner class DeviceProtectedContext(base: Context) : ContextWrapper(base) {
        // 直接返回**容器里的真实目录**：GMS 的判断是
        //   file.absolutePath.startsWith(deCtx 某目录的 parent)
        // 只有两边落在同一个真实前缀下才成立（guest 虚拟路径要经过 native IO 映射，
        // 在这里给虚拟路径反而对不上）。
        override fun isDeviceProtectedStorage(): Boolean = true

        override fun createDeviceProtectedStorageContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences =
            preferenceAccess?.get(name, mode, true)
                ?: super.getSharedPreferences(name, mode)

        override fun deleteSharedPreferences(name: String): Boolean =
            storage?.let { GuestPreferences.delete(it, name, true) } ?: super.deleteSharedPreferences(name)

        override fun moveSharedPreferencesFrom(sourceContext: Context, name: String) =
            movePreferences(sourceContext, name, true)

    }

    private val deviceProtectedContext: Context by lazy { DeviceProtectedContext(this) }

    override fun createDeviceProtectedStorageContext(): Context = deviceProtectedContext


    override fun isDeviceProtectedStorage(): Boolean = false


    // ---- T2.5：完整性服务拦截 ----

    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
        if (bindLogCount < 12) {
            bindLogCount++
            onLog(
                "bindService: action=${service.action} comp=${service.component?.flattenToShortString()} " +
                    "pkg=${service.`package`}",
            )
        }
        if (interceptComplianceBind(service, conn)) return true
        if (integrityInterceptor?.intercept(service, conn, this, guestPackage, flags) == true) {
            customConnections.add(conn)
            return true
        }
        // **同包优先本进程**。
        //
        // 原来只看 ServiceRoute.decide 的判定，它会因为"目标包 != 当前包"而走跨进程，
        // 于是 Play Store 的 BackgroundProcessEndpointService 被转发到 :g2 槽进程 ——
        // 那里没有 vending 的 Application 上下文，Service 的 onCreate 里的依赖注入
        // 全部拿不到，bindAndGet 只能返回 null，gRPC 端点起不来，
        // InstallQueue/Init 永久 PENDING，首页永远转圈（docs/47）。
        //
        // 真机上同应用的服务就在同进程创建（除非 manifest 里显式写 android:process）。
        // 这里先尝试在本进程建；建不出来再退回跨进程。
        if (bindDeclaredRemoteProcess(service, conn)) return true
        val targetPkg = service.component?.packageName ?: service.`package`
        if (targetPkg == guestPackage) {
            if (serviceHost?.bind(service, conn, guestPackage, instanceId) == true) return true
        }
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
        return bindFramework(conn, service) { super.bindService(service, it, flags) }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun bindService(
        service: Intent,
        flags: Int,
        executor: Executor,
        conn: ServiceConnection,
    ): Boolean {
        // Play Store 的 GmsClient 走的是**这个**重载（带 Executor），
        // 不是 3 参那个 —— 只在 3 参上挂合规拦截等于没拦，客户端会拿到
        // microG 的 DummyService，15 秒后 `GMS compliance query failed`。
        if (bindLogCount < 12) {
            bindLogCount++
            onLog(
                "bindService(executor): action=${service.action} " +
                    "comp=${service.component?.flattenToShortString()} pkg=${service.`package`}",
            )
        }
        if (interceptComplianceBind(service, conn)) return true
        if (integrityInterceptor?.intercept(service, conn, this, guestPackage, flags) == true) {
            customConnections.add(conn)
            return true
        }
        if (bindDeclaredRemoteProcess(service, conn)) return true
        val targetPkg4 = service.component?.packageName ?: service.`package`
        if (targetPkg4 == guestPackage) {
            if (serviceHost?.bind(service, conn, guestPackage, instanceId) == true) return true
        }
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
        return bindFramework(conn, service) { super.bindService(service, flags, executor, it) }
    }

    /**
     * FDL（grpc over binder）端点强制失败。
     *
     * Play Store 的数据面不走 HTTP，而是 bind 自己的
     * `BackgroundProcessEndpointService` 拿一个 gRPC server binder，
     * 之后所有 fdfe 请求都走这个 binder。
     *
     * 这个 Service 的 `onCreate` 里靠 Dagger 注入两个字段才把 gRPC 方法注册进去，
     * 我们反射 `newInstance()` 出来的实例字段全 null → server 空着 →
     * 每个请求 `UNIMPLEMENTED: Method not found: .../DownloadService/GetDownloads`。
     *
     * 唯一能让它退回直连 Cronet 的办法是让 bind **抛异常**（不是返回 false：
     * 返回 false 会被 gRPC 当成普通失败，实测不回退）。
     *
     * 为什么必须在这里也拦一次：`GuestContext.bindService` 是我们自己实现的路径，
     * 它**先于** AmHook 的 `bindServiceInstance` 代理命中（同进程 Service 直接在本进程建），
     * 所以只在 AmHook 里拦，槽进程/新进程里的调用会漏过去。
     */
    private fun bindDeclaredRemoteProcess(service: Intent, conn: ServiceConnection): Boolean {
        val component = service.component ?: return false
        if (component.packageName != guestPackage) return false
        val info = runCatching {
            val installed = com.tony.opengbox.core.ContainerEngine.get(baseContext).registry.find(guestPackage, instanceId)
                ?: return false
            GuestApkFiles.packageInfo(baseContext.packageManager, installed, PackageManager.GET_SERVICES)
                ?.services?.firstOrNull { it.name == component.className }
        }.getOrNull() ?: return false
        val process = info.processName ?: return false
        if (process == guestPackage || process == android.app.Application.getProcessName()) return false
        return crossProc().bind(service, conn, guestPackage, guestPackage, instanceId, processName = process)
    }
    private fun interceptFdlEndpoint(service: Intent, conn: ServiceConnection): Boolean {
        // 判据不能只看 action：gRPC 的 binder 通道有时只 setComponent 不设 action，
        // 那样 service.action 是 null，只看 action 会整条漏掉（实测就是漏了）。
        val isFdl = service.action == FDL_BIND_ACTION ||
            service.component?.className?.endsWith("ProcessEndpointService") == true
        if (!isFdl) return false
        // 必须直接进 engine.log，不能走 onLog ——
        // onLog 在容器页那条链路上是往 `steps` 列表里塞，只有 attach 结束时才刷一次；
        // 而 FDL 的 bind 发生在运行期（首页加载时），那条日志会永远看不到。
        // 之前排查这个问题时就被这一点误导过。
        com.tony.opengbox.core.engine.logger.Logger.i(
            "FDL 端点强制失败（回退直连 Cronet）：${service.component?.flattenToShortString()}" +
                " action=${service.action} pkg=${service.`package`}",
        )
        throw IllegalStateException(
            "grpc endpoint unavailable in container: ${service.component?.flattenToShortString()}",
        )
    }

    /**
     * GMS 设备合规查询（`com.google.android.gms.gmscompliance.service.START`）。
     *
     * microG 把这条 action 路由到 `org.microg.gms.DummyService`（空实现），Play Store 拿到
     * `API_UNAVAILABLE` 后拒绝进入非合规客户端流程 —— 首页因此永远不初始化。
     * 这里直接回一个"什么都能应答"的桩 Binder，让合规检查通过。
     */
    private fun interceptComplianceBind(service: Intent, conn: ServiceConnection): Boolean {
        if (service.action != "com.google.android.gms.gmscompliance.service.START") return false
        // microG 里**有真正的实现**：`org.microg.gms.gmscompliance.GmsDeviceComplianceServiceImpl`
        // 直接把 `GmsDeviceComplianceResponse.compliant` 置 true 回给调用方
        // （见 microG 源码 GmsDeviceComplianceService.kt）。
        // 问题只在于：Play Store 通过 Chimera 的 serviceIntentCall 解析这条 action 时，
        // microG 的 ServiceProvider 不认识它，回落到 `org.microg.gms.DummyService`（空实现）。
        // 所以这里不改协议、不造 Binder —— 只把 component 换成真实实现，剩下的
        // 交给正常的容器内 Service 启动路径，让 microG 自己回答"合规"。
        val cn = ComponentName(
            "com.google.android.gms",
            "org.microg.gms.gmscompliance.GmsDeviceComplianceService",
        )
        if (service.component == cn) return false
        // **记下客户端原始请求的 component。**
        //
        // 交付连通回调时用的 `ComponentName` 必须与客户端"键"一致 ——
        // Play Store 的 `alfk`（implements ServiceConnection）用 ComponentName 作 map 键，
        // 而我们如果拿**改写后**的 cn 去回调，它按原键找不到，binder 就沉在那儿：
        // 服务建好了、onBind 也跑了、binder 也交了，但客户端一次 transact 都不发
        // （实测 `合规 binder transact = 0`、`getDeviceCompliance = 0`），
        // 最后 `GMS compliance query failed. TimeoutFutureException`（docs/54 §3）。
        val originalComponent = service.component
        service.component = cn
        // 关键：**在本进程内**把 microG 的合规服务建起来，而不是跨进程到 :g2。
        // 跨进程那条路要等目标 slot 进程冷启动，实测 22 秒，
        // Play Store 的 GmsClient 连接 10 秒就超时（ApiException 17: API unavailable）。
        // 反正 gms 的 provider 早就在请求方进程里引导过（同一个 guest 包），
        // 直接在当前进程 loadClass 最快（毫秒级）。
        if (serviceHost?.bind(
                service,
                conn,
                guestPackage,
                instanceId,
                notifyName = originalComponent,
            ) == true
        ) {
            onLog("合规查询：进程内绑定 ${cn.flattenToShortString()}（microG 真实现）")
            return true
        }
        onLog("合规查询：component 改写 → ${cn.flattenToShortString()}（交给 microG 真实现）")
        return false
    }

    /** 万能应答桩：每次 transaction 都回"无异常 + 0"。 */
    private var bindLogCount = 0

    private val complianceStub: android.os.IBinder by lazy {
        object : android.os.Binder() {
            init {
                // 关键：客户端的 asInterface(binder) 先看 descriptor；裸 Binder 的
                // getInterfaceDescriptor() 是 null，GMS 客户端会据此判定"服务不可用"，
                // 根本不会发起调用。挂上真实描述符它才会构造代理。
                attachInterface(
                    null,
                    "com.google.android.gms.common.internal.IGmsServiceBroker",
                )
            }

            override fun onTransact(
                code: Int,
                data: android.os.Parcel,
                reply: android.os.Parcel?,
                flags: Int,
            ): Boolean {
                // 先看客户端自己写的 interfaceToken：它决定这次调用按哪个接口解释
                // （同一个 binder 会被当 broker 用，也会被当合规服务用）。
                val token = runCatching {
                    data.setDataPosition(0)
                    data.readString()
                }.getOrNull()
                if (bindLogCount < 40) {
                    bindLogCount++
                    onLog("合规查询：onTransact code=$code token=$token")
                }
                runCatching { reply?.writeNoException() }
                runCatching { answerCompliance(data) }
                    .onFailure { onLog("合规查询：应答失败 ${it.javaClass.simpleName}: ${it.message}") }
                return true
            }
        }
    }

    /**
     * 合规要伪造，得先认清楚客户端走的是哪条路。
     *
     * 实测 Play Store 拿到我们返回的 binder 后，把它当作 **IGmsServiceBroker** 用
     * （Parcel 日志：`expected IGmsDeviceComplianceService but read IGmsServiceBroker`），
     * 也就是先 `getService(request)` 再拿具体服务的 binder。所以这里分两条：
     *
     * 1) 描述符是 `IGmsServiceBroker` → 读 `IGmsCallbacks`，回一个内层
     *    `IGmsDeviceComplianceService` 实现（`onGetService(0, binder, null)`）；
     * 2) 否则按 `IGmsDeviceComplianceService` 直接应答（`getDeviceCompliance`）。
     */
    private fun answerCompliance(data: android.os.Parcel) {
        val broker = runCatching {
            data.setDataPosition(0)
            data.enforceInterface("com.google.android.gms.common.internal.IGmsServiceBroker")
        }.isSuccess
        if (broker) {
            val cb = runCatching { data.readStrongBinder() }.getOrNull()
            if (cb == null) {
                onLog("合规查询：broker 调用里没有 IGmsCallbacks")
                return
            }
            val loader = guestClassLoader
            val callbacks = runCatching {
                loader.loadClass("com.google.android.gms.common.internal.IGmsCallbacks\$Stub")
                    .getMethod("asInterface", android.os.IBinder::class.java)
                    .invoke(null, cb)
            }.getOrNull()
            if (callbacks == null) {
                onLog("合规查询：IGmsCallbacks 解析失败")
                return
            }
            runCatching {
                callbacks.javaClass.getMethod(
                    "onGetService",
                    Int::class.javaPrimitiveType,
                    android.os.IBinder::class.java,
                    android.os.Bundle::class.java,
                ).invoke(callbacks, 0, complianceInnerBinder, null)
                onLog("合规查询：broker getService → 已回内层合规服务 binder")
            }.onFailure {
                onLog("合规查询：onGetService 失败 ${it.javaClass.simpleName}: ${it.message}")
            }
            return
        }
        data.setDataPosition(0)
        runCatching {
            data.enforceInterface("com.google.android.gms.gmscompliance.IGmsDeviceComplianceService")
        }
        val cb = runCatching { data.readStrongBinder() }.getOrNull()
        if (cb == null) {
            onLog("合规查询：parcel 里没有 callback binder")
            return
        }
        val loader = guestClassLoader
        val cbStub = loader.loadClass(
            "com.google.android.gms.gmscompliance.IGmsDeviceComplianceServiceCallback\$Stub",
        )
        val iface = cbStub
            .getMethod("asInterface", android.os.IBinder::class.java)
            .invoke(null, cb) ?: return
        val statusCls = loader.loadClass("com.google.android.gms.common.api.Status")
        val status = runCatching {
            statusCls.getConstructor(Int::class.javaPrimitiveType).newInstance(0)
        }.getOrElse { statusCls.getField("RESULT_SUCCESS").get(null) }
        val respCls = loader.loadClass(
            "com.google.android.gms.gmscompliance.GmsDeviceComplianceResponse",
        )
        val resp = buildComplianceResponse(respCls)
        iface.javaClass
            .getMethod("onResponse", statusCls, respCls)
            .invoke(iface, status, resp)
        onLog("合规查询：已回 onResponse(Status=0, response=${resp?.javaClass?.simpleName})")
    }

    /** 内层：真正的 `IGmsDeviceComplianceService` 实现。 */
    private val complianceInnerBinder: android.os.IBinder by lazy {
        object : android.os.Binder() {
            override fun onTransact(
                code: Int,
                data: android.os.Parcel,
                reply: android.os.Parcel?,
                flags: Int,
            ): Boolean {
                runCatching { reply?.writeNoException() }
                runCatching {
                    data.setDataPosition(0)
                    runCatching {
                        data.enforceInterface(
                            "com.google.android.gms.gmscompliance.IGmsDeviceComplianceService",
                        )
                    }
                    val cb = runCatching { data.readStrongBinder() }.getOrNull() ?: return true
                    val loader = guestClassLoader
                    val cbStub = loader.loadClass(
                        "com.google.android.gms.gmscompliance.IGmsDeviceComplianceServiceCallback\$Stub",
                    )
                    val iface = cbStub
                        .getMethod("asInterface", android.os.IBinder::class.java)
                        .invoke(null, cb) ?: return true
                    val statusCls = loader.loadClass("com.google.android.gms.common.api.Status")
                    val status = runCatching {
                        statusCls.getConstructor(Int::class.javaPrimitiveType).newInstance(0)
                    }.getOrElse { statusCls.getField("RESULT_SUCCESS").get(null) }
                    val respCls = loader.loadClass(
                        "com.google.android.gms.gmscompliance.GmsDeviceComplianceResponse",
                    )
                    val resp = buildComplianceResponse(respCls)
                    iface.javaClass
                        .getMethod("onResponse", statusCls, respCls)
                        .invoke(iface, status, resp)
                    onLog("合规查询：内层已回 onResponse")
                }.onFailure {
                    onLog("合规查询：内层应答失败 ${it.javaClass.simpleName}: ${it.message}")
                }
                return true
            }
        }
    }

    /**
     * 造一个"合规"的 `GmsDeviceComplianceResponse`。
     *
     * 字段（dexdump）：`int a; boolean b; PendingIntent c; boolean d; long e; byte[] f;`
     * 构造器是混淆的，按参数类型填：int→首个 1（versionCode）其余 0、boolean→true、
     * long→0、引用类型→null。
     */
    private fun buildComplianceResponse(cls: Class<*>): Any? {
        for (ctor in cls.constructors.sortedByDescending { it.parameterCount }) {
            val types = ctor.parameterTypes
            if (types.isEmpty()) continue
            val args = types.mapIndexed { index, type ->
                when (type) {
                    Int::class.javaPrimitiveType -> if (index == 0) 1 else 0
                    Boolean::class.javaPrimitiveType -> true
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }.toTypedArray()
            runCatching { return ctor.newInstance(*args) }
        }
        return null
    }

    private fun routeOf(service: Intent): ServiceRoute.Kind {        val target = service.component?.packageName ?: service.`package`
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

    /**
     * `startForegroundService`：与 `startService` 同一条路，但记下"必须先给前台通知"。
     *
     * 不覆盖的话会落到宿主 ContextImpl → 系统按宿主包名找组件 → 找不到 → 应用崩在
     * `Context.startForegroundService()` 这一行（音乐/下载/导航/推送类应用的首屏初始化）。
     */
    override fun startForegroundService(service: Intent): ComponentName? {
        val target = service.component?.packageName ?: service.`package`
        if (ServiceRoute.decide(target, guestPackage, containerPackages()) == ServiceRoute.Kind.CROSS_PROCESS) {
            return startService(service)
        }
        serviceHost?.startForegroundService(service, guestPackage, instanceId)?.let {
            onLog("startForegroundService → 容器内：${it.flattenToShortString()}")
            return it
        }
        return super.startForegroundService(service)
    }

    // Unbinding a connection is voluntary. Never notify unrelated service
    // handlers: WebView drops its initial renderer binding while retaining
    // other bindings, and treats a stray disconnection as renderer death.
    private val customConnections = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ServiceConnection, Boolean>()))
    private val frameworkConnections = java.util.IdentityHashMap<ServiceConnection, ServiceConnection>()

    private inline fun bindFramework(conn: ServiceConnection, intent: Intent, bind: (ServiceConnection) -> Boolean): Boolean {
        val sink = traceSink ?: return bind(conn)
        val wrapper = synchronized(frameworkConnections) {
            frameworkConnections.getOrPut(conn) {
                val tag = intent.action ?: intent.component?.className ?: "bindService"
                com.tony.opengbox.core.engine.trace.TracingConnection(conn, tag, sink)
            }
        }
        return try {
            bind(wrapper)
        } catch (failure: Throwable) {
            synchronized(frameworkConnections) { frameworkConnections.remove(conn, wrapper) }
            throw failure
        }
    }

    override fun unbindService(conn: ServiceConnection) {
        if (customConnections.remove(conn)) {
            integrityInterceptor?.unbind(conn)
            return
        }
        if (serviceHost?.unbind(conn) == true) return
        if (crossProc().unbind(conn)) return
        val wrapper = synchronized(frameworkConnections) { frameworkConnections.remove(conn) }
        super.unbindService(wrapper ?: conn)
    }

    // ---- M2 续：Activity 跳转（Context 路径）----

    private fun routeActivity(request: Intent): Intent {
        if (request.action == Intent.ACTION_CHOOSER) {
            val caller = com.tony.opengbox.core.ContainerEngine.get(baseContext)
                .registry.find(guestPackage, instanceId)?.takeIf { it.userId == (storage?.userId ?: 0) }
            return com.tony.opengbox.core.engine.systemservice.GuestShareChooser.wrap(
                request, baseContext.packageName, caller, packageManager, containerPackages(), baseContext,
            ) ?: Intent(request)
        }
        val intent = com.tony.opengbox.core.engine.systemservice.GuestActivityLaunch.local(request, packageManager)
        val pkg = intent.component?.packageName ?: intent.`package` ?: return Intent(intent)
        if (pkg != guestPackage && pkg !in containerPackages()) return Intent(intent)
        val engine = com.tony.opengbox.core.ContainerEngine.get(baseContext)
        val caller = engine.registry.find(guestPackage, instanceId)
            ?.takeIf { it.userId == (storage?.userId ?: 0) }
            ?: throw ActivityNotFoundException("Guest is no longer installed")
        val target = engine.guestDestination(pkg, caller)
            ?: throw ActivityNotFoundException("No guest activity slot for $pkg")
        return com.tony.opengbox.core.engine.systemservice.GuestActivityLaunch.wrap(
            intent, baseContext.packageName, target, packageManager, engine.settings.activityThreadHosting,
        )
    }

    override fun startActivity(intent: Intent) = startActivity(intent, null)

    override fun startActivity(intent: Intent, options: android.os.Bundle?) {
        baseContext.startActivity(routeActivity(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
    }

    override fun startActivities(intents: Array<out Intent>) = startActivities(intents, null)

    override fun startActivities(intents: Array<out Intent>, options: android.os.Bundle?) {
        val stack = intents.map(::routeActivity).toTypedArray()
        stack.firstOrNull()?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        baseContext.startActivities(stack, options)
    }
    /** guest 的 LayoutInflater 必须绑定 guest Resources，否则布局里的自定义 View 找不到。 */
    fun inflater(): LayoutInflater = guestInflater

    // ---- 动态广播：登记 + 转发 ----

    /**
     * guest 注册的动态接收器。
     *
     * 转发给宿主是**必须的**（系统广播、其它应用发来的广播都靠它）；
     * 同时在我们这边登记一份，用于投递"系统发不进来"的那些广播
     * （典型：guest 自己创建的 PendingIntent 里的 broadcast，见 [ContainerIntentDispatcher]）。
     */
    val receivers: GuestReceivers by lazy { GuestReceivers { onLog(it) } }

    private val broadcastRelay by lazy {
        GuestBroadcastRelay(baseContext, this, storage?.userId ?: 0, instanceId)
    }

    internal fun notifyRegisteredReceivers(intent: Intent) = broadcastRelay.send(intent)

    private fun routeGuestBroadcast(intent: Intent, receiverPermission: String? = null): Intent? {
        val targetPackage = intent.component?.packageName ?: intent.`package` ?: return intent
        if (targetPackage != guestPackage) {
            if (targetPackage !in containerPackages()) return intent
            // This route supports only public manifest receivers within the
            // current user. Never fall through to a same-named device app.
            if (!receiverPermission.isNullOrBlank() || intent.selector != null ||
                intent.flags and Intent.FLAG_RECEIVER_REGISTERED_ONLY != 0 ||
                (intent.`package` != null && intent.`package` != targetPackage)) return null
            val allowed = packageManager.queryBroadcastReceivers(intent, 0).any { hit ->
                val info = hit.activityInfo ?: return@any false
                info.packageName == targetPackage && info.enabled && info.applicationInfo.enabled &&
                    info.exported && info.permission.isNullOrBlank()
            }
            if (!allowed) return null
            val engine = com.tony.opengbox.core.ContainerEngine.get(baseContext)
            val owner = engine.registry.find(guestPackage, instanceId)?.takeIf {
                it.userId == (storage?.userId ?: 0)
            } ?: return null
            val target = engine.guestDestination(targetPackage, owner) ?: return null
            return com.tony.opengbox.core.engine.systemservice.PendingIntentProxy.wrap(
                intent, baseContext.packageName,
                com.tony.opengbox.core.engine.systemservice.PendingIntentRoute.BROADCAST, target,
            )
        }
        val manifest = intent.component != null || (intent.flags and Intent.FLAG_RECEIVER_REGISTERED_ONLY == 0 &&
            packageManager.queryBroadcastReceivers(intent, 0).isNotEmpty())
        if (manifest) {
            val engine = com.tony.opengbox.core.ContainerEngine.get(baseContext)
            val owner = engine.registry.find(guestPackage, instanceId) ?: return broadcastRelay.wrap(intent)
            if (owner.userId != (storage?.userId ?: 0)) return broadcastRelay.wrap(intent)
            val index = engine.processSlots.indexOf(owner.processKey) ?: return broadcastRelay.wrap(intent)
            val route = com.tony.opengbox.core.engine.systemservice.PendingIntentRoute.Target(
                guestPackage, instanceId, owner.userId, index, owner.instanceKey,
                installation = owner.installationId, creatorInstallation = owner.installationId,
            )
            return com.tony.opengbox.core.engine.systemservice.PendingIntentProxy.wrap(
                intent, baseContext.packageName,
                com.tony.opengbox.core.engine.systemservice.PendingIntentRoute.BROADCAST, route,
            )
        }
        // Legacy installations can still have only a dynamic state listener.
        val routed = Intent(intent)
        if (guestPackage == "com.android.vending" && intent.flags and Intent.FLAG_RECEIVER_REGISTERED_ONLY == 0) {
            routed.action?.takeIf { it.startsWith("com.google.android.finsky.downloadservice.intent.action.WAKING_STATE_UPDATE_BROADCAST") }
                ?.let { routed.action = it.replace("WAKING_STATE_UPDATE_BROADCAST", "STATE_UPDATE_BROADCAST") }
        }
        return broadcastRelay.wrap(routed)
    }

    override fun sendBroadcast(intent: Intent) {
        super.sendBroadcast(routeGuestBroadcast(intent) ?: return)
    }

    override fun sendBroadcast(intent: Intent, receiverPermission: String?) {
        super.sendBroadcast(routeGuestBroadcast(intent, receiverPermission) ?: return, receiverPermission)
    }
    @RequiresApi(34)
    override fun sendBroadcast(intent: Intent, receiverPermission: String?, options: android.os.Bundle?) {
        super.sendBroadcast(routeGuestBroadcast(intent, receiverPermission) ?: return, receiverPermission, options)
    }

    override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?): Intent? {
        val sticky = super.registerReceiver(receiver, filter)
        if (receiver != null && filter != null) broadcastRelay.attach(receiver, filter)
        return sticky
    }

    override fun registerReceiver(
        receiver: BroadcastReceiver?,
        filter: IntentFilter?,
        flags: Int,
    ): Intent? {
        val sticky = super.registerReceiver(receiver, filter, flags)
        if (receiver != null && filter != null) broadcastRelay.attach(receiver, filter)
        return sticky
    }

    override fun registerReceiver(
        receiver: BroadcastReceiver?,
        filter: IntentFilter?,
        broadcastPermission: String?,
        scheduler: android.os.Handler?,
    ): Intent? {
        val sticky = super.registerReceiver(receiver, filter, broadcastPermission, scheduler)
        if (receiver != null && filter != null) broadcastRelay.attach(receiver, filter, scheduler)
        return sticky
    }

    override fun registerReceiver(
        receiver: BroadcastReceiver?,
        filter: IntentFilter?,
        broadcastPermission: String?,
        scheduler: android.os.Handler?,
        flags: Int,
    ): Intent? {
        val sticky = super.registerReceiver(receiver, filter, broadcastPermission, scheduler, flags)
        if (receiver != null && filter != null) broadcastRelay.attach(receiver, filter, scheduler)
        return sticky
    }

    override fun unregisterReceiver(receiver: BroadcastReceiver?) {
        if (receiver != null) broadcastRelay.detach(receiver)
        runCatching { super.unregisterReceiver(receiver) }
    }

    private companion object {
        /** FDL（grpc over binder）端点的绑定 action。 */
        const val FDL_BIND_ACTION = "grpc.io.action.BIND"
    }
}
