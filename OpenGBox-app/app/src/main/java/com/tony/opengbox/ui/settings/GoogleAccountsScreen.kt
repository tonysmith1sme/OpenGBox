package com.tony.opengbox.ui.settings

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.account.GoogleAccountCenter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 二级页：Google 账号（对应 GBox 的 `GoogleAccountManagerActivity`）。
 *
 * 版式照 GBox 抄：
 * - 顶部工具栏标题 “我的 Google 账号”；
 * - 中间是一列账号卡片：Google 图标 + 账号名 + 状态，当前账号打勾，右侧“重新登录 / 退出”两个图标；
 * - 底部整宽按钮 “添加账号”，点了拉起容器里 microG 的登录页；
 * - 列表空的时候显示“还没有添加 Google 账号”。
 *
 * 比 GBox 多出来的只有两点，都不改变它的语义：
 * 1. 长按（或点右上角“编辑”）进入多选，可以一次删多个账号；
 * 2. 状态行直接写清“已登录 / 需要重新登录 / 尚未授权 Play 商店”——
 *    这正是 GBox 那条 “%d accounts not signed in” 想表达的。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun GoogleAccountsScreen(
    engine: ContainerEngine,
    onBack: () -> Unit,
    onChanged: () -> Unit = {},
) {
    val context = LocalContext.current
    val store = engine.containerAccounts
    val scope = rememberCoroutineScope()

    // 账号真正的读写发生在容器里（microG 登录页、Play Store 授权），
    // 所以每次回到前台都重新读一遍镜像，而不是只在进入页面时读一次。
    var tick by remember { mutableIntStateOf(0) }
    val states = remember(tick) { GoogleAccountCenter.states(store) }

    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    // 待确认删除的账号名（非空时弹确认框）
    var pendingDelete by remember { mutableStateOf(emptyList<String>()) }
    // 待“退出并重新登录”的账号名（非空时弹提示框）
    var pendingReauth by remember { mutableStateOf<String?>(null) }
    var loginUnavailable by remember { mutableStateOf(false) }

    fun openLogin() {
        loginUnavailable = !GoogleAccountCenter.login(context)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun toggle(name: String) {
        selected = if (name in selected) selected - name else selected + name
        if (selected.isEmpty()) selecting = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("我的 Google 账号") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (states.isNotEmpty()) {
                        TextButton(onClick = {
                            selecting = !selecting
                            if (!selecting) selected = emptySet()
                        }) { Text(if (selecting) "完成" else "编辑") }
                    }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    if (selecting) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            TextButton(onClick = {
                                selected = if (selected.size == states.size) {
                                    emptySet()
                                } else {
                                    states.map { it.name }.toSet()
                                }
                            }) { Text(if (selected.size == states.size) "取消全选" else "全选") }

                            Spacer(Modifier.weight(1f))

                            FilledTonalButton(
                                enabled = selected.isNotEmpty(),
                                onClick = { pendingDelete = selected.toList() },
                            ) { Text("删除所选（${selected.size}）") }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    Button(
                        onClick = { openLogin() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("添加账号") }
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            if (states.isEmpty()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                ) {
                    Icon(
                        Icons.Outlined.AccountCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(56.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "还没有添加 Google 账号",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "点下面的「添加账号」，用容器里的 microG 登录。登录几个就能在这里看到几个，Play Store 也能切换。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(states, key = { it.name }) { st ->
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 5.dp),
                        ) {
                            AccountRow(
                                state = st,
                                selecting = selecting,
                                checked = st.name in selected,
                                onClick = {
                                    if (selecting) {
                                        toggle(st.name)
                                    } else {
                                        pendingReauth = st.name
                                    }
                                },
                                onLongClick = {
                                    selecting = true
                                    selected = setOf(st.name)
                                },
                                onDelete = { pendingDelete = listOf(st.name) },
                            )
                        }
                    }
                    item {
                        Text(
                            "账号由容器内的 microG 持有，Play Store 通过它取 token。" +
                                "点账号可以退出并重新登录，长按可多选后批量删除。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }

    if (pendingDelete.isNotEmpty()) {
        val names = pendingDelete
        AlertDialog(
            onDismissRequest = { pendingDelete = emptyList() },
            title = { Text(if (names.size == 1) "退出这个账号？" else "删除 ${names.size} 个账号？") },
            text = {
                Text(
                    if (names.size == 1) {
                        "将从容器里删除 ${names.first()}，Play Store 需要重新登录。"
                    } else {
                        "将从容器里删除这些账号：\n" + names.joinToString("\n")
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = emptyList()
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            GoogleAccountCenter.logout(context, store, names)
                        }
                        selected = selected - names.toSet()
                        if (selected.isEmpty()) selecting = false
                        tick++
                        onChanged()
                    }
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = emptyList() }) { Text("取消") }
            },
        )
    }

    if (loginUnavailable) {
        AlertDialog(
            onDismissRequest = { loginUnavailable = false },
            title = { Text("无法打开登录页") },
            text = { Text("请检查当前容器是否已安装 microG 服务，以及是否有可用的容器进程。") },
            confirmButton = { TextButton(onClick = { loginUnavailable = false }) { Text("知道了") } },
        )
    }

    pendingReauth?.let { name ->
        val target = states.firstOrNull { it.name == name }
        AlertDialog(
            onDismissRequest = { pendingReauth = null },
            title = {
                Text(
                    if (target != null && !target.signedIn) {
                        "这个账号需要重新登录"
                    } else {
                        "重新登录这个账号？"
                    },
                )
            },
            text = {
                Text(
                    name + "\n\n" +
                        "Google 的登录页不接受“设备上已存在的账号”再登录一次，走到那里只会提示「此账号已在您的设备上」。" +
                        "所以这里要先把它从容器里退出，再走一遍登录页；" +
                        "退出之后 Play Store 会暂时显示未登录，重新登录成功即恢复。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingReauth = null
                    scope.launch {
                        // 顺序不能反：账号还在容器里时，Google 会直接拒绝这次登录。
                        withContext(Dispatchers.IO) {
                            GoogleAccountCenter.logout(context, store, listOf(name))
                        }
                        selected = selected - name
                        if (selected.isEmpty()) selecting = false
                        tick++
                        onChanged()
                        openLogin()
                    }
                }) { Text("退出并重新登录") }
            },
            dismissButton = {
                TextButton(onClick = { pendingReauth = null }) { Text("取消") }
            },
        )
    }
}

/**
 * 一行账号（照 GBox 的 `item_google_accounts_manager.xml` 抄）：
 * Google 图标 / 账号名 / 状态，右侧当前账号勾 + 退出。
 *
 * 多选时左边换成勾选框，右侧图标收起，点整行切换选中；
 * 平时点整行弹出“退出并重新登录”的提示 —— Google 的登录页不接受
 * “设备上已存在的账号”再登录一次，所以只能先退出、再走一遍登录页。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AccountRow(
    state: GoogleAccountCenter.State,
    selecting: Boolean,
    checked: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        if (selecting) {
            Checkbox(checked = checked, onCheckedChange = { onClick() })
            Spacer(Modifier.width(4.dp))
        } else {
            Icon(
                Icons.Outlined.AccountCircle,
                contentDescription = null,
                modifier = Modifier.size(34.dp),
            )
            Spacer(Modifier.width(12.dp))
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                state.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                state.status,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.signedIn) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
        }

        if (state.current) {
            Icon(
                Icons.Outlined.CheckCircle,
                contentDescription = "当前使用",
                tint = if (state.signedIn) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                },
                modifier = Modifier.size(20.dp),
            )
        }
        if (!selecting) {
            IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                Icon(
                    Icons.Outlined.Logout,
                    contentDescription = "退出登录",
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
