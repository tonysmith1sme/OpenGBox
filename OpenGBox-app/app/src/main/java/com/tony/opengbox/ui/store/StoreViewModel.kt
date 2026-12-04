package com.tony.opengbox.ui.store

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.installer.InstallOutcome
import com.tony.opengbox.core.store.StoreApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class StoreItemUi(
    val app: StoreApp,
    val installedVersion: String? = null,
    val hasUpdate: Boolean = false,
    val installing: Boolean = false,
    val progress: Int = 0,
    val stage: String = "",
    val error: String? = null,
)

data class StoreUiState(
    val items: List<StoreItemUi> = emptyList(),
    val catalogUrl: String = "",
    val loading: Boolean = false,
    val source: String = "",
    val message: String? = null,
)

class StoreViewModel(app: Application) : AndroidViewModel(app) {

    private val engine = ContainerEngine.get(app)
    private val _state = MutableStateFlow(StoreUiState(catalogUrl = engine.store.catalogSource()))
    val state: StateFlow<StoreUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, message = null)
            val result = engine.store.fetchCatalog()
            result.onSuccess { catalog ->
                val installed = withContext(Dispatchers.IO) {
                    catalog.apps.associate { it.packageName to engine.registry.find(it.packageName)?.versionName }
                }
                // 更新检查：目录版本 vs 容器登记版本（多开以 1 号实例为准）
                val updates = engine.store.checkUpdates(catalog.apps).getOrNull().orEmpty()
                    .associateBy { it.app.packageName }
                _state.value = _state.value.copy(
                    items = catalog.apps.map { app ->
                        StoreItemUi(
                            app = app,
                            installedVersion = installed[app.packageName],
                            hasUpdate = updates[app.packageName]?.hasUpdate == true,
                        )
                    },
                    loading = false,
                    source = catalog.releaseTag.ifBlank { engine.store.catalogSource() },
                    message = if (catalog.apps.isEmpty()) "目录为空：请在下方填写目录地址，或把 catalog.json 放进 assets/store/" else null,
                )
            }.onFailure { e ->
                _state.value = _state.value.copy(loading = false, message = "读取目录失败：${e.message}")
            }
        }
    }

    fun saveCatalogUrl(url: String) {
        engine.store.let { _ -> }
        val settings = com.tony.opengbox.core.store.StoreSettings(getApplication())
        settings.catalogUrl = url
        _state.value = _state.value.copy(catalogUrl = url)
        refresh()
    }

    fun install(item: StoreItemUi) {
        viewModelScope.launch {
            update(item.app) { it.copy(installing = true, progress = 0, stage = "准备中", error = null) }
            val outcome = engine.store.install(item.app) { progress ->
                update(item.app) { it.copy(progress = progress.percent, stage = progress.stage) }
            }
            when (outcome) {
                is InstallOutcome.Success -> {
                    update(item.app) {
                        it.copy(installing = false, progress = 100, installedVersion = outcome.app.versionName)
                    }
                    _state.value = _state.value.copy(message = "已安装 ${outcome.app.label}")
                }

                is InstallOutcome.Failure -> {
                    update(item.app) { it.copy(installing = false, error = outcome.reason) }
                }
            }
        }
    }

    fun consumeMessage() {
        _state.value = _state.value.copy(message = null)
    }

    private fun update(app: StoreApp, block: (StoreItemUi) -> StoreItemUi) {
        _state.value = _state.value.copy(
            items = _state.value.items.map { if (it.app.id == app.id) block(it) else it },
        )
    }
}
