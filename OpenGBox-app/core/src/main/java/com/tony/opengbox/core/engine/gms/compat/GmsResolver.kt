package com.tony.opengbox.core.engine.gms.compat

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.tony.opengbox.core.engine.client.GuestApkFiles
import com.tony.opengbox.core.engine.model.GmsProfile
import com.tony.opengbox.core.engine.model.InstalledApp

/**
 * A test or standalone resolver can supply a fixed list. A live container
 * additionally tracks the registry generation, including installs performed
 * by another process while a store, launcher or service remains open.
 */
data class GmsPackageState(
    val containerApps: List<InstalledApp>,
    val profile: GmsProfile,
    val callerPackage: String? = null,
    val callerInstanceId: Int = 1,
    private val registry: com.tony.opengbox.core.storage.AppRegistry? = null,
    private val running: InstalledApp? = null,
    val guestLocales: com.tony.opengbox.core.storage.GuestLocaleStore? = null,
    val displayResources: android.content.res.Resources? = null,
    val fallbackLanguage: String = "",
) {
    private data class View(
        val source: List<InstalledApp>,
        val apps: List<InstalledApp>,
        val byName: Map<String, InstalledApp>,
    )

    private fun build(source: List<InstalledApp>): View {
        val apps = if (running == null) source else {
            val filtered = source.filter { it.userId == running.userId }
            val record = filtered.firstOrNull { it.instanceKey == running.instanceKey }
            when {
                record == null -> filtered + running
                record.installedAt > running.installedAt -> filtered
                else -> filtered.filterNot { it.instanceKey == running.instanceKey } + running
            }
        }
        val byName = apps.groupBy { it.packageName }.mapValues { (pkg, instances) ->
            val preferred = if (pkg == callerPackage) callerInstanceId else 1
            instances.firstOrNull { it.instanceId == preferred } ?: instances.minBy { it.instanceId }
        }
        return View(source, apps, byName)
    }

    @Volatile private var view = build(containerApps)

    private fun current(): View {
        val live = registry ?: return view
        val source = try { live.list() } catch (_: Exception) { return view }
        val seen = view
        if (source === seen.source) return seen
        return build(source).also { view = it }
    }

    /** The running APK remains resolvable even when the registry snapshot is stale. */
    fun forCaller(app: InstalledApp): GmsPackageState = copy(
        containerApps = current().apps.filter {
            it.userId == app.userId && it.instanceKey != app.instanceKey
        } + app,
        callerPackage = app.packageName,
        callerInstanceId = app.instanceId,
        running = app,
    )

    fun installed(pkg: String): InstalledApp? = current().byName[pkg]
    internal val allInstances: List<InstalledApp> get() = current().apps

    /** One package identity per caller view, shared by single and batch queries. */
    val visibleApps: List<InstalledApp> get() = current().byName.values.toList()

    val gmsInstalled: Boolean get() = current().byName.containsKey(GMS_PACKAGE)
    /** GMS 三件套是否要"报存在"：装了 microG 就报（GBox 的 `l` 集合语义）。 */
    val reportTrio: Boolean get() = gmsInstalled

    companion object {
        const val GMS_PACKAGE = "com.google.android.gms"
        const val GSF_PACKAGE = "com.google.android.gsf"
        const val VENDING_PACKAGE = "com.android.vending"
    }
}

/** 由容器登记信息生成 PackageInfo / ApplicationInfo。 */
object GmsPackageSynthesizer {

    fun toApplicationInfo(
        app: InstalledApp,
        asSystem: Boolean,
        updatedSystemApp: Boolean = false,
    ): ApplicationInfo =
        ApplicationInfo().apply {
            packageName = app.packageName
            name = app.packageName
            sourceDir = app.apkPath
            publicSourceDir = app.apkPath
            if (app.splits.isNotEmpty()) {
                splitSourceDirs = app.splits.toTypedArray()
                splitPublicSourceDirs = splitSourceDirs
                splitNames = GuestApkFiles.splitNames(app).toTypedArray()
            }
            dataDir = ""
            targetSdkVersion = app.targetSdk
            minSdkVersion = app.minSdk
            enabled = true
            if (asSystem) flags = flags or ApplicationInfo.FLAG_SYSTEM
            // 系统预装但被商店更新过的应用（真正的 Play Store 就是这种状态）
            if (updatedSystemApp) flags = flags or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        }

