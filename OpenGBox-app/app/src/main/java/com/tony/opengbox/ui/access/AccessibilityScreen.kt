package com.tony.opengbox.ui.access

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
import androidx.compose.material.icons.outlined.Accessibility
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tony.opengbox.core.engine.extension.access.AccessibilitySupport
import com.tony.opengbox.ui.home.MessageEffect

/**
 * 无障碍代理页。
 *
 * 宿主在系统里注册一个无障碍服务；这里决定**哪些容器内应用的无障碍服务**要由宿主代跑，
 * 以及把系统事件转发给它们。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccessibilityScreen(onBack: () -> Unit) {
    val vm: AccessibilityViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    androidx.compose.runtime.LaunchedEffect(Unit) { vm.refresh() }
    MessageEffect(state.message, snackbar, vm::consumeMessage)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("无障碍代理") },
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
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("宿主无障碍服务", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = state.hostNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        OutlinedButton(
                            onClick = {
                                AccessibilitySupport.openSettings(context)
                            },
                            modifier = Modifier.padding(top = 8.dp),
                        ) {
                            Text(if (state.hostEnabled) "去系统设置（已启用）" else "去系统设置启用")
                        }
                    }
                }
            }

            if (state.loading) {
                item {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        CircularProgressIndicator()
                    }
                }
            }

            if (state.items.isEmpty() && !state.loading) {
                item {
                    Text(
                        text = "容器里没有声明无障碍服务的应用。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }

            items(state.items, key = { it.entry.key }) { item ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Accessibility, contentDescription = null)
                        Column(modifier = Modifier
                            .padding(start = 12.dp)
                            .weight(1f)) {
                            Text(item.entry.app.displayLabel, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = item.entry.className,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = item.enabled,
                            onCheckedChange = { vm.toggle(item.entry, it) },
                        )
                    }
                }
            }

            item {
                Text(
                    text = "说明：Android 只允许系统绑定无障碍服务，容器里的应用不在系统中，" +
                        "所以由宿主代跑：事件来自系统、按各应用自己的配置过滤后投递给它。" +
                        "节点查询（getRootInActiveWindow 等）与自动点击依赖系统连接，代跑模式下不可用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 24.dp),
                )
            }
        }
    }
}
