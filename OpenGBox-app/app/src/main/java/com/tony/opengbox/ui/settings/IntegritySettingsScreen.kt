package com.tony.opengbox.ui.settings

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
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import com.tony.opengbox.core.engine.gms.proxy.IntegrityStrategy

/**
 * 二级页：完整性与反检测。
 *
 * 把"Play Integrity 策略 / 出站身份改写 / 推送通道"收在一起 ——
 * 这三项都属于"让容器内应用看起来更像真机"，与外观、存储这些日常设置分开。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun IntegritySettingsScreen(
    strategy: IntegrityStrategy,
    endpoint: String,
    rewriteIdentity: Boolean,
    pushNote: String,
    onStrategyChange: (IntegrityStrategy, String) -> Unit,
    onRewriteIdentityChange: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    var showStrategyDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("完整性与反检测") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            SectionTitle("Play Integrity / SafetyNet")
            SettingsItem(
                icon = Icons.Outlined.VerifiedUser,
                title = "兼容策略",
                summary = buildString {
                    append(strategy.title)
                    if (strategy == IntegrityStrategy.REMOTE_ATTEST) {
                        append("：")
                        append(endpoint.ifBlank { "未配置端点" })
                    }
                },
                chevron = true,
                onClick = { showStrategyDialog = true },
            )
            Note(
                "verdict 由 Google 服务器签发，客户端无法伪造。" +
                    "宿主有官方 GMS 时用「直通」；否则用自建真机代签服务。",
            )

            SettingsItem(
                icon = Icons.Outlined.Security,
                title = "出站身份自洽化",
                summary = "把请求体里 guest 自述的 uid / 包名改成内核实际盖章的身份，修 APP_UID_MISMATCH",
                trailing = {
                    Switch(
                        checked = rewriteIdentity,
                        onCheckedChange = onRewriteIdentityChange,
                    )
                },
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SectionTitle("推送")
            SettingsItem(
                icon = Icons.Outlined.CloudQueue,
                title = "推送通道（华为）",
                summary = pushNote,
            )
            Note("容器内应用的推送需要宿主侧通道代收；无华为设备时这一项会保持未就绪。")

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showStrategyDialog) {
        var strategyDraft by remember(strategy) { mutableStateOf(strategy) }
        var endpointDraft by remember(endpoint) { mutableStateOf(endpoint) }

        AlertDialog(
            onDismissRequest = { showStrategyDialog = false },
            title = { Text("完整性校验兼容策略") },
            text = {
                Column {
                    IntegrityStrategy.entries.forEach { item ->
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

                    if (strategyDraft == IntegrityStrategy.REMOTE_ATTEST) {
                        OutlinedTextField(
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
                    onStrategyChange(strategyDraft, endpointDraft)
                    showStrategyDialog = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showStrategyDialog = false }) { Text("取消") }
            },
        )
    }
}