    fun toPackageInfo(
        app: InstalledApp,
        versionCode: Long = app.versionCode,
        versionName: String = app.versionName,
        asSystem: Boolean = false,
        updatedSystemApp: Boolean = false,
    ): PackageInfo =
        PackageInfo().apply {
            packageName = app.packageName
            firstInstallTime = app.firstInstalledAt
            lastUpdateTime = app.installedAt
            this.versionCode = versionCode.toInt()
            this.versionName = versionName
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                this.longVersionCode = versionCode
            }
            applicationInfo = toApplicationInfo(app, asSystem, updatedSystemApp)
        }

    /** GMS 三件套里"并未真的安装"的包（gsf / vending）：给一个最小可用的占位。 */
    fun placeholderPackageInfo(
        packageName: String,
        versionCode: Long,
        versionName: String,
        gmsSourceDir: String,
    ): PackageInfo =
        PackageInfo().apply {
            this.packageName = packageName
            this.versionCode = versionCode.toInt()
            this.versionName = versionName
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                this.longVersionCode = versionCode
            }
            applicationInfo = ApplicationInfo().apply {
                this.packageName = packageName
                name = packageName
                sourceDir = gmsSourceDir
                publicSourceDir = gmsSourceDir
                enabled = true
                flags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_INSTALLED
                targetSdkVersion = 29
            }
        }
}

/**
 * GMS 应答表：PackageManager 的 8 个查询方法都落到这里（M5）。
 *
 * 规则与 GBox 对齐：
 * - 装了 microG → `com.google.android.gms` 报 profile 里的版本号 + `FLAG_SYSTEM`；
 * - 同时"报存在" `com.google.android.gsf`（很多 SDK 会查它）；
 * - 容器内应用在 `getInstalledPackages` 里可见；
 * - GMS 的常见 service action 能 `queryIntentServices` 到（供 `bindService` 使用）。
 */
object GmsResolver {

    private val SERVICE_ACTIONS: List<Pair<String, String>> = listOf(
        "com.google.android.gms.common.service.START" to "com.google.android.gms.common.internal.service.CommonService",
        "com.google.android.gms.auth.api.signin.service.START" to "com.google.android.gms.auth.api.signin.service.SignInService",
        "com.google.android.gms.auth.service.START" to "com.google.android.gms.auth.service.AuthService",
        "com.google.android.gms.safetynet.service.START" to "com.google.android.gms.safetynet.service.SafetyNetService",
        "com.google.android.play.core.integrity.service.START" to "com.google.android.gms.integrity.IntegrityService",
        "com.google.android.play.core.expressintegrityservice.START" to "com.google.android.gms.integrity.ExpressIntegrityService",
        "com.google.android.gms.droidguard.service.START" to "com.google.android.gms.droidguard.DroidGuardService",
        "com.google.android.gms.gcm.service.START" to "com.google.android.gms.gcm.GcmService",
        "com.google.android.gms.location.internal.LocationService" to "com.google.android.gms.location.internal.LocationService",
    )

    @JvmStatic
    fun getPackageInfo(
        base: android.content.pm.PackageManager,
        state: GmsPackageState,
        name: String,
        flags: Int,
    ): PackageInfo {
        synthesize(state, name)?.let { info ->
            state.installed(name)?.let { app ->
                val archive = runCatching { GuestApkFiles.packageInfo(base, app, flags and 0x00400000.inv()) }.getOrNull()
                archive?.let {
                    it.applicationInfo?.let { original ->
                        info.applicationInfo?.let { target -> copyResourceIds(target, original) }
                    }
                    info.splitNames = it.splitNames
                    info.splitRevisionCodes = it.splitRevisionCodes
                    info.baseRevisionCode = it.baseRevisionCode
                    info.signatures = it.signatures
                    info.signingInfo = it.signingInfo
                    info.activities = it.activities
                    info.services = it.services
                    info.providers = it.providers
                    info.receivers = it.receivers
                    info.permissions = it.permissions
                    info.requestedPermissions = it.requestedPermissions
                    info.requestedPermissionsFlags = it.requestedPermissionsFlags
                }
            }
            return info
        }
        return base.getPackageInfo(name, flags and 0x00400000.inv())
    }

