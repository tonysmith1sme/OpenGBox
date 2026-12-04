package com.tony.opengbox.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.DeveloperBoard
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Shop
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Switch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tony.opengbox.core.engine.model.GmsStatus
import com.tony.opengbox.core.storage.AppSettings
import com.tony.opengbox.core.engine.utils.formatSize
import com.tony.opengbox.core.engine.proxy.*

/**
 * 设置页：外观 / 运行环境 / 存储 / 关于。
 * 布局沿用 GBox 的"分组列表"习惯，组件全部使用 Material 3 官方组件。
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
    var showThemeDialog by remember { mutableStateOf(false) }
    var showIntegrityDialog by remember { mutableStateOf(false) }
    var showProfileDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val engine = com.tony.opengbox.core.ContainerEngine.get(context)
    var accountCount by remember { mutableStateOf(engine.accounts.count()) }
    var rewriteIdentity by remember { mutableStateOf(engine.integrity.settings.rewriteIdentity) }
    var hookStatus by remember { mutableStateOf(engine.frameworkHookStatus()) }
    var accountHook by remember { mutableStateOf(engine.accountHookStatus()) }
    var notificationHook by remember { mutableStateOf(engine.notificationHookStatus()) }
    val pushStatus = remember { engine.pushStatus() }
    var overlayGranted by remember { mutableStateOf(com.tony.opengbox.core.engine.extension.overlay.OverlaySupport.status(context).granted) }
    var dockRunning by remember { mutableStateOf(com.tony.opengbox.core.engine.extension.overlay.FloatingDockService.isRunning()) }
    var accessibilityEnabled by remember { mutableStateOf(com.tony.opengbox.core.engine.extension.access.AccessibilitySupport.isEnabled(context)) }
    val overlayNote = remember(overlayGranted, dockRunning) {
        if (!overlayGranted) "未授权：点一下去系统设置开启（容器内应用的悬浮窗也依赖它）"
        else if (dockRunning) "悬浮球运行中：点一下停止"
        else "已授权：点一下显示悬浮球"
    }
    val accessibilityNote = remember(accessibilityEnabled) {
        if (accessibilityEnabled) "已启用：容器内应用的无障碍查询会经由宿主代理"
        else "未启用：点一下去系统设置开启"
    }
    val requestAccounts = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) accountCount = engine.accounts.count()
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("设置") }) },
        bottomBar = bottomBar,
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            SectionTitle("外观")
            ListItem(
                leadingContent = { Icon(Icons.Outlined.Palette, contentDescription = null) },
                headlineContent = { Text("主题") },
                supportingContent = { Text(themeMode.label()) },
                modifier = Modifier.clickable { showThemeDialog = true },
            )
            Text(
                text = "Android 12 及以上会使用系统动态取色（Material You）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SectionTitle("运行环境")
            ListItem(
                leadingContent = { Icon(Icons.Outlined.Android, contentDescription = null) },
                headlineContent = { Text("GMS 环境") },
                supportingContent = {
                    Text(
                        when (gmsStatus?.kind) {
                            GmsStatus.Kind.CONTAINER ->
                                "microG ${gmsStatus.versionName}（容器内自带，版本码 ${gmsStatus.versionCode}）"

                            GmsStatus.Kind.MICROG -> "microG ${gmsStatus.versionName}（版本码 ${gmsStatus.versionCode}）"
                            GmsStatus.Kind.GOOGLE -> "官方 GMS ${gmsStatus.versionName}"
                            GmsStatus.Kind.NONE, null -> "未检测到 GMS（容器内应用将无法使用 Google 服务）"
                        }
                    )
                },
                trailingContent = {
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse("https://github.com/microg/GmsCore/releases"),
                            )
                        )
                    }) { Text("获取 microG") }
                },
            )
            Text(
                text = "OpenGBox 不内置 microG。请从 microG 官方仓库下载安装；后续里程碑会引导安装到容器内。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.Android, contentDescription = null) },
                headlineContent = { Text("microG 组件") },
                supportingContent = { Text("从官方 Release 下载并安装到容器（M4）") },
                modifier = Modifier.clickable { onPresetsClick() },
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.Shop, contentDescription = null) },
                headlineContent = { Text("商店管线") },
                supportingContent = { Text("目录 JSON → 下载 → 装进容器（支持 split APK 与 OBB）") },
                modifier = Modifier.clickable { onStoreClick() },
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.AccountCircle, contentDescription = null) },
                headlineContent = { Text("Google 账号") },
                supportingContent = {
                    Text(
                        when {
                            !engine.accounts.hasPermission() -> "未授权读取账号（点右侧授权）"
                            accountCount == 0 -> "未找到 com.google 账号"
                            else -> "$accountCount 个账号（账号桥已就绪）"
                        }
                    )
                },
                trailingContent = {
                    if (!engine.accounts.hasPermission()) {
                        TextButton(onClick = {
                            requestAccounts.launch(android.Manifest.permission.GET_ACCOUNTS)
                        }) { Text("授权") }
                    }
                },
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SectionTitle("完整性校验")
            ListItem(
                leadingContent = { Icon(Icons.Outlined.VerifiedUser, contentDescription = null) },
                headlineContent = { Text("兼容策略") },
                supportingContent = {
                    Text(
                        buildString {
                            append(integrityStrategy.title)
                            if (integrityStrategy == com.tony.opengbox.core.engine.gms.proxy.IntegrityStrategy.REMOTE_ATTEST) {
                                append("：")
                                append(integrityEndpoint.ifBlank { "未配置端点" })
                            }
                        }
                    )
                },
                modifier = Modifier.clickable { showIntegrityDialog = true },
            )
            Text(
                text = "Play Integrity / SafetyNet 的 verdict 由 Google 服务器签发，客户端无法伪造。" +
                    "推荐：宿主有官方 GMS 时用「直通」；否则用自建真机代签服务。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.Security, contentDescription = null) },
                headlineContent = { Text("出站身份自洽化") },
                supportingContent = {
                    Text("把请求体里 guest 自述的 uid / 包名改成内核实际盖章的身份，修 APP_UID_MISMATCH")
                },
                trailingContent = {
                    Switch(
                        checked = rewriteIdentity,
                        onCheckedChange = {
                            rewriteIdentity = it
                            engine.integrity.settings.rewriteIdentity = it
                        },
                    )
                },
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.Extension, contentDescription = null) },
                headlineContent = { Text("框架 Hook（多页面跳转）") },
                supportingContent = {
                    Text(
                        when {
                            hookStatus == null -> "点一下安装并查看状态"
                            hookStatus!!.installed -> "${hookStatus!!.target} 已接管，guest 可多页跳转"
                            else -> "不可用：${hookStatus!!.note}"
                        },
                    )
                },
                modifier = Modifier.clickable {
                    engine.installFrameworkHooks()
                    hookStatus = engine.frameworkHookStatus()
                    accountHook = engine.accountHookStatus()
                },
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.AccountCircle, contentDescription = null) },
                headlineContent = { Text("账号服务注入") },
                supportingContent = {
                    Text(
                        when {
                            accountHook == null -> "随框架 Hook 一起安装"
                            accountHook!!.installed -> accountHook!!.note
                            else -> "未注入：${accountHook!!.note}"
                        },
                    )
                },
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.Notifications, contentDescription = null) },
                headlineContent = { Text("通知转发") },
                supportingContent = {
                    Text(
                        when (val n = notificationHook) {
                            null -> "随框架 Hook 一起安装（容器内应用的通知会转发到宿主通知栏）"
                            else -> if (n.installed) n.note else "未接管：${n.note}"
                        },
                    )
                },
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.CloudQueue, contentDescription = null) },
                headlineContent = { Text("推送通道（华为）") },
                supportingContent = { Text(pushStatus.note) },
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.Layers, contentDescription = null) },
                headlineContent = { Text("悬浮球 / 悬浮窗权限") },
                supportingContent = { Text(overlayNote) },
                modifier = Modifier.clickable {
                    if (!overlayGranted) {
                        runCatching { context.startActivity(com.tony.opengbox.core.engine.extension.overlay.OverlaySupport.requestIntent(context)) }
                    } else {
                        if (dockRunning) {
                            com.tony.opengbox.core.engine.extension.overlay.FloatingDockService.stop(context)
                        } else {
                            com.tony.opengbox.core.engine.extension.overlay.FloatingDockService.start(context)
                        }
                        dockRunning = com.tony.opengbox.core.engine.extension.overlay.FloatingDockService.isRunning()
                    }
                },
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.Accessibility, contentDescription = null) },
                headlineContent = { Text("无障碍代理") },
                supportingContent = { Text(accessibilityNote) },
                modifier = Modifier.clickable { onAccessibilityClick() },
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.Security, contentDescription = null) },
                headlineContent = { Text("系统服务 Hook 覆盖") },
                supportingContent = {
                    Text(
                        buildString {
                            append(com.tony.opengbox.core.engine.systemservice.SystemServiceHooks.summary())
                            val tap = engine.serviceTapStatus()
                            if (tap != null) {
                                append("\n观察层：")
                                append(if (tap.installed.isEmpty()) "未挂载" else tap.installed.joinToString(","))
                                if (tap.failed.isNotEmpty()) append("（失败：").append(tap.failed.joinToString(",")).append("）")
                            }
                        },
                    )
                },
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.Security, contentDescription = null) },
                headlineContent = { Text("容器诊断快照") },
                supportingContent = {
                    Text(engine.diagnosticsSnapshot(), style = MaterialTheme.typography.bodySmall)
                },
            )

            ListItem(
                leadingContent = { Icon(Icons.Outlined.DeveloperBoard, contentDescription = null) },
                headlineContent = { Text("多进程槽位") },
                supportingContent = {
                    Text("${com.tony.opengbox.core.engine.proxy.SlotProcesses.COUNT} 个独立进程（:g1…:g${
                        com.tony.opengbox.core.engine.proxy.SlotProcesses.COUNT
                    }），应用按槽位分散，崩溃互不影响")
                },
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SectionTitle("设备信息")
            ListItem(
                leadingContent = { Icon(Icons.Outlined.PhoneAndroid, contentDescription = null) },
                headlineContent = { Text("机型 / 地区") },
                supportingContent = {
                    Text("${deviceProfile.model.ifBlank { "跟随本机" }} · ${deviceProfile.locale} · ${deviceProfile.timezone}")
                },
                modifier = Modifier.clickable { showProfileDialog = true },
            )
            Text(
                text = "Locale 已注入到容器内应用；Build.* 与系统属性的完整伪装需要 native 层（docs/13）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SectionTitle("存储")
            ListItem(
                leadingContent = { Icon(Icons.Outlined.Storage, contentDescription = null) },
                headlineContent = { Text("容器占用") },
                supportingContent = { Text(formatSize(usedBytes)) },
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SectionTitle("关于")
            ListItem(
                leadingContent = { Icon(Icons.Outlined.Info, contentDescription = null) },
                headlineContent = { Text("OpenGBox") },
                supportingContent = { Text("版本 $appVersion") },
                modifier = Modifier.clickable { onAboutClick() },
            )

            Spacer(Modifier.height(24.dp))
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
                    androidx.compose.material3.OutlinedTextField(
                        value = modelDraft,
                        onValueChange = { modelDraft = it },
                        singleLine = true,
                        label = { Text("机型名称（如 Pixel 8）") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = localeDraft,
                        onValueChange = { localeDraft = it },
                        singleLine = true,
                        label = { Text("地区（如 en-US / zh-CN）") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                    Text(
                        text = "留空或保持默认即“跟随本机”。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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

    if (showIntegrityDialog) {
        var endpointDraft by remember(integrityEndpoint) { mutableStateOf(integrityEndpoint) }
        var strategyDraft by remember(integrityStrategy) { mutableStateOf(integrityStrategy) }

        AlertDialog(
            onDismissRequest = { showIntegrityDialog = false },
            title = { Text("完整性校验兼容策略") },
            text = {
                Column {
                    com.tony.opengbox.core.engine.gms.proxy.IntegrityStrategy.entries.forEach { item ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { strategyDraft = item }
                                .padding(vertical = 6.dp),
                        ) {
                            RadioButton(
                                selected = strategyDraft == item,
                                onClick = { strategyDraft = item },
                            )
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Text(item.title, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    item.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    if (strategyDraft == com.tony.opengbox.core.engine.gms.proxy.IntegrityStrategy.REMOTE_ATTEST) {
                        androidx.compose.material3.OutlinedTextField(
                            value = endpointDraft,
                            onValueChange = { endpointDraft = it },
                            singleLine = true,
                            label = { Text("代签服务端点") },
                            placeholder = { Text("https://attest.example.com/v1/integrity") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onIntegrityChange(strategyDraft, endpointDraft)
                    showIntegrityDialog = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showIntegrityDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
    )
}

private fun AppSettings.ThemeMode.label(): String = when (this) {
    AppSettings.ThemeMode.SYSTEM -> "跟随系统"
    AppSettings.ThemeMode.LIGHT -> "浅色"
    AppSettings.ThemeMode.DARK -> "深色"
}
