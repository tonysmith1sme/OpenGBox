package com.tony.opengbox.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Accessibility
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shop
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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
    onStoreClick: () -> Unit = {},
    onAccessibilityClick: () -> Unit = {},
    onAboutClick: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val engine = remember { com.tony.opengbox.core.ContainerEngine.get(context) }

    // 0 = 根页面，1 = 容器引擎，2 = 完整性与反检测
    var page by rememberSaveable { mutableStateOf(0) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showProfileDialog by remember { mutableStateOf(false) }

    var accountCount by remember { mutableStateOf(engine.accounts.count()) }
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
                    icon = Icons.Outlined.Shop,
                    title = "商店管线",
                    summary = "目录 JSON → 下载 → 装进容器（支持 split APK 与 OBB）",
                    chevron = true,
                    onClick = onStoreClick,
                )

                SettingsItem(
                    icon = Icons.Outlined.AccountCircle,
                    title = "Google 账号",
                    summary = when {
                        !engine.accounts.hasPermission() -> "未授权读取账号"
                        accountCount == 0 -> "未找到 com.google 账号"
                        else -> "$accountCount 个账号（账号桥已就绪）"
                    },
                    trailing = if (!engine.accounts.hasPermission()) {
                        {
                            TextButton(onClick = {
                                requestAccounts.launch(android.Manifest.permission.GET_ACCOUNTS)
                            }) { Text("授权") }
                        }
                    } else {
                        null
                    },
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

    if (showProfileDialog) {
        var modelDraft by remember(deviceProfile.model) { mutableStateOf(deviceProfile.model) }
        var localeDraft by remember(deviceProfile.locale) { mutableStateOf(deviceProfile.locale) }

        AlertDialog(
            onDismissRequest = { showProfileDialog = false },
            title = { Text("机型 / 地区") },
            text = {
                Column {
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
