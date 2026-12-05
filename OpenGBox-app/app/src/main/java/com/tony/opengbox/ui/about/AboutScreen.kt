package com.tony.opengbox.ui.about

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tony.opengbox.ui.components.AppIcon

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    version: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val updater: UpdateViewModel = viewModel()
    val update by updater.state.collectAsStateWithLifecycle()

    // 从"安装未知应用"授权页回来时自动续上（授权成功就直接弹安装器）
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) updater.retryIfGranted()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("关于") },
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
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Spacer(Modifier.height(24.dp))
            AppIcon(iconPath = null, label = "G", size = 72.dp)
            Text("OpenGBox", style = MaterialTheme.typography.headlineSmall)
            Text(
                text = "版本 $version",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()

            UpdateSection(
                version = version,
                update = update,
                onCheck = { updater.checkForUpdates(version) },
                onInstall = { updater.installPending() },
                onGrantPermission = {
                    updater.installPending()
                    runCatching {
                        context.startActivity(
                            Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                                .setData(Uri.parse("package:${context.packageName}")),
                        )
                    }
                },
                onClear = { updater.clearDownloaded() },
            )

            HorizontalDivider()

            Text(
                text = "在缺少 Google 服务的设备上，用容器运行依赖 GMS 的应用。\n" +
                    "本应用不内置 Google Play 商店，也不收集任何使用数据。",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(vertical = 16.dp),
            )

            HorizontalDivider()

            Text(
                text = "开源组件：microG（Apache-2.0）、Jetpack Compose 与 Material 3（Apache-2.0）、Kotlin（Apache-2.0）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(vertical = 16.dp),
            )

            OutlinedButton(
                onClick = {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/microg/GmsCore"))
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("microG 项目主页") }

            TextButton(
                onClick = {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/tonysmith1sme/OpenGBox/releases"))
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("在浏览器里查看全部 Release") }

            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * 版本更新区块。
 *
 * 这里刻意把每种结果都写成**具体句子**（而不是只给一个"检查失败"）：
 * 仓库还没发布 Release、只有预发布、限流、没允许安装未知应用，
 * 用户的下一步动作完全不同。
 */
@Composable
private fun UpdateSection(
    version: String,
    update: UpdateViewModel.Ui,
    onCheck: () -> Unit,
    onInstall: () -> Unit,
    onGrantPermission: () -> Unit,
    onClear: () -> Unit,
) {
    val busy = update is UpdateViewModel.Ui.Checking || update is UpdateViewModel.Ui.Downloading

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("版本更新", style = MaterialTheme.typography.titleSmall)
        Text(
            text = "通过 GitHub Release 检查新版本，确认后自动下载 APK 并交给系统安装器。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        when (update) {
            is UpdateViewModel.Ui.Idle -> Text(
                text = "尚未检查。",
                style = MaterialTheme.typography.bodyMedium,
            )

            is UpdateViewModel.Ui.Checking -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LinearProgressIndicator(modifier = Modifier.height(2.dp).fillMaxWidth(0.4f))
                Text("正在查询 GitHub Release…", style = MaterialTheme.typography.bodyMedium)
            }

            is UpdateViewModel.Ui.NoRelease -> Text(
                text = "${update.detail}\n当前版本 $version 已是最新可得版本；发布之后这里会显示更新内容。",
                style = MaterialTheme.typography.bodyMedium,
            )

            is UpdateViewModel.Ui.UpToDate -> Text(
                text = "已是最新版本（本地 $version，远端 ${update.latest}）。",
                style = MaterialTheme.typography.bodyMedium,
            )

            is UpdateViewModel.Ui.Downloading -> {
                Text(
                    text = buildString {
                        append(update.stage)
                        append(" · ")
                        append(if (update.total > 0) "${update.percent}%（${mb(update.bytes)} / ${mb(update.total)}）" else "${update.percent}%")
                        append(" · ")
                        append(update.tag)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                LinearProgressIndicator(
                    progress = { update.percent / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            is UpdateViewModel.Ui.Ready -> {
                Text(
                    text = "已下载 ${update.tag}" + if (update.prerelease) "（预发布版）" else "",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (update.notes.isNotBlank()) {
                    Text(
                        text = update.notes.take(280),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = if (update.installStarted) {
                        "已拉起系统安装器：按提示完成安装（覆盖安装不会丢容器数据）。"
                    } else {
                        "下载完成，等待安装。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            is UpdateViewModel.Ui.NeedsPermission -> Text(
                text = "系统还没允许本应用安装 APK。点「去授权」打开设置页，允许后会自动继续。",
                style = MaterialTheme.typography.bodyMedium,
            )

            is UpdateViewModel.Ui.Failed -> Text(
                text = update.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = onCheck, enabled = !busy) {
                Text(if (update is UpdateViewModel.Ui.Failed) "重试" else "检查更新")
            }
            when (update) {
                is UpdateViewModel.Ui.Ready -> if (!update.installStarted) {
                    OutlinedButton(onClick = onInstall) { Text("安装") }
                }

                is UpdateViewModel.Ui.NeedsPermission ->
                    OutlinedButton(onClick = onGrantPermission) { Text("去授权") }

                else -> Unit
            }
            if (update is UpdateViewModel.Ui.Ready || update is UpdateViewModel.Ui.NeedsPermission) {
                TextButton(onClick = onClear) { Text("清除安装包") }
            }
        }
    }
}

private fun mb(bytes: Long): String = when {
    bytes <= 0 -> "0 MB"
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    else -> "%.0f KB".format(bytes / 1024.0)
}
