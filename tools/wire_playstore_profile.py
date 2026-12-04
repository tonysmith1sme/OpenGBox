import io

# ---------- 1) GmsProfile 加 Play Store 版本 ----------
P1 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\model\Gms.kt'
s1 = io.open(P1, encoding='utf-8').read()
old1 = '''    val reportedVersionCode: Long = 2_509_520_00L,
    val reportedVersionName: String = "25.09.52",
    val reportSystemApp: Boolean = true,'''
new1 = '''    val reportedVersionCode: Long = 2_509_520_00L,
    val reportedVersionName: String = "25.09.52",
    val reportSystemApp: Boolean = true,
    /**
     * Play Store 对外报的版本。
     *
     * 不报这个的话，容器里 `com.android.vending` 会暴露 microG 伴侣的真实版本
     * `0.3.18.40226-hw` —— 一个 `FLAG_SYSTEM` 的系统级商店却是 0.x 版本，自相矛盾。
     */
    val playVersionCode: Long = 84_132_800L,
    val playVersionName: String = "41.3.28",'''
assert old1 in s1
s1 = s1.replace(old1, new1, 1)
io.open(P1, 'w', encoding='utf-8', newline='\n').write(s1)
print('GmsProfile: play 版本已加入')

# ---------- 2) GmsResolver：vending 用 profile 版本 + FLAG_UPDATED_SYSTEM_APP ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\compat\GmsResolver.kt'
s2 = io.open(P2, encoding='utf-8').read()

old2 = '''    fun toApplicationInfo(app: InstalledApp, asSystem: Boolean): ApplicationInfo =
        ApplicationInfo().apply {
            packageName = app.packageName
            name = app.packageName
            sourceDir = app.apkPath
            publicSourceDir = app.apkPath
            dataDir = ""
            targetSdkVersion = app.targetSdk
            minSdkVersion = app.minSdk
            enabled = true
            flags = if (asSystem) flags or ApplicationInfo.FLAG_SYSTEM else flags
        }'''
new2 = '''    fun toApplicationInfo(
        app: InstalledApp,
        asSystem: Boolean,
        updatedSystemApp: Boolean = false,
    ): ApplicationInfo =
        ApplicationInfo().apply {
            packageName = app.packageName
            name = app.packageName
            sourceDir = app.apkPath
            publicSourceDir = app.apkPath
            dataDir = ""
            targetSdkVersion = app.targetSdk
            minSdkVersion = app.minSdk
            enabled = true
            if (asSystem) flags = flags or ApplicationInfo.FLAG_SYSTEM
            // 系统预装但被商店更新过的应用（真正的 Play Store 就是这种状态）
            if (updatedSystemApp) flags = flags or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        }'''
assert old2 in s2
s2 = s2.replace(old2, new2, 1)

old3 = '''    fun toPackageInfo(
        app: InstalledApp,
        versionCode: Long = app.versionCode,
        versionName: String = app.versionName,
        asSystem: Boolean = false,
    ): PackageInfo =
        PackageInfo().apply {
            packageName = app.packageName
            this.versionCode = versionCode.toInt()
            this.versionName = versionName
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                this.longVersionCode = versionCode
            }
            applicationInfo = toApplicationInfo(app, asSystem)
        }'''
new3 = '''    fun toPackageInfo(
        app: InstalledApp,
        versionCode: Long = app.versionCode,
        versionName: String = app.versionName,
        asSystem: Boolean = false,
        updatedSystemApp: Boolean = false,
    ): PackageInfo =
        PackageInfo().apply {
            packageName = app.packageName
            this.versionCode = versionCode.toInt()
            this.versionName = versionName
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                this.longVersionCode = versionCode
            }
            applicationInfo = toApplicationInfo(app, asSystem, updatedSystemApp)
        }'''
assert old3 in s2
s2 = s2.replace(old3, new3, 1)

old4 = '''        if (state.reportTrio && name == GmsPackageState.VENDING_PACKAGE) {
            state.installed(name)?.let { return GmsPackageSynthesizer.toPackageInfo(it, asSystem = true) }
        }'''
new4 = '''        if (state.reportTrio && name == GmsPackageState.VENDING_PACKAGE) {
            state.installed(name)?.let { vending ->
                return GmsPackageSynthesizer.toPackageInfo(
                    vending,
                    versionCode = state.profile.playVersionCode,
                    versionName = state.profile.playVersionName,
                    asSystem = true,
                    updatedSystemApp = true,
                )
            }
        }'''
assert old4 in s2
s2 = s2.replace(old4, new4, 1)

io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('GmsResolver: vending 版本/flag 已伪装')
