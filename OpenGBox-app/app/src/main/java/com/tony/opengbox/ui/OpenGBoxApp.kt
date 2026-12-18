package com.tony.opengbox.ui

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.storage.AppSettings
import com.tony.opengbox.ui.about.AboutScreen
import com.tony.opengbox.ui.detail.AppDetailSheet
import com.tony.opengbox.ui.home.HomeScreen
import com.tony.opengbox.ui.home.HomeViewModel
import com.tony.opengbox.ui.home.MessageEffect
import com.tony.opengbox.ui.settings.SettingsScreen

/** 应用骨架：底部导航（首页 / 设置）+ 详情弹层 + 关于页。 */
@Composable
fun OpenGBoxApp(
    themeMode: AppSettings.ThemeMode,
    appVersion: String,
    pendingApk: android.net.Uri? = null,
    onPendingApkConsumed: () -> Unit = {},
    onThemeModeChange: (AppSettings.ThemeMode) -> Unit,
) {
    val vm: HomeViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val engine = remember { com.tony.opengbox.core.ContainerEngine.get(context) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, vm) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) vm.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var integrityStrategy by remember {
        mutableStateOf(com.tony.opengbox.core.engine.gms.proxy.IntegrityStrategy.from(engine.integrity.settings.strategy.id))
    }
    var integrityEndpoint by remember { mutableStateOf(engine.integrity.settings.remoteEndpoint) }
    var deviceProfile by remember { mutableStateOf(engine.deviceProfile()) }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<InstalledApp?>(null) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showPresets by rememberSaveable { mutableStateOf(false) }
    var showAccessibility by rememberSaveable { mutableStateOf(false) }
    var showImport by rememberSaveable { mutableStateOf(false) }

    val pickApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            vm.install(uri)
        }
    }

    MessageEffect(state.message, snackbar, vm::consumeMessage)

    // 首次使用引导：走完（或跳过）之前不显示主界面
    val settings = remember { AppSettings(context) }
    var onboardingDone by rememberSaveable { mutableStateOf(settings.onboardingCompleted) }
    if (!onboardingDone) {
        com.tony.opengbox.ui.onboarding.OnboardingScreen(
            appVersion = appVersion,
            onFinish = {
                onboardingDone = true
                vm.refresh()
            },
            onImportApk = { pickApk.launch(INSTALL_MIMES) },
        )
        return
    }

    // 从系统"打开方式"进来的 APK
    androidx.compose.runtime.LaunchedEffect(pendingApk) {
        if (pendingApk != null) {
            vm.install(pendingApk)
            onPendingApkConsumed()
        }
    }

    if (showAbout) {
        AboutScreen(version = appVersion, onBack = { showAbout = false })
        return
    }

    if (showAccessibility) {
        com.tony.opengbox.ui.access.AccessibilityScreen(onBack = { showAccessibility = false })
        return
    }

    if (showPresets) {
        com.tony.opengbox.ui.preset.PresetScreen(onBack = {
            showPresets = false
            vm.refresh()
        })
        return
    }

    val bottomBar: @Composable () -> Unit = {
        NavigationBar {
            NavigationBarItem(
                selected = tab == 0,
                onClick = { tab = 0 },
                icon = { Icon(Icons.Outlined.Home, contentDescription = null) },
                label = { Text("首页") },
            )
            NavigationBarItem(
                selected = tab == 1,
                onClick = { tab = 1 },
                icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                label = { Text("设置") },
            )
        }
    }

    when (tab) {
        0 -> HomeScreen(
            state = state,
            snackbarHostState = snackbar,
            onQueryChange = vm::onQueryChange,
            onAddClick = { pickApk.launch(INSTALL_MIMES) },
            onImportClick = {
                vm.loadHostApps()
                showImport = true
            },
            onAppClick = { detail = it },
            onPresetsClick = { showPresets = true },
            onRetryProvision = vm::provisionBundled,
            bottomBar = bottomBar,
        )

        else -> SettingsScreen(
            themeMode = themeMode,
            gmsStatus = state.gms,
            usedBytes = state.usedBytes,
            appVersion = appVersion,
            integrityStrategy = integrityStrategy,
            integrityEndpoint = integrityEndpoint,
            deviceProfile = deviceProfile,
            onThemeModeChange = onThemeModeChange,
            onIntegrityChange = { strategy, endpoint ->
                integrityStrategy = strategy
                integrityEndpoint = endpoint
                engine.integrity.settings.strategy = strategy
                engine.integrity.settings.remoteEndpoint = endpoint
            },
            onSaveProfile = { profile ->
                deviceProfile = profile
                engine.saveDeviceProfile(profile)
            },
            onPresetsClick = { showPresets = true },
            onAccessibilityClick = { showAccessibility = true },
            onAboutClick = { showAbout = true },
            bottomBar = bottomBar,
        )
    }

    detail?.let { app ->
        val antiStore = remember(app.packageName) {
            com.tony.opengbox.core.engine.utils.antidetect.AntiDetectStore(context)
        }
        var antiConfig by remember(app.packageName) { mutableStateOf(antiStore.get(app.packageName)) }

        AppDetailSheet(
            app = app,
            localeStore = engine.guestLocales,
            onDismiss = { detail = null },
            onLaunch = {
                vm.launch(app)
                detail = null
            },
            onUninstall = {
                vm.uninstall(app) { detail = null }
            },
            onClone = { vm.cloneInstance(app) },
            onAddShortcut = { vm.addShortcut(app) },
            onScanIntegrity = { vm.scanIntegrity(app) },
            antiDetect = antiConfig,
            onAntiDetectChange = { newConfig ->
                antiConfig = newConfig
                antiStore.set(app.packageName, newConfig)
            },
        )
    }

    state.integrityReport?.let { report ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { vm.consumeIntegrityReport() },
            title = { Text("完整性校验检测") },
            text = {
                androidx.compose.foundation.layout.Column {
                    Text("包名：${report.packageName}")
                    androidx.compose.foundation.layout.Spacer(Modifier.padding(4.dp))
                    Text(
                        text = report.summary(),
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    )
                    if (report.findings.isNotEmpty()) {
                        androidx.compose.foundation.layout.Spacer(Modifier.padding(6.dp))
                        report.findings.forEach { f ->
                            Text(
                                text = "· ${f.api.label}：命中 ${f.hits} 处\n   ${f.api.note}",
                                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { vm.consumeIntegrityReport() }) {
                    Text("知道了")
                }
            },
        )
    }

    if (showImport) {
        com.tony.opengbox.ui.importsheets.HostImportSheet(
            apps = state.hostApps,
            loading = state.loadingHostApps,
            importing = state.installing,
            onImport = vm::importHost,
            onDismiss = { showImport = false },
        )
    }
}

private const val APK_MIME = "application/vnd.android.package-archive"

/**
 * 文件选择器要能选到容器格式。
 *
 * `.apks` / `.xapk` / `.apkm` / `.apkx` 在系统眼里都是普通 ZIP，MIME 是
 * `application/zip` 或 `application/octet-stream`；只给 APK 的 MIME 会选不中它们。
 * 放开 octet-stream 的代价是选择器里能选任意文件，但校验在
 * BundleExtractor / ApkInspector 里做，选错会得到明确报错。
 */
private val INSTALL_MIMES = arrayOf(
    APK_MIME,
    "application/zip",
    "application/x-zip-compressed",
    "application/octet-stream",
)