    @JvmStatic
    fun getPackageInfo(
        base: android.content.pm.PackageManager,
        state: GmsPackageState,
        versioned: android.content.pm.VersionedPackage,
        flags: Int,
    ): PackageInfo {
        if (state.installed(versioned.packageName) != null) return getPackageInfo(base, state, versioned.packageName, flags)
        synthesize(state, versioned.packageName)?.let { return it }
        return base.getPackageInfo(versioned, flags and 0x00400000.inv())
    }

    @JvmStatic
    fun getApplicationInfo(
        base: android.content.pm.PackageManager,
        state: GmsPackageState,
        name: String,
        flags: Int,
    ): ApplicationInfo {
        val info = synthesize(state, name)?.applicationInfo
            ?: base.getApplicationInfo(name, flags and 0x00400000.inv())
        state.installed(name)?.let { app ->
            val archive = runCatching {
                GuestApkFiles.packageInfo(base, app, flags or android.content.pm.PackageManager.GET_META_DATA)
            }.getOrNull()
            archive?.applicationInfo?.let { original ->
                info.metaData = original.metaData
                info.className = original.className
                copyResourceIds(info, original)
                // NetworkSecurityConfigProvider reads this hidden resource id
                // through ApplicationInfo; a synthesized zero loses the guest XML.
                runCatching {
                    val field = com.tony.opengbox.core.engine.reflect.NativeFields.find(ApplicationInfo::class.java, "networkSecurityConfigRes", "I")
                        .apply { isAccessible = true }
                    field.setInt(info, field.getInt(original))
                }
            }
        }
        // GMS SDK 会检查 <meta-data android:name="com.google.android.gms.version">，
        // 缺了直接抛 GooglePlayServicesMissingManifestValueException 把 Play Store 打死
        // （容器里 ApplicationInfo 是容器自己合成的，metaData 往往为空）。
        return ensureGmsVersion(ensureMetaData(info))
    }

    private fun copyResourceIds(target: ApplicationInfo, source: ApplicationInfo) {
        target.icon = source.icon
        target.banner = source.banner
        target.logo = source.logo
        target.labelRes = source.labelRes
        target.nonLocalizedLabel = source.nonLocalizedLabel
        target.theme = source.theme
        target.descriptionRes = source.descriptionRes
    }

    private fun ensureMetaData(info: ApplicationInfo): ApplicationInfo {
        if (info.metaData == null) info.metaData = android.os.Bundle()
        return info
    }

    private fun ensureGmsVersion(info: ApplicationInfo): ApplicationInfo {
        val meta = ensureMetaData(info).metaData
        if (!meta.containsKey(GMS_VERSION_KEY)) {
            meta.putInt(GMS_VERSION_KEY, GMS_VERSION_VALUE)
        }
        return info
    }

    private const val GMS_VERSION_KEY = "com.google.android.gms.version"
    private const val GMS_VERSION_VALUE = 241004000

    @JvmStatic
    fun getInstalledPackages(
        base: android.content.pm.PackageManager,
        state: GmsPackageState,
        flags: Int,
    ): List<PackageInfo> {
        val host = runCatching { base.getInstalledPackages(flags) }.getOrDefault(emptyList())
        val extra = state.visibleApps.map { getPackageInfo(base, state, it.packageName, flags) }
        return mergeByName(host, extra)
    }

    @JvmStatic
    fun getInstalledApplications(
        base: android.content.pm.PackageManager,
        state: GmsPackageState,
        flags: Int,
    ): List<ApplicationInfo> {
        val host = runCatching { base.getInstalledApplications(flags) }.getOrDefault(emptyList())
        val extra = state.visibleApps.map { getApplicationInfo(base, state, it.packageName, flags) }
        val merged = LinkedHashMap<String, ApplicationInfo>()
        host.forEach { merged[it.packageName] = it }
        extra.forEach { merged[it.packageName] = it }
        return merged.values.toList()
    }

