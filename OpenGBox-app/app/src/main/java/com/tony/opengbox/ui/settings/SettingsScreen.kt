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
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Storage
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
import com.tony.opengbox.core.model.GmsStatus
import com.tony.opengbox.core.storage.AppSettings
import com.tony.opengbox.core.util.formatSize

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
    onThemeModeChange: (AppSettings.ThemeMode) -> Unit,
    onAboutClick: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    var showThemeDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current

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
