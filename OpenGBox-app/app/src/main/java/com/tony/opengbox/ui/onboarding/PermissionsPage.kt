package com.tony.opengbox.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.tony.opengbox.core.onboarding.PermissionItem

/**
 * 引导第二步：权限。
 *
 * 设计口径：
 * - **不阻塞** —— 任何一项都可以拒绝，右下角永远有"稍后再说"；
 * - **说清后果** —— 每条都写"不给会怎样"，而不是只报权限名；
 * - **按类型给动作** —— 运行时权限走系统弹窗，特殊权限直接跳对应设置页；
 * - 从设置页回来时状态要立刻刷新（[OnboardingScreen] 的 ON_RESUME 里重算）。
 */
@Composable
fun PermissionsPage(
    items: List<PermissionItem>,
    granted: Map<String, Boolean>,
    onGrantRuntime: () -> Unit,
    onOpenSettings: (PermissionItem) -> Unit,
) {
    val grantedCount = items.count { granted[it.id] == true }
    val missingRuntime = items.any { it.kind == PermissionItem.Kind.RUNTIME && granted[it.id] != true }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Text(
            text = "授予所需权限",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "已授予 $grantedCount / ${items.size}。这些只影响对应功能，全部可以之后在系统设置里改。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(20.dp))

        items.forEach { item ->
            PermissionRow(
                item = item,
                granted = granted[item.id] == true,
                onAction = {
                    if (item.kind == PermissionItem.Kind.RUNTIME) onGrantRuntime() else onOpenSettings(item)
                },
            )
            Spacer(Modifier.height(12.dp))
        }

        if (missingRuntime) {
            Spacer(Modifier.height(4.dp))
            OutlinedButton(onClick = onGrantRuntime, modifier = Modifier.fillMaxWidth()) {
                Text("一键授予运行时权限")
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "提示：特殊权限（悬浮窗 / 安装应用 / 无障碍）只能去系统设置页手动开启，开完返回即可。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PermissionRow(
    item: PermissionItem,
    granted: Boolean,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = if (granted) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            modifier = Modifier.size(40.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = if (granted) {
                        Icons.Outlined.CheckCircle
                    } else {
                        Icons.Outlined.RadioButtonUnchecked
                    },
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = if (granted) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = item.reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (granted) {
            Text(
                text = "已授予",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            TextButton(onClick = onAction) {
                Text(
                    if (item.kind == PermissionItem.Kind.RUNTIME) "授予" else "去开启",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}
