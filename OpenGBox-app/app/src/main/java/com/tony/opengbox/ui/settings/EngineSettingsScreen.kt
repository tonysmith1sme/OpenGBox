package com.tony.opengbox.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.DeveloperBoard
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.account.AccountServiceInjector
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import com.tony.opengbox.core.engine.systemservice.NotificationBridge
import com.tony.opengbox.core.engine.systemservice.SystemServiceHooks

/**
 * 二级页：容器引擎。
 *
 * 这里放的都是**运行期状态与运维动作**（Hook 是否接管、注入结果、槽位、诊断快照），
 * 从设置首页移出来，避免一屏里既有开关又有一堆只读长文本。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EngineSettingsScreen(
    engine: ContainerEngine,
    hookLine: String,
    accountHook: AccountServiceInjector.Result?,
    notificationHook: NotificationBridge.Result?,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
) {
    // 崩溃记录存在文件里，用计数触发重新读取
    val crashTick = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableIntStateOf(0)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("容器引擎") },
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
            SectionTitle("框架 Hook")
            SettingsItem(
                icon = Icons.Outlined.Extension,
                title = "多页面跳转",
                summary = hookLine,
                onClick = onRefresh,
            )
            Note("点击会重新安装并刷新下面几项的状态。安装后 guest 的 startActivity 会被改写成容器页跳转。")

            SettingsItem(
                icon = Icons.Outlined.AccountCircle,
                title = "账号服务注入",
                summary = when {
                    accountHook == null -> "随框架 Hook 一起安装"
                    accountHook.installed -> accountHook.note
                    else -> "未注入：${accountHook.note}"
                },
            )

            SettingsItem(
                icon = Icons.Outlined.Notifications,
                title = "通知转发",
                summary = when (val n = notificationHook) {
                    null -> "随框架 Hook 一起安装（容器内通知会转发到宿主通知栏）"
                    else -> if (n.installed) n.note else "未接管：${n.note}"
                },
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SectionTitle("系统服务")
            SettingsItem(
                icon = Icons.Outlined.Security,
                title = "Hook 覆盖",
                summary = buildString {
                    append(SystemServiceHooks.summary())
                    val tap = engine.serviceTapStatus()
                    if (tap != null) {
                        append("\n观察层：")
                        append(if (tap.installed.isEmpty()) "未挂载" else tap.installed.joinToString(","))
                        if (tap.failed.isNotEmpty()) {
                            append("（失败：").append(tap.failed.joinToString(",")).append("）")
                        }
                    }
                },
            )
            Note("语义实现 = 容器自己应答；观察层 = 只转发并计数，供后续按真实调用频次挑选下一个实现项。")

            SettingsItem(
                icon = Icons.Outlined.DeveloperBoard,
                title = "多进程槽位",
                summary = "${SlotProcesses.COUNT} 个独立进程（:g1…:g${SlotProcesses.COUNT}），" +
                    "应用按槽位分散，崩溃互不影响",
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SectionTitle("诊断")
            SettingsItem(
                icon = Icons.Outlined.Extension,
                title = "容器快照",
                summary = engine.diagnosticsSnapshot(),
            )
            Note("长按可复制（部分机型需先开启文本选择）。这一项只读，供反馈问题时附上。")

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            // ---- 崩溃治理：按签名聚类的 TopN ----
            SectionTitle("崩溃记录")
            val crashes = androidx.compose.runtime.remember(crashTick.intValue) {
                com.tony.opengbox.core.diagnostics.CrashReporter.clusters(5)
            }
            val crashTotal = androidx.compose.runtime.remember(crashTick.intValue) {
                com.tony.opengbox.core.diagnostics.CrashReporter.total()
            }
            SettingsItem(
                icon = Icons.Outlined.Security,
                title = "Top ${crashes.size} · 共 $crashTotal 条",
                summary = if (crashes.isEmpty()) {
                    "暂无记录：容器里被容忍的异常与未捕获异常都会记在这里"
                } else {
                    crashes.mapIndexed { index, cluster ->
                        val frames = cluster.frames.joinToString(" ← ")
                        "${index + 1}. ${cluster.exceptionClass.substringAfterLast('.')} ×${cluster.count}" +
                            (if (cluster.message.isBlank()) "" else "：" + cluster.message.take(60)) +
                            "\n    $frames"
                    }.joinToString("\n")
                },
            )
            androidx.compose.foundation.layout.Row(
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                androidx.compose.material3.TextButton(onClick = { crashTick.intValue++ }) { Text("刷新") }
                androidx.compose.material3.TextButton(onClick = {
                    com.tony.opengbox.core.diagnostics.CrashReporter.clear()
                    crashTick.intValue++
                }) { Text("清除记录") }
            }
            Note("按「异常类 + 前两帧」聚簇：同一问题的不同栈变体归到一簇，避免 TopN 被稀释。")

            Spacer(Modifier.height(24.dp))
        }
    }
}
