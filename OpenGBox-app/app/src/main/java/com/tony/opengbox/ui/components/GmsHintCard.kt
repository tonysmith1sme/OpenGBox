package com.tony.opengbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * "容器内还没有 GMS"的提示卡片。
 *
 * 正常情况下用户看不到它：内置 microG 会在首次启动时自动装进容器（见 `PresetProvisioner`）。
 * 它只在这两种情况下出现：
 * - 这个 APK 构建时没抓取内置包（`bundledAvailable = false`）；
 * - 内置包安装失败 / 被用户手动移除了。
 */
@Composable
fun GmsHintCard(
    modifier: Modifier = Modifier,
    bundledAvailable: Boolean = false,
    onOpenPresets: () -> Unit = {},
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Android,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(28.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "容器内还没有 Google 服务",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = if (bundledAvailable) {
                        "内置 microG 尚未装进容器：点右侧进入组件页安装（不需要在设备上装任何 APK）。"
                    } else {
                        "本 APK 未内置 microG：可在组件页在线下载，或从本地 APK 安装到容器。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            TextButton(onClick = onOpenPresets) { Text("去处理") }
        }
    }
}
