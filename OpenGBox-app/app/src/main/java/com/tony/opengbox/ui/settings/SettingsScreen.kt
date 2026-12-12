package com.tony.opengbox.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Accessibility
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shop
import androidx.compose.material.icons.outlined.Shortcut
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.tony.opengbox.core.engine.model.DeviceProfileCatalog
import com.tony.opengbox.core.engine.model.GmsStatus
import com.tony.opengbox.core.engine.utils.formatSize
import com.tony.opengbox.core.storage.AppSettings

/**
 * 设置页。
 *
 * 布局原则：**根页面只放"能改的东西"和"要跳转的入口"**，
 * 运行期状态、诊断快照这类只读长文本都收进二级页
 * （[EngineSettingsScreen] / [IntegritySettingsScreen]），
 * 免得一屏里既有开关又有一堆日志，滚动起来找不到重点。
 *
 * 二级页用页面内状态切换，不引入额外导航依赖：
 * 这些页面只在设置里使用，且返回栈只有一层。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    themeMode: AppSettings.ThemeMode,
    gmsStatus: GmsStatus?,
    usedBytes: Long,
    appVersion: String,
    integrityStrategy: com.tony.opengbox.core.engine.gms.proxy.IntegrityStrategy,
    integrityEndpoint: String,
    deviceProfile: com.tony.opengbox.core.engine.model.DeviceProfile,
    onThemeModeChange: (AppSettings.ThemeMode) -> Unit,
    onIntegrityChange: (com.tony.opengbox.core.engine.gms.proxy.IntegrityStrategy, String) -> Unit,
    onSaveProfile: (com.tony.opengbox.core.engine.model.DeviceProfile) -> Unit,
    onPresetsClick: () -> Unit,
    onAccessibilityClick: () -> Unit = {},
    onAboutClick: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val engine = remember { com.tony.opengbox.core.ContainerEngine.get(context) }

    // 0 = 根页面，1 = 容器引擎，2 = 完整性与反检测，3 = Google 账号（对应 GBox 的账号管理页）
    var page by rememberSaveable { mutableStateOf(0) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showProfileDialog by remember { mutableStateOf(false) }

    var accountCount by remember { mutableStateOf(engine.accounts.count()) }
    // 容器里的 Google 账号（GBox 的设置里也有一页这个，见 core/account/GoogleAccountCenter）
    var accountSummary by remember {
        mutableStateOf(
            com.tony.opengbox.core.account.GoogleAccountCenter
                .summary(engine.containerAccounts),
        )
    }
    var rewriteIdentity by remember { mutableStateOf(engine.integrity.settings.rewriteIdentity) }
    var hookStatus by remember { mutableStateOf(engine.frameworkHookStatus()) }
    var accountHook by remember { mutableStateOf(engine.accountHookStatus()) }
    var notificationHook by remember { mutableStateOf(engine.notificationHookStatus()) }

    // 框架 Hook 的安装结果是**本进程内存态**：冷启动后必然为空。
    // 之前只在「点一下」或打开容器页时才安装，导致每次进设置都先显示"未安装"，
    // 看着像是引擎缺失。进入设置时自动装一次，状态才是真实的。
    var hookInstalling by remember { mutableStateOf(hookStatus == null) }
    LaunchedEffect(Unit) {
        if (engine.frameworkHookStatus() == null) {
            hookInstalling = true
            withContext(Dispatchers.IO) {
                runCatching { engine.installFrameworkHooks() }
            }
            hookStatus = engine.frameworkHookStatus()
            accountHook = engine.accountHookStatus()
            notificationHook = engine.notificationHookStatus()
            hookInstalling = false
        }
    }
    val pushStatus = remember { engine.pushStatus() }
    var overlayGranted by remember {
        mutableStateOf(com.tony.opengbox.core.engine.extension.overlay.OverlaySupport.status(context).granted)
    }
    var dockRunning by remember {
        mutableStateOf(com.tony.opengbox.core.engine.extension.overlay.FloatingDockService.isRunning())
    }
    var accessibilityEnabled by remember {
        mutableStateOf(com.tony.opengbox.core.engine.extension.access.AccessibilitySupport.isEnabled(context))
    }

    // ---- 容器行为（伪造开关 / 坐标 / 安装权限）----
    val appSettings = remember { AppSettings(context) }
    var spoofLocation by remember { mutableStateOf(appSettings.spoofLocation) }
    var spoofTelephony by remember { mutableStateOf(appSettings.spoofTelephony) }
    var spoofWifi by remember { mutableStateOf(appSettings.spoofWifi) }
    var spoofStorage by remember { mutableStateOf(appSettings.spoofStorage) }
    var spoofConnectivity by remember { mutableStateOf(appSettings.spoofConnectivity) }
    var spoofClipboard by remember { mutableStateOf(appSettings.spoofClipboard) }
    var spoofBluetooth by remember { mutableStateOf(appSettings.spoofBluetooth) }
    var spoofShortcut by remember { mutableStateOf(appSettings.spoofShortcut) }
    var spoofLat by remember { mutableStateOf(appSettings.spoofLatitude) }
    var spoofLon by remember { mutableStateOf(appSettings.spoofLongitude) }
    var showSpoofLocationDialog by remember { mutableStateOf(false) }
    var installUnknownAllowed by remember {
        mutableStateOf(com.tony.opengbox.core.update.UpdateInstaller(context).canInstallPackages())
    }

    // 从系统设置页回来（悬浮窗 / 安装未知应用 / 无障碍）要立刻反映真实状态
    val lifecycleOwner = LocalLifecycleOwner.current
    var permTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner, permTick) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayGranted =
                    com.tony.opengbox.core.engine.extension.overlay.OverlaySupport.status(context).granted
                accessibilityEnabled =
                    com.tony.opengbox.core.engine.extension.access.AccessibilitySupport.isEnabled(context)
                installUnknownAllowed =
                    com.tony.opengbox.core.update.UpdateInstaller(context).canInstallPackages()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hookLine = when {
        hookInstalling -> "正在接管…"
        hookStatus == null -> "未接管（点此重试）"
        hookStatus!!.installed -> "${hookStatus!!.target} 已接管"
        else -> "不可用：${hookStatus!!.note}"
    }
    val overlayNote = when {
        !overlayGranted -> "未授权：点一下去系统设置开启（容器内应用的悬浮窗也依赖它）"
        dockRunning -> "悬浮球运行中：点一下停止"
        else -> "已授权：点一下显示悬浮球"
    }
    val accessibilityNote = if (accessibilityEnabled) {
        "已启用：容器内应用的无障碍查询会经由宿主代理"
    } else {
        "未启用：点一下去系统设置开启"
    }
    val requestAccounts = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) accountCount = engine.accounts.count()
    }

    // 滚动状态放在 when 之外：切到二级页再返回时，根页面停在原来的位置，
    // 而不是跳回顶部重新找刚才点的那一项。
    val rootScroll = rememberScrollState()

    when (page) {
        1 -> EngineSettingsScreen(
            engine = engine,
            hookLine = hookLine,
            accountHook = accountHook,
            notificationHook = notificationHook,
            onRefresh = {
                engine.installFrameworkHooks()
                hookStatus = engine.frameworkHookStatus()
                accountHook = engine.accountHookStatus()
                notificationHook = engine.notificationHookStatus()
            },
            onBack = { page = 0 },
        )

        2 -> IntegritySettingsScreen(
            strategy = integrityStrategy,
            endpoint = integrityEndpoint,
            rewriteIdentity = rewriteIdentity,
            pushNote = pushStatus.note,
            onStrategyChange = onIntegrityChange,
            onRewriteIdentityChange = {
                rewriteIdentity = it
                engine.integrity.settings.rewriteIdentity = it
            },
            onBack = { page = 0 },
        )

        3 -> GoogleAccountsScreen(
            engine = engine,
            onBack = {
                accountSummary =
                    com.tony.opengbox.core.account.GoogleAccountCenter.summary(engine.containerAccounts)
                accountCount = engine.accounts.count()
                page = 0
            },
            onChanged = {
                accountSummary =
                    com.tony.opengbox.core.account.GoogleAccountCenter.summary(engine.containerAccounts)
                accountCount = engine.accounts.count()
            },
        )

        else -> Scaffold(
            topBar = { TopAppBar(title = { Text("设置") }) },
            bottomBar = bottomBar,
        ) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .verticalScroll(rootScroll),
            ) {
                // ---- 外观 ----
                SectionTitle("外观")
                SettingsItem(
                    icon = Icons.Outlined.Palette,
                    title = "主题",
                    summary = themeMode.label(),
                    chevron = true,
                    onClick = { showThemeDialog = true },
                )
                Note("Android 12 及以上会使用系统动态取色（Material You）。")

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                // ---- 运行环境 ----
                SectionTitle("运行环境")
                SettingsItem(
                    icon = Icons.Outlined.Android,
                    title = "GMS 环境",
                    summary = when (gmsStatus?.kind) {
                        GmsStatus.Kind.CONTAINER ->
                            "microG ${gmsStatus.versionName}（容器内自带，版本码 ${gmsStatus.versionCode}）"

                        GmsStatus.Kind.MICROG -> "microG ${gmsStatus.versionName}（版本码 ${gmsStatus.versionCode}）"
                        GmsStatus.Kind.GOOGLE -> "官方 GMS ${gmsStatus.versionName}"
                        GmsStatus.Kind.NONE, null -> "未检测到 GMS（容器内应用将无法使用 Google 服务）"
                    },
                    trailing = {
                        TextButton(onClick = {
                            context.startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("https://github.com/microg/GmsCore/releases"),
                                )
                            )
                        }) { Text("获取") }
                    },
                )

                SettingsItem(
                    icon = Icons.Outlined.Android,
                    title = "microG 组件",
                    summary = "从官方 Release 下载并安装到容器",
                    chevron = true,
                    onClick = onPresetsClick,
                )

                SettingsItem(
                    icon = Icons.Outlined.AccountCircle,
                    title = "Google 账号",
                    summary = accountSummary,
                    chevron = true,
                    onClick = { page = 3 },
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                // ---- 容器与安全（二级页入口）----
                SectionTitle("容器与安全")
                SettingsItem(
                    icon = Icons.Outlined.Extension,
                    title = "容器引擎",
                    summary = hookLine,
                    chevron = true,
                    onClick = { page = 1 },
                )

                SettingsItem(
                    icon = Icons.Outlined.Security,
                    title = "完整性与反检测",
                    summary = integrityStrategy.title +
                        if (rewriteIdentity) " · 身份自洽已开" else "",
                    chevron = true,
                    onClick = { page = 2 },
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                // ---- 扩展 ----
                SectionTitle("扩展")
                SettingsItem(
                    icon = Icons.Outlined.Layers,
                    title = "悬浮球 / 悬浮窗权限",
                    summary = overlayNote,
                    onClick = {
                        if (!overlayGranted) {
                            runCatching {
                                context.startActivity(
                                    com.tony.opengbox.core.engine.extension.overlay.OverlaySupport
                                        .requestIntent(context)
                                )
                            }
                        } else {
                            if (dockRunning) {
                                com.tony.opengbox.core.engine.extension.overlay.FloatingDockService.stop(context)
                            } else {
                                com.tony.opengbox.core.engine.extension.overlay.FloatingDockService.start(context)
                            }
                            dockRunning =
                                com.tony.opengbox.core.engine.extension.overlay.FloatingDockService.isRunning()
                        }
                    },
                )

                SettingsItem(
                    icon = Icons.Outlined.Accessibility,
                    title = "无障碍代理",
                    summary = accessibilityNote,
                    chevron = true,
                    onClick = onAccessibilityClick,
                )

                SettingsItem(
                    icon = Icons.Outlined.InstallMobile,
                    title = "安装未知应用",
                    summary = if (installUnknownAllowed) {
                        "已允许：应用内自更新可以直接拉起系统安装器"
                    } else {
                        "未允许：自更新下载完成后需要先授权（点一下去设置）"
                    },
                    trailing = if (installUnknownAllowed) null else {
                        {
                            TextButton(onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                                            .setData(Uri.parse("package:${context.packageName}")),
                                    )
                                }
                            }) { Text("去授权") }
                        }
                    },
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                // ---- 容器行为：伪造开关 ----
                SectionTitle("容器内伪造")
                SettingsItem(
                    icon = Icons.Outlined.Place,
                    title = "位置伪造",
                    summary = if (spoofLocation) {
                        "容器内应用拿到的是下面的假坐标（下次进入容器生效）"
                    } else {
                        "已关闭：容器内应用会看到宿主的真实位置"
                    },
                    trailing = {
                        Switch(
                            checked = spoofLocation,
                            onCheckedChange = {
                                spoofLocation = it
                                appSettings.spoofLocation = it
                            },
                        )
                    },
                )
                SettingsItem(
                    icon = Icons.Outlined.SimCard,
                    title = "运营商伪造",
                    summary = if (spoofTelephony) {
                        "运营商/IMEI/IMSI 按包名派生（无 SIM 设备也能给出合法值）"
                    } else {
                        "已关闭：容器内应用看到宿主真实的运营商与设备号"
                    },
                    trailing = {
                        Switch(
                            checked = spoofTelephony,
                            onCheckedChange = {
                                spoofTelephony = it
                                appSettings.spoofTelephony = it
                            },
                        )
                    },
                )
                SettingsItem(
                    icon = Icons.Outlined.Wifi,
                    title = "WiFi 隔离",
                    summary = if (spoofWifi) {
                        "扫描结果与已保存网络返回空（SSID 仍来自宿主）"
                    } else {
                        "已关闭：容器内应用能看到真实的周边网络列表"
                    },
                    trailing = {
                        Switch(
                            checked = spoofWifi,
                            onCheckedChange = {
                                spoofWifi = it
                                appSettings.spoofWifi = it
                            },
                        )
                    },
                )
                SettingsItem(
                    icon = Icons.Outlined.Wifi,
                    title = "网络状态隔离",
                    summary = if (spoofConnectivity) {
                        "抹掉 SSID（extraInfo）、网络枚举只留活动网络；在线状态照实"
                    } else {
                        "已关闭：容器内应用能看到宿主的网络细节（含 WiFi SSID）"
                    },
                    trailing = {
                        Switch(
                            checked = spoofConnectivity,
                            onCheckedChange = {
                                spoofConnectivity = it
                                appSettings.spoofConnectivity = it
                            },
                        )
                    },
                )
                SettingsItem(
                    icon = Icons.Outlined.ContentPaste,
                    title = "剪贴板隔离",
                    summary = if (spoofClipboard) {
                        "容器内独立剪贴板：容器里复制的内容不会出现在宿主，也读不到宿主剪贴板"
                    } else {
                        "已关闭：容器与宿主共用系统剪贴板"
                    },
                    trailing = {
                        Switch(
                            checked = spoofClipboard,
                            onCheckedChange = {
                                spoofClipboard = it
                                appSettings.spoofClipboard = it
                            },
                        )
                    },
                )
                SettingsItem(
                    icon = Icons.Outlined.Storage,
                    title = "存储容量伪造",
                    summary = if (spoofStorage) {
                        "按容器配额报容量（StatFs 类查询仍是真实磁盘）"
                    } else {
                        "已关闭：容器内应用看到整机的总容量与剩余"
                    },
                    trailing = {
                        Switch(
                            checked = spoofStorage,
                            onCheckedChange = {
                                spoofStorage = it
                                appSettings.spoofStorage = it
                            },
                        )
                    },
                )
                SettingsItem(
                    icon = Icons.Outlined.Bluetooth,
                    title = "蓝牙隔离",
                    summary = if (spoofBluetooth) {
                        "已配对/已连接设备返回空；蓝牙开关状态照实"
                    } else {
                        "已关闭：容器内应用能看到宿主已配对的耳机/手表等设备"
                    },
                    trailing = {
                        Switch(
                            checked = spoofBluetooth,
                            onCheckedChange = {
                                spoofBluetooth = it
                                appSettings.spoofBluetooth = it
                            },
                        )
                    },
                )
                SettingsItem(
                    icon = Icons.Outlined.Shortcut,
                    title = "快捷方式隔离",
                    summary = if (spoofShortcut) {
                        "建快捷方式不再被系统拒绝（桌面不会真的多出图标）；列表返回空"
                    } else {
                        "已关闭：容器内应用能读到宿主上的快捷方式"
                    },
                    trailing = {
                        Switch(
                            checked = spoofShortcut,
                            onCheckedChange = {
                                spoofShortcut = it
                                appSettings.spoofShortcut = it
                            },
                        )
                    },
                )
                SettingsItem(
                    icon = Icons.Outlined.Place,
                    title = "假坐标",
                    summary = "%.6f, %.6f".format(spoofLat, spoofLon),
                    chevron = true,
                    onClick = { showSpoofLocationDialog = true },
                )
                Note("伪造在容器进程启动时安装；切换开关后重新进入容器内的应用即生效。")

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                // ---- 设备 ----
                SectionTitle("设备信息")
                SettingsItem(
                    icon = Icons.Outlined.PhoneAndroid,
                    title = "机型 / 地区",
                    summary = "${deviceProfile.model.ifBlank { "跟随本机" }} · " +
                        "${deviceProfile.locale} · ${deviceProfile.timezone}",
                    chevron = true,
                    onClick = { showProfileDialog = true },
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                // ---- 关于 ----
                SectionTitle("关于")
                SettingsItem(
                    icon = Icons.Outlined.Info,
                    title = "OpenGBox",
                    summary = "版本 $appVersion",
                    chevron = true,
                    onClick = onAboutClick,
                )
                SettingsItem(
                    icon = Icons.Outlined.Storage,
                    title = "容器占用",
                    summary = formatSize(usedBytes),
                )

                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showThemeDialog) {
        AlertDialog(
            onDismissRequest = { showThemeDialog = false },
            title = { Text("主题") },
            text = {
                Column {
                    AppSettings.ThemeMode.entries.forEach { mode ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onThemeModeChange(mode)
                                    showThemeDialog = false
                                }
                                .padding(vertical = 8.dp),
                        ) {
                            RadioButton(
                                selected = mode == themeMode,
                                onClick = {
                                    onThemeModeChange(mode)
                                    showThemeDialog = false
                                },
                            )
                            Text(mode.label(), modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showThemeDialog = false }) { Text("完成") }
            },
        )
    }

    if (showSpoofLocationDialog) {
        var latDraft by remember(spoofLat) { mutableStateOf(spoofLat.toString()) }
        var lonDraft by remember(spoofLon) { mutableStateOf(spoofLon.toString()) }

        AlertDialog(
            onDismissRequest = { showSpoofLocationDialog = false },
            title = { Text("假坐标") },
            text = {
                Column {
                    OutlinedTextField(
                        value = latDraft,
                        onValueChange = { latDraft = it },
                        singleLine = true,
                        label = { Text("纬度（-90 ~ 90）") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = lonDraft,
                        onValueChange = { lonDraft = it },
                        singleLine = true,
                        label = { Text("经度（-180 ~ 180）") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                    Row(modifier = Modifier.padding(top = 4.dp)) {
                        listOf(
                            "北京" to (39.908722f to 116.397499f),
                            "上海" to (31.230416f to 121.473701f),
                            "深圳" to (22.543099f to 114.057868f),
                        ).forEach { (label, coords) ->
                            TextButton(onClick = {
                                latDraft = coords.first.toString()
                                lonDraft = coords.second.toString()
                            }) { Text(label) }
                        }
                    }
                    Text(
                        text = "默认北京。改完重新进入容器内的应用生效；容器内应用读到的 provider 一律为已启用。",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val lat = latDraft.trim().toFloatOrNull()?.coerceIn(-90f, 90f) ?: spoofLat
                    val lon = lonDraft.trim().toFloatOrNull()?.coerceIn(-180f, 180f) ?: spoofLon
                    spoofLat = lat
                    spoofLon = lon
                    appSettings.spoofLatitude = lat
                    appSettings.spoofLongitude = lon
                    showSpoofLocationDialog = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showSpoofLocationDialog = false }) { Text("取消") }
            },
        )
    }

    if (showProfileDialog) {
        var modelDraft by remember(deviceProfile.model) { mutableStateOf(deviceProfile.model) }
        var localeDraft by remember(deviceProfile.locale) { mutableStateOf(deviceProfile.locale) }

        AlertDialog(
            onDismissRequest = { showProfileDialog = false },
            title = { Text("机型 / 地区") },
            text = {
                Column {
                    Text(
                        text = "内置机型模板（写入容器进程的 Build.*）",
                        style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                    )
                    Column(modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                        DeviceProfileCatalog.PRESETS.forEach { preset ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSaveProfile(preset)
                                        showProfileDialog = false
                                    }
                                    .padding(vertical = 4.dp),
                            ) {
                                RadioButton(
                                    selected = deviceProfile.id == preset.id,
                                    onClick = {
                                        onSaveProfile(preset)
                                        showProfileDialog = false
                                    },
                                )
                                Column(modifier = Modifier.padding(start = 8.dp)) {
                                    Text(preset.label, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
                                    Text(
                                        text = "${preset.brand} ${preset.model} · Android ${preset.release}",
                                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSaveProfile(
                                        com.tony.opengbox.core.engine.model.DeviceProfile.default(),
                                    )
                                    showProfileDialog = false
                                }
                                .padding(vertical = 4.dp),
                        ) {
                            RadioButton(
                                selected = deviceProfile.id == "default",
                                onClick = {
                                    onSaveProfile(com.tony.opengbox.core.engine.model.DeviceProfile.default())
                                    showProfileDialog = false
                                },
                            )
                            Text("跟随本机（不伪装机型）", modifier = Modifier.padding(start = 8.dp))
                        }
                    }

                    Text(
                        text = "或手填：",
                        style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    OutlinedTextField(
                        value = modelDraft,
                        onValueChange = { modelDraft = it },
                        singleLine = true,
                        label = { Text("机型名称（如 Pixel 8）") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = localeDraft,
                        onValueChange = { localeDraft = it },
                        singleLine = true,
                        label = { Text("地区（如 en-US / zh-CN）") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                    Text(
                        text = "留空或保持默认即\"跟随本机\"。Locale 会注入到容器内应用；" +
                            "Build.* 与系统属性的完整伪装需要 native 层。",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onSaveProfile(
                        deviceProfile.copy(
                            model = modelDraft.trim(),
                            label = modelDraft.trim().ifBlank { deviceProfile.label },
                            locale = localeDraft.trim().ifBlank { deviceProfile.locale },
                        )
                    )
                    showProfileDialog = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showProfileDialog = false }) { Text("取消") }
            },
        )
    }
}

private fun AppSettings.ThemeMode.label(): String = when (this) {
    AppSettings.ThemeMode.SYSTEM -> "跟随系统"
    AppSettings.ThemeMode.LIGHT -> "浅色"
    AppSettings.ThemeMode.DARK -> "深色"
}