    /**
     * 从 **容器 APK 的清单**里解析 Service（宿主 PMS 不认识这些包）。
     *
     * 为什么需要：microG 用 `PackageManager.resolveService(intent)` 找自己的 Service
     * （chimera 分发）。宿主 PMS 查不到 → microG 退回 `org.microg.gms.DummyService`，
     * Play Store 于是判定 GMS API 不可用（典型表现：GmsDeviceComplianceService
     * API_UNAVAILABLE → 首页不初始化）。
     *
     * 用 `getPackageArchiveInfo(apkPath, GET_SERVICES)` 读清单，按 action / 组件名匹配。
     */
    private fun hostServicesFromArchive(
        base: android.content.pm.PackageManager,
        state: GmsPackageState,
        intent: android.content.Intent?,
    ): List<android.content.pm.ResolveInfo> {
        if (intent == null) return emptyList()
        val action = intent.action
        val wantedClass = intent.component?.className
        val pkgFilter = intent.component?.packageName ?: intent.`package`
        val apps = if (pkgFilter != null) {
            listOfNotNull(state.installed(pkgFilter))
        } else {
            state.visibleApps
        }
        if (apps.isEmpty()) return emptyList()
        val out = ArrayList<android.content.pm.ResolveInfo>()
        apps.forEach { app ->
            val archive = runCatching {
                GuestApkFiles.packageInfo(base, app, android.content.pm.PackageManager.GET_SERVICES)
            }.getOrNull() ?: return@forEach
            archive.services?.forEach { svc ->
                val filters: List<android.content.IntentFilter> = runCatching {
                    @Suppress("UNCHECKED_CAST")
                    android.content.pm.PackageItemInfo::class.java
                        .getField("intentFilter")
                        .get(svc) as? List<android.content.IntentFilter>
                }.getOrNull() ?: emptyList()
                val matches = (wantedClass != null && svc.name == wantedClass) ||
                    (action != null && filters.any { it.hasAction(action) })
                if (!matches) return@forEach
                out += android.content.pm.ResolveInfo().apply {
                    serviceInfo = svc
                    isDefault = true
                }
            }
        }
        return out
    }

    @JvmStatic
    fun queryIntentServices(
        base: android.content.pm.PackageManager,
        state: GmsPackageState,
        intent: android.content.Intent?,
        flags: Int,
    ): List<android.content.pm.ResolveInfo> {
        val host: List<android.content.pm.ResolveInfo> =
            runCatching { intent?.let { base.queryIntentServices(it, flags) } }
                .getOrNull() ?: emptyList()
        val synthetic = syntheticServices(state, intent)
        val guests = hostServicesFromArchive(base, state, intent)
        return mergeResolve(mergeResolve(host, synthetic), guests)
    }

    @JvmStatic
    fun resolveService(
        base: android.content.pm.PackageManager,
        state: GmsPackageState,
        intent: android.content.Intent?,
        flags: Int,
    ): android.content.pm.ResolveInfo? {
        syntheticServices(state, intent).firstOrNull()?.let { return it }
        // 容器里的应用（例如 microG 自己）会用它自己的 PackageManager 解析自己的 Service。
        // 宿主 PMS 不认识这些包，解析会落空 → 调用方（microG 的 chimera）退回 DummyService。
        // 这里直接读 guest APK 清单来解析，行为与真机一致。
        hostServicesFromArchive(base, state, intent).firstOrNull()?.let { return it }
        return runCatching { intent?.let { base.resolveService(it, flags) } }.getOrNull()
    }

    @JvmStatic
    fun getPackageUid(
        base: android.content.pm.PackageManager,
        state: GmsPackageState,
        name: String,
        flags: Int,
    ): Int {
        state.installed(name)?.let { return it.virtualUid }
        return base.getPackageUid(name, flags)
    }

