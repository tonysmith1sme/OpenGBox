package com.tony.opengbox.ui.access

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.extension.access.AccessibilityConfig
import com.tony.opengbox.core.engine.extension.access.AccessibilityRegistry
import com.tony.opengbox.core.engine.extension.access.AccessibilityRouter
import com.tony.opengbox.core.engine.extension.access.AccessibilitySettingsStore
import com.tony.opengbox.core.engine.extension.access.AccessibilitySupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AccessibilityItemUi(
    val entry: AccessibilityRegistry.Entry,
    val enabled: Boolean,
)

data class AccessibilityUiState(
    val hostEnabled: Boolean = false,
    val hostNote: String = "",
    val items: List<AccessibilityItemUi> = emptyList(),
    val loading: Boolean = true,
    val message: String? = null,
)

/**
 * 无障碍代理页：列出容器内声明了无障碍服务的应用，逐个启用/停用。
 *
 * 前提：宿主自己的无障碍服务必须在系统设置里启用（[AccessibilitySupport.status]）。
 */
class AccessibilityViewModel(app: Application) : AndroidViewModel(app) {

    private val engine = ContainerEngine.get(app)
    private val registry = AccessibilityRegistry(app)
    private val store = AccessibilitySettingsStore(app)

    private val _state = MutableStateFlow(AccessibilityUiState())
    val state: StateFlow<AccessibilityUiState> = _state.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            val status = AccessibilitySupport.status(getApplication())
            val entries = withContext(Dispatchers.IO) {
                engine.apps().flatMap { app -> registry.scan(app) }
            }
            _state.value = _state.value.copy(
                hostEnabled = status.enabled,
                hostNote = status.note,
                items = entries.map { AccessibilityItemUi(it, store.isEnabled(it.key)) },
                loading = false,
            )
        }
    }

    fun toggle(entry: AccessibilityRegistry.Entry, enabled: Boolean) {
        store.setEnabled(entry.key, enabled)
        // 配置先存一份默认值（真正的事件类型来自 guest XML，这里留默认=全部）
        store.saveConfig(entry.key, AccessibilityConfig())
        _state.value = _state.value.copy(
            items = _state.value.items.map {
                if (it.entry.key == entry.key) it.copy(enabled = enabled) else it
            },
            message = if (enabled) "已启用 ${entry.className}" else "已停用 ${entry.className}",
        )
        AccessibilityRouter.refresh(getApplication())
    }

    fun reloadHostStatus() {
        val status = AccessibilitySupport.status(getApplication())
        _state.value = _state.value.copy(hostEnabled = status.enabled, hostNote = status.note)
    }

    fun consumeMessage() {
        _state.value = _state.value.copy(message = null)
    }
}
