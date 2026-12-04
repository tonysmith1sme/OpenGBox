package com.tony.opengbox.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tony.opengbox.R
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.ui.components.AppIcon
import com.tony.opengbox.ui.components.EmptyState

/**
 * 首页：GBox 风格的应用网格（图标 + 名称），顶部搜索、右下角 FAB 添加 APK。
 * 交互遵循 Material 3：点按 → 详情底部弹层；长按 → 也进详情（移动端更易触发）。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    snackbarHostState: SnackbarHostState,
    onQueryChange: (String) -> Unit,
    onAddClick: () -> Unit,
    onImportClick: () -> Unit,
    onAppClick: (InstalledApp) -> Unit,
    onPresetsClick: () -> Unit = {},
    onRetryProvision: () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
) {
    var searchActive by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            if (searchActive) {
                SearchTopBar(
                    query = state.query,
                    onQueryChange = onQueryChange,
                    onClose = {
                        onQueryChange("")
                        searchActive = false
                    },
                )
            } else {
                TopAppBar(
                    title = { Text(stringResource(R.string.app_name)) },
                    actions = {
                        IconButton(onClick = onImportClick) {
                            Icon(Icons.Outlined.PhoneAndroid, contentDescription = "从本机添加")
                        }
                        IconButton(onClick = { searchActive = true }) {
                            Icon(Icons.Outlined.Search, contentDescription = "搜索")
                        }
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = bottomBar,
        floatingActionButton = {
            FloatingActionButton(onClick = onAddClick) {
                Icon(Icons.Outlined.Add, contentDescription = "添加应用")
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))

                state.visibleApps.isEmpty() -> EmptyState(
                    icon = Icons.Outlined.Apps,
                    title = if (state.query.isBlank()) "还没有应用" else "没有匹配的应用",
                    description = if (state.query.isBlank()) {
                        "点击右下角按钮，把 APK 添加到 GBox 库中；添加后由容器运行时负责启动。"
                    } else {
                        "换个关键词试试，或清空搜索。"
                    },
                    actionText = if (state.query.isBlank()) "添加 APK" else null,
                    onAction = onAddClick,
                    modifier = Modifier.align(Alignment.Center),
                )

                else -> AppGrid(
                    apps = state.visibleApps,
                    showGmsHint = state.gms?.kind == com.tony.opengbox.core.engine.model.GmsStatus.Kind.NONE,
                    bundledAvailable = state.bundledAvailable,
                    provision = state.provision,
                    onAppClick = onAppClick,
                    onPresetsClick = onPresetsClick,
                    onRetryProvision = onRetryProvision,
                )
            }
        }
    }
}

/**
 * 首装即就绪的进度条 / 失败重试条。
 *
 * 这一条是"装完 App 容器里就有 microG"的可见证据：首次启动会走一次解包 + 安装。
 */
@Composable
private fun ProvisionBanner(
    provision: com.tony.opengbox.ui.home.ProvisionUi,
    onRetry: () -> Unit,
) {
    Card(
        modifier = Modifier.padding(bottom = 8.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = if (provision.error != null) "内置 microG 未就绪" else "正在准备内置 microG",
                style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
            )
            if (provision.error != null) {
                Text(
                    text = provision.error,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
                TextButton(onClick = onRetry) { Text("重试") }
            } else {
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { provision.percent / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                )
                Text(
                    text = "${provision.stage} ${provision.percent}%",
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun AppGrid(
    apps: List<InstalledApp>,
    showGmsHint: Boolean,
    bundledAvailable: Boolean,
    provision: com.tony.opengbox.ui.home.ProvisionUi,
    onAppClick: (InstalledApp) -> Unit,
    onPresetsClick: () -> Unit,
    onRetryProvision: () -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 88.dp),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 96.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (provision.visible || (provision.percent in 1..99)) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                ProvisionBanner(provision = provision, onRetry = onRetryProvision)
            }
        }
        if (showGmsHint) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                com.tony.opengbox.ui.components.GmsHintCard(
                    bundledAvailable = bundledAvailable,
                    onOpenPresets = onPresetsClick,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }
        items(apps, key = { it.instanceKey }) { app ->
            AppTile(app = app, onClick = { onAppClick(app) })
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppTile(app: InstalledApp, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            AppIcon(
                iconPath = app.iconPath,
                label = app.label,
                size = 56.dp,
                modifier = Modifier.padding(4.dp),
            )
        }
        Text(
            text = app.displayLabel,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
) {
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.Outlined.Close, contentDescription = "关闭搜索")
            }
        },
        title = {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                placeholder = { Text("搜索应用") },
                modifier = Modifier.fillMaxWidth(),
            )
        },
    )
}

/** 供 LaunchedEffect 使用的小工具：把一次性消息转成 Snackbar。 */
@Composable
fun MessageEffect(message: String?, hostState: SnackbarHostState, onConsumed: () -> Unit) {
    LaunchedEffect(message) {
        if (!message.isNullOrBlank()) {
            hostState.showSnackbar(message)
            onConsumed()
        }
    }
}
