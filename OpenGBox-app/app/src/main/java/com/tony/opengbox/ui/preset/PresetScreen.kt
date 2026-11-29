package com.tony.opengbox.ui.preset

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tony.opengbox.ui.home.MessageEffect

/**
 * microG 组件安装页（M4）：从官方 Release 下载并装进容器，或从本地 APK 安装。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresetScreen(onBack: () -> Unit) {
    val vm: PresetViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    val pickApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.installFromUri(uri)
    }

    MessageEffect(state.message, snackbar, vm::consumeMessage)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("microG 组件") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = if (state.bundled.isNotEmpty()) {
                        "本 APK 已内置 microG ${state.bundledReleaseTag ?: ""}（无需下载、无需在设备上安装任何外部 APK）。" +
                            "适用于包管理器禁止安装 microG 的环境，例如华为鸿蒙 NEXT 上通过卓易通运行的 Android 容器。"
                    } else {
                        "本 APK 未内置 microG（构建时未抓取）。可以用下面的在线方式下载安装。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            if (state.bundled.isNotEmpty()) {
                item {
                    Text(
                        text = "内置组件（推荐）",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }

                items(state.bundled, key = { "bundled-" + it.preset.id }) { item ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Android, contentDescription = null)
                                Text(
                                    text = item.preset.displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier
                                        .padding(start = 8.dp)
                                        .weight(1f),
                                )
                                Text(
                                    text = item.preset.versionName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = item.preset.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            Text(
                                text = "文件 ${item.preset.fileName} · ${item.preset.size / 1024 / 1024} MB · " +
                                    "sha256 ${item.preset.sha256.take(12)}…\n容器内已装：" +
                                    (item.installedVersion ?: "未安装"),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            item.error?.let {
                                Text(
                                    text = "错误：$it",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }

                            if (item.installing) {
                                LinearProgressIndicator(
                                    progress = { item.progress / 100f },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 12.dp),
                                )
                                Text(
                                    text = "${item.stage} ${item.progress}%",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            } else {
                                Button(
                                    onClick = { vm.installBundled(item) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 12.dp),
                                ) {
                                    Text(if (item.installedVersion == null) "从内置包装进容器" else "重新安装")
                                }
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "在线下载（可选）",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            items(state.items, key = { it.preset.packageName }) { item ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Android, contentDescription = null)
                            Text(
                                text = item.preset.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier
                                    .padding(start = 8.dp)
                                    .weight(1f),
                            )
                            if (item.resolving) CircularProgressIndicator(modifier = Modifier.padding(4.dp))
                        }
                        Text(
                            text = item.preset.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        Text(
                            text = buildString {
                                append("已安装：")
                                append(item.installedVersion ?: "未安装")
                                append("　最新：")
                                append(item.latest?.versionName ?: "查询中…")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        item.error?.let {
                            Text(
                                text = "错误：$it",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }

                        if (item.installing) {
                            LinearProgressIndicator(
                                progress = { item.progress / 100f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp),
                            )
                            Text(
                                text = "${item.progress}%",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        } else {
                            Button(
                                onClick = { vm.install(item.preset) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp),
                            ) {
                                Text(if (item.installedVersion == null) "下载并安装" else "重新安装 / 更新")
                            }
                        }
                    }
                }
            }

            item {
                OutlinedButton(
                    onClick = { pickApk.launch(arrayOf("application/vnd.android.package-archive")) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.FileOpen, contentDescription = null)
                    Text("从本地 APK 安装", modifier = Modifier.padding(start = 8.dp))
                }
            }

            item {
                Text(
                    text = "提示：安装后回到首页启动依赖 GMS 的应用；若应用仍报「缺少 Google 服务」，" +
                        "请在设置里检查 GMS 应答策略（版本号 / FLAG_SYSTEM）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 24.dp),
                )
            }
        }
    }
}
