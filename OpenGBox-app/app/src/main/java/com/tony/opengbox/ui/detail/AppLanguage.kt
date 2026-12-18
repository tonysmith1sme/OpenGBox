package com.tony.opengbox.ui.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.storage.GuestLocaleStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AppLanguage(app: InstalledApp, store: GuestLocaleStore) {
    val owner = app.processKey
    var value by remember(owner) { mutableStateOf<String?>(null) }
    var editing by rememberSaveable(owner) { mutableStateOf(false) }
    var draft by rememberSaveable(owner) { mutableStateOf("") }
    var busy by remember(owner) { mutableStateOf(false) }
    var failed by remember(owner) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(owner) { value = withContext(Dispatchers.IO) { store.get(app) } }

    TextButton(
        enabled = value != null,
        onClick = { draft = value.orEmpty(); failed = false; editing = true },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("应用语言 · " + (value?.ifBlank { "跟随容器" } ?: "读取中"))
    }
    if (!editing) return
    val tags = remember(draft) { runCatching { GuestLocaleStore.normalize(draft) }.getOrNull() }
    AlertDialog(
        onDismissRequest = { if (!busy) editing = false },
        title = { Text("${app.displayLabel} 的语言") },
        text = {
            Column {
                Text("只影响当前实例。按优先顺序输入语言代码，用英文逗号分隔。新打开的页面会使用应用支持的语言。")
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it; failed = false },
                    label = { Text("语言代码") },
                    placeholder = { Text("zh-Hant-TW,en-US") },
                    singleLine = true,
                    enabled = !busy,
                    isError = tags == null || failed,
                    supportingText = {
                        Text(when {
                            failed -> "保存失败，请重试"
                            tags == null -> "请检查语言代码和逗号"
                            tags.isBlank() -> "跟随容器语言"
                            else -> tags
                        })
                    },
                )
                TextButton(onClick = { draft = ""; failed = false }, enabled = !busy) { Text("跟随容器") }
            }
        },
        confirmButton = {
            TextButton(enabled = tags != null && !busy, onClick = {
                val next = tags ?: return@TextButton
                busy = true
                scope.launch {
                    val saved = withContext(Dispatchers.IO) { runCatching { store.set(app, next) }.isSuccess }
                    busy = false
                    failed = !saved
                    if (saved) {
                        value = next
                        editing = false
                    }
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = { editing = false }, enabled = !busy) { Text("取消") } },
    )
}
