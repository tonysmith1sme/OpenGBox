package com.tony.opengbox.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.utils.formatSize
import com.tony.opengbox.ui.components.AppIcon

/**
 * 应用详情底部弹层（MD3 Modal Bottom Sheet）。
 * 展示容器登记信息，并提供"打开 / 移除"两个主要动作。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDetailSheet(
    app: InstalledApp,
    localeStore: com.tony.opengbox.core.storage.GuestLocaleStore,
    onDismiss: () -> Unit,
    onLaunch: () -> Unit,
    onUninstall: () -> Unit,
    onClone: () -> Unit = {},
    onAddShortcut: () -> Unit = {},
    onScanIntegrity: () -> Unit = {},
    antiDetect: com.tony.opengbox.core.engine.utils.antidetect.AntiDetectConfig =
        com.tony.opengbox.core.engine.utils.antidetect.AntiDetectConfig(),
    onAntiDetectChange: (com.tony.opengbox.core.engine.utils.antidetect.AntiDetectConfig) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                AppIcon(iconPath = app.iconPath, label = app.label, size = 64.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(app.label, style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = app.packageName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            HorizontalDivider()

            InfoRow("版本", "${app.versionName.ifBlank { "未知" }}（${app.versionCode}）")
            InfoRow("大小", formatSize(app.sizeBytes))
            InfoRow("ABI", app.abi)
            InfoRow("目标 SDK", app.targetSdk.toString())
            InfoRow("容器槽位", "#${app.slot}")
            InfoRow("虚拟 UID", app.virtualUid.toString())
            InfoRow("启动组件", app.launchComponent ?: "未识别")
            InfoRow("签名", app.signatures.firstOrNull()?.take(16)?.plus("…") ?: "无")

            AppLanguage(app, localeStore)

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onLaunch, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("打开")
                }
                OutlinedButton(onClick = onClone, modifier = Modifier.weight(1f)) {
                    Text("多开")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onAddShortcut, modifier = Modifier.weight(1f)) {
                    Text("添加到桌面")
                }
                OutlinedButton(onClick = onUninstall, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("移除")
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("关闭")
            }

            androidx.compose.material3.OutlinedButton(
                onClick = onScanIntegrity,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("检测完整性校验（Play Integrity / SafetyNet 等）")
            }

            HorizontalDivider()

            Text(
                text = "反检测（照搬 GBox）",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            SwitchRow(
                title = "隐藏 Hook 痕迹",
                subtitle = "setHookProcMaps：处理 /proc/self/maps",
                checked = antiDetect.hideHookTraces,
                onCheckedChange = { onAntiDetectChange(antiDetect.copy(hideHookTraces = it)) },
            )
            SwitchRow(
                title = "伪装 /proc/self",
                subtitle = "mapPidSelfFile：maps/status/cmdline 等",
                checked = antiDetect.spoofProcSelf,
                onCheckedChange = { onAntiDetectChange(antiDetect.copy(spoofProcSelf = it)) },
            )
            SwitchRow(
                title = "Play 商店空快照",
                subtitle = "GBox 式：对 Play 的 integrity flow 返回空 verdict",
                checked = antiDetect.playIntegrityEmptySnapshot,
                onCheckedChange = { onAntiDetectChange(antiDetect.copy(playIntegrityEmptySnapshot = it)) },
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.35f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(0.65f),
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
