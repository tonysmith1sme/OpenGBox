package com.tony.opengbox.ui.onboarding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Shop
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.tony.opengbox.core.onboarding.PermissionCatalog
import com.tony.opengbox.core.onboarding.PermissionItem
import com.tony.opengbox.core.onboarding.StoreChannel
import com.tony.opengbox.core.onboarding.StoreInstaller
import com.tony.opengbox.core.storage.AppSettings
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

/**
 * 首次使用引导（四步）。
 *
 * 1. 欢迎
 * 2. 权限：运行时权限一键申请，特殊权限跳系统设置（**不阻塞**，可随时跳过）
 * 3. 一键装商店：左边 Play Store、右边 Aurora Store，点图标就地下载并装进容器；
 *    中下部「自行导入」走系统文件选择器，最下面「跳过」。这一页没有"下一步" ——
 *    用户要么装、要么导入、要么跳过，三条路都能往下走。
 * 4. 大功告成 → 进入主界面。
 *
 * 进度与结果都在页面内的状态区显示；一旦已经装成功，底部按钮文案从"跳过"变成"继续"。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(
    appVersion: String,
    onFinish: () -> Unit,
    onImportApk: () -> Unit,
) {
    val context = LocalContext.current
    val settings = remember { AppSettings(context) }
    val installer = remember { StoreInstaller(context) }
    val scope = rememberCoroutineScope()

    val pager = rememberPagerState(pageCount = { 4 })

    // ---- 权限环节 ----
    // 权限状态会因系统弹窗、设置页返回而变化，用一个计数触发重算（不用手写缓存失效逻辑）。
    var permTick by remember { mutableIntStateOf(0) }
    val permItems = remember(permTick) { PermissionCatalog.items() }
    val permGranted = remember(permTick) {
        permItems.associate { it.id to PermissionCatalog.isGranted(context, it) }
    }
    val runtimeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permTick++ }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            // 从"设置页"回来（悬浮窗 / 安装未知应用 / 无障碍）要立刻反映真实状态
            if (event == Lifecycle.Event.ON_RESUME) permTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestRuntimePermissions() {
        val missing = permItems
            .filter { it.kind == PermissionItem.Kind.RUNTIME && permGranted[it.id] != true }
            .flatMap { it.permissions }
            .distinct()
            .toTypedArray()
        if (missing.isEmpty()) {
            permTick++
            return
        }
        runCatching { runtimeLauncher.launch(missing) }.onFailure { permTick++ }
    }

    fun openPermissionSettings(item: PermissionItem) {
        val intent = PermissionCatalog.settingsIntent(context, item) ?: return
        runCatching { context.startActivity(intent) }
    }

    // 下载/安装状态
    var busy by remember { mutableStateOf<StoreChannel?>(null) }
    var stage by remember { mutableStateOf<String?>(null) }
    var percent by remember { mutableIntStateOf(-1) }
    var failed by remember { mutableStateOf(false) }
    var installedAny by remember {
        mutableStateOf(
            StoreChannel.entries.any { installer.installedVersion(it) != null },
        )
    }

    // 安装进度来自 IO 线程，用 SharedFlow 转发回 Compose 回调
    val progressFlow = remember { MutableSharedFlow<StoreInstaller.Progress>(extraBufferCapacity = 64) }
    LaunchedEffect(Unit) {
        progressFlow.collect { p ->
            stage = p.stage
            percent = p.percent
        }
    }

    fun startInstall(channel: StoreChannel) {
        if (busy != null) return
        busy = channel
        failed = false
        stage = "准备中…"
        percent = -1
        scope.launch {
            val result = installer.install(channel) { p -> progressFlow.tryEmit(p) }
            busy = null
            result
                .onSuccess {
                    failed = false
                    stage = it
                    percent = 100
                    installedAny = true
                }
                .onFailure { e ->
                    // APKMirror 有 Cloudflare：程序访问一律 403，只能交给系统浏览器
                    val fallback = e as? com.tony.opengbox.core.onboarding.BrowserFallbackRequired
                    if (fallback != null) {
                        failed = false
                        percent = -1
                        stage = "已打开 APKMirror：请在浏览器里下载安装包，" +
                            "完成后回到这里点「自行导入」"
                        runCatching {
                            context.startActivity(
                                android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(fallback.url),
                                ),
                            )
                        }
                    } else {
                        failed = true
                        percent = -1
                        stage = e.message ?: "安装失败"
                    }
                }
        }
    }

    Scaffold(
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
            ) {
                when (pager.currentPage) {
                    0 -> Button(
                        onClick = { scope.launch { pager.animateScrollToPage(1) } },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                    ) { Text("下一步") }

                    1 -> {
                        val grantedCount = permItems.count { permGranted[it.id] == true }
                        val allGranted = grantedCount == permItems.size
                        Button(
                            onClick = {
                                if (allGranted) {
                                    scope.launch { pager.animateScrollToPage(2) }
                                } else {
                                    requestRuntimePermissions()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                        ) {
                            Text(
                                when {
                                    allGranted -> "下一步"
                                    grantedCount == 0 -> "一键授予运行时权限"
                                    else -> "继续授予（已 $grantedCount/${permItems.size}）"
                                },
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        TextButton(
                            onClick = { scope.launch { pager.animateScrollToPage(2) } },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("稍后再说") }
                    }

                    2 -> {
                        OutlinedButton(
                            onClick = onImportApk,
                            enabled = busy == null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                        ) { Text("自行导入安装包") }
                        Spacer(Modifier.height(4.dp))
                        TextButton(
                            onClick = {
                                scope.launch { pager.animateScrollToPage(3) }
                            },
                            enabled = busy == null,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (installedAny) "继续" else "跳过") }
                    }

                    else -> Button(
                        onClick = {
                            settings.onboardingCompleted = true
                            onFinish()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                    ) { Text("开始使用 OpenGBox") }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            HorizontalPager(
                state = pager,
                userScrollEnabled = busy == null,
                modifier = Modifier.weight(1f),
            ) { page ->
                when (page) {
                    0 -> WelcomePage()
                    1 -> PermissionsPage(
                        items = permItems,
                        granted = permGranted,
                        onGrantRuntime = { requestRuntimePermissions() },
                        onOpenSettings = { openPermissionSettings(it) },
                    )

                    2 -> DownloadStorePage(
                        busy = busy,
                        stage = stage,
                        percent = percent,
                        failed = failed,
                        onPick = ::startInstall,
                    )

                    else -> DonePage(appVersion)
                }
            }

            PageIndicator(
                count = 4,
                current = pager.currentPage,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
            )
        }
    }
}

@Composable
private fun WelcomePage() {
    CenteredPage {
        Surface(
            shape = RoundedCornerShape(32.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(120.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Outlined.Apps,
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        Spacer(Modifier.height(32.dp))
        Text(
            text = "欢迎使用 OpenGBox",
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "在容器里运行依赖 Google 服务的应用。\n不需要 root，不改系统，卸载即完全清除。",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun DownloadStorePage(
    busy: StoreChannel?,
    stage: String?,
    percent: Int,
    failed: Boolean,
    onPick: (StoreChannel) -> Unit,
) {
    CenteredPage {
        Text(
            text = "下载 Play Store",
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "你可以前往 APKMirror 下载或自行导入 Google Play Store 的安装包，" +
                "也可以使用像 Aurora Store、APKPure 等第三方应用商店。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(36.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.Top,
        ) {
            StoreTile(
                channel = StoreChannel.PLAY_STORE,
                icon = Icons.Outlined.Shop,
                accent = Color(0xFF4285F4),
                enabled = busy == null,
                busy = busy == StoreChannel.PLAY_STORE,
                onClick = { onPick(StoreChannel.PLAY_STORE) },
            )
            StoreTile(
                channel = StoreChannel.AURORA,
                icon = Icons.Outlined.Storefront,
                accent = Color(0xFF6750A4),
                enabled = busy == null,
                busy = busy == StoreChannel.AURORA,
                onClick = { onPick(StoreChannel.AURORA) },
            )
        }

        Spacer(Modifier.height(28.dp))

        // 状态区：没有任务时占位，避免元素跳动
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val text = stage
            if (text != null) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (failed) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    textAlign = TextAlign.Center,
                )
                if (percent in 0..100 && busy != null) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { percent / 100f },
                        modifier = Modifier
                            .fillMaxWidth(0.7f)
                            .height(4.dp),
                    )
                }
                if (failed) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "可以改用下面的「自行导入」",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun StoreTile(
    channel: StoreChannel,
    icon: ImageVector,
    accent: Color,
    enabled: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(132.dp)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = accent.copy(alpha = if (enabled) 0.14f else 0.06f),
            modifier = Modifier.size(88.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = channel.displayName,
                    tint = accent.copy(alpha = if (enabled) 1f else 0.4f),
                    modifier = Modifier.size(44.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = channel.displayName,
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
        )
        Text(
            text = if (busy) "安装中…" else channel.tagline,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun DonePage(appVersion: String) {
    CenteredPage {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(120.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(64.dp),
                )
            }
        }
        Spacer(Modifier.height(32.dp))
        Text(
            text = "大功告成！",
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "开始使用 OpenGBox 吧！\n已经装好的应用会出现在首页，点图标即可启动。",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Text(
            text = "版本 $appVersion",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CenteredPage(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        content()
    }
}

@Composable
private fun PageIndicator(count: Int, current: Int, modifier: Modifier = Modifier) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.Center) {
        repeat(count) { index ->
            val active = index == current
            Surface(
                shape = CircleShape,
                color = if (active) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .size(if (active) 10.dp else 8.dp),
            ) {}
        }
    }
}
