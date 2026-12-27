package com.tony.opengbox.ui.preset

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.installer.InstallOutcome
import com.tony.opengbox.core.preset.BundledPreset
import com.tony.opengbox.core.preset.PresetCatalog
import com.tony.opengbox.core.preset.PresetPackage
import com.tony.opengbox.core.preset.PresetRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PresetItemUi(
    val preset: PresetPackage,
    val installedVersion: String? = null,
    val certificateSummary: String? = null,
    val latest: PresetRelease? = null,
    val resolving: Boolean = false,
    val installing: Boolean = false,
    val progress: Int = 0,
    val error: String? = null,
)

/** 内置（随 APK 自带）的 microG 条目。 */
data class BundledItemUi(
    val preset: BundledPreset,
    val installedVersion: String? = null,
    val installing: Boolean = false,
    val progress: Int = 0,
    val stage: String = "",
    val error: String? = null,
) {
    val needsUpdate: Boolean
        get() = installedVersion == null
}

data class PresetUiState(
    val items: List<PresetItemUi> = PresetCatalog.ALL.map { PresetItemUi(it) },
    val bundled: List<BundledItemUi> = emptyList(),
    val bundledReleaseTag: String? = null,
    val bundledChecked: Boolean = false,
    val playStoreVersion: String? = null,
    val message: String? = null,
)

class PresetViewModel(app: Application) : AndroidViewModel(app) {

    private val engine = ContainerEngine.get(app)
    private val _state = MutableStateFlow(PresetUiState())
    val state: StateFlow<PresetUiState> = _state.asStateFlow()

    init {
        loadBundled()
        refreshInstalled()
        resolveLatest()
    }

    /** 读 APK 内置的 microG 清单（构建时抓取过才有）。 */
    private fun loadBundled() {
        val presets = runCatching { engine.presets.bundledPresets() }.getOrDefault(emptyList())
        val tag = runCatching { engine.presets.bundledReleaseTag() }.getOrNull()
        _state.value = _state.value.copy(
            bundled = presets.map { BundledItemUi(it) },
            bundledReleaseTag = tag,
            bundledChecked = true,
        )
    }

    fun refreshInstalled() {
        val items = _state.value.items.map { item ->
            val installed = engine.presets.installedVersion(item.preset.packageName)
            item.copy(
                installedVersion = installed?.first,
                certificateSummary = if (item.preset == PresetCatalog.MICROG_SERVICES) {
                    engine.presets.microGCertificateSummary()
                } else null,
            )
        }
        val bundled = _state.value.bundled.map { item ->
            val installed = engine.presets.installedVersion(item.preset.packageName)
            item.copy(installedVersion = installed?.first)
        }
        _state.value = _state.value.copy(
            items = items, bundled = bundled, playStoreVersion = engine.presets.playStoreVersion(),
        )
    }

    fun resolveLatest() {
        PresetCatalog.ALL.forEach { preset ->
            viewModelScope.launch {
                update(preset) { it.copy(resolving = true, error = null) }
                val result = engine.presets.resolveLatest(preset)
                update(preset) { item ->
                    item.copy(
                        resolving = false,
                        latest = result.getOrNull(),
                        error = result.exceptionOrNull()?.message,
                    )
                }
            }
        }
    }

    fun install(preset: PresetPackage) {
        viewModelScope.launch {
            update(preset) { it.copy(installing = true, progress = 0, error = null) }

            val release = engine.presets.resolveLatest(preset).getOrElse { e ->
                update(preset) { it.copy(installing = false, error = e.message) }
                return@launch
            }

            val apk = engine.presets.download(release) { progress ->
                update(preset) { it.copy(progress = progress.percent) }
            }.getOrElse { e ->
                update(preset) { it.copy(installing = false, error = e.message) }
                return@launch
            }

            val outcome = engine.presets.install(preset, apk)
            apk.delete()
            when (outcome) {
                is InstallOutcome.Success -> {
                    refreshInstalled()
                    _state.value = _state.value.copy(message = "已安装 ${outcome.app.label}")
                    update(preset) { it.copy(installing = false, progress = 100) }
                }

                is InstallOutcome.Failure -> {
                    update(preset) { it.copy(installing = false, error = outcome.reason) }
                }
            }
        }
    }

    fun installFromUri(uri: Uri) {
        viewModelScope.launch {
            when (val outcome = engine.presets.installFromUri(uri)) {
                is InstallOutcome.Success -> {
                    refreshInstalled()
                    _state.value = _state.value.copy(message = "已安装 ${outcome.app.label}")
                }

                is InstallOutcome.Failure -> {
                    _state.value = _state.value.copy(message = "安装失败：${outcome.reason}")
                }
            }
        }
    }

    /**
     * 装内置 microG：不用下载、不用在设备上安装任何外部 APK。
     * 适配"包管理器禁止安装 microG"的环境（鸿蒙 NEXT + 卓易通等）。
     */
    fun installBundled(item: BundledItemUi) {
        viewModelScope.launch {
            updateBundled(item.preset) { it.copy(installing = true, progress = 0, stage = "准备中", error = null) }
            val result = engine.presets.installBundled(item.preset) { progress ->
                updateBundled(item.preset) {
                    it.copy(progress = progress.percent, stage = progress.stage)
                }
            }
            result.onSuccess { message ->
                refreshInstalled()
                updateBundled(item.preset) { it.copy(installing = false, progress = 100, stage = "") }
                _state.value = _state.value.copy(message = message)
            }.onFailure { e ->
                updateBundled(item.preset) {
                    it.copy(installing = false, error = e.message ?: e.javaClass.simpleName)
                }
            }
        }
    }

    fun consumeMessage() {
        _state.value = _state.value.copy(message = null)
    }

    private fun update(preset: PresetPackage, block: (PresetItemUi) -> PresetItemUi) {
        val items = _state.value.items.map { if (it.preset.packageName == preset.packageName) block(it) else it }
        _state.value = _state.value.copy(items = items)
    }

    private fun updateBundled(preset: BundledPreset, block: (BundledItemUi) -> BundledItemUi) {
        val bundled = _state.value.bundled.map { if (it.preset.id == preset.id) block(it) else it }
        _state.value = _state.value.copy(bundled = bundled)
    }
}