    @JvmStatic
    fun getPackagesForUid(
        base: android.content.pm.PackageManager,
        state: GmsPackageState,
        uid: Int,
    ): Array<String> {
        val virtual = state.allInstances.filter { it.virtualUid == uid }.map { it.packageName }
        if (virtual.isNotEmpty()) return virtual.toTypedArray()
        // 关键补丁：容器内所有 guest 跑在**宿主进程**里，`Binder.getCallingUid()`
        // 拿到的就是宿主真实 UID，而不是我们给每个 guest 分配的 virtualUid。
        //
        // microG 的 `PackageUtils.getAndCheckPackage` 正是靠
        // `getPackagesForUid(callingUid).contains(packageName)` 来做身份校验的，
        // 对不上就抛：
        //   SecurityException: UID [10051] is not related to packageName
        //     [com.android.vending] (seems to be com.tony.opengbox)
        // 结果 Play Store 连 Phenotype/账号/下载任何 GMS 服务都拿不到，
        // 全部退化成 "API is not available on this device"。
        //
        // 所以宿主 UID 必须映射成"本宿主 + 全部容器包"——这和 GBox 的语义一致
        // （容器里所有 guest 共享宿主 uid）。
        if (uid == android.os.Process.myUid()) {
            val all = ArrayList<String>(state.containerApps.size + 1)
            state.containerApps.forEach { all.add(it.packageName) }
            runCatching { base.getPackagesForUid(uid) }.getOrNull()?.forEach { p ->
                if (!all.contains(p)) all.add(p)
            }
            if (all.isNotEmpty()) return all.toTypedArray()
        }
        return runCatching { base.getPackagesForUid(uid) }.getOrNull() ?: emptyArray()
    }

    // ---- 内部 ----

    private fun synthesize(state: GmsPackageState, name: String): PackageInfo? {
        val gms = state.installed(GmsPackageState.GMS_PACKAGE)

        if (name == GmsPackageState.GMS_PACKAGE && gms != null) {
            return GmsPackageSynthesizer.toPackageInfo(
                gms,
                versionCode = state.profile.reportedVersionCode,
                versionName = state.profile.reportedVersionName,
                asSystem = state.profile.reportSystemApp,
            )
        }

        if (state.reportTrio && name == GmsPackageState.GSF_PACKAGE && gms != null) {
            return GmsPackageSynthesizer.placeholderPackageInfo(
                name,
                state.profile.reportedVersionCode,
                state.profile.reportedVersionName,
                gms.apkPath,
            )
        }

        if (state.reportTrio && name == GmsPackageState.VENDING_PACKAGE) {
            state.installed(name)?.let { vending ->
                return GmsPackageSynthesizer.toPackageInfo(
                    vending,
                    versionCode = state.profile.playVersionCode,
                    versionName = state.profile.playVersionName,
                    asSystem = true,
                    updatedSystemApp = true,
                )
            }
        }

        state.installed(name)?.let { return GmsPackageSynthesizer.toPackageInfo(it) }
        return null
    }

    internal fun syntheticServices(
        state: GmsPackageState,
        intent: android.content.Intent?,
    ): List<android.content.pm.ResolveInfo> {
        val gms = state.installed(GmsPackageState.GMS_PACKAGE) ?: return emptyList()
        val action = intent?.action ?: intent?.component?.className ?: return emptyList()
        val className = SERVICE_ACTIONS.firstOrNull { it.first == action }?.second ?: return emptyList()

        val si = android.content.pm.ServiceInfo().apply {
            packageName = GmsPackageState.GMS_PACKAGE
            name = className
            exported = true
            enabled = true
            applicationInfo = GmsPackageSynthesizer.toApplicationInfo(gms, asSystem = true)
        }
        return listOf(android.content.pm.ResolveInfo().apply {
            serviceInfo = si
            isDefault = true
        })
    }

    private fun mergeByName(host: List<PackageInfo>, extra: List<PackageInfo>): List<PackageInfo> {
        val merged = LinkedHashMap<String, PackageInfo>()
        host.forEach { merged[it.packageName] = it }
        extra.forEach { merged[it.packageName] = it }
        return merged.values.toList()
    }

    private fun mergeResolve(
        host: List<android.content.pm.ResolveInfo>,
        extra: List<android.content.pm.ResolveInfo>,
    ): List<android.content.pm.ResolveInfo> {
        val seen = host.mapNotNull { it.serviceInfo?.let { s -> s.packageName + "/" + s.name } }.toMutableSet()
        val out = host.toMutableList()
        extra.forEach { r ->
            val key = r.serviceInfo?.let { s -> s.packageName + "/" + s.name }
            if (key != null && seen.add(key)) out.add(r)
        }
        return out
    }
}
