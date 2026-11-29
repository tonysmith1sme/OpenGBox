package com.tony.opengbox.ui.home

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.installer.InstallOutcome
import com.tony.opengbox.core.model.GmsStatus
import com.tony.opengbox.core.model.InstalledApp
import com.tony.opengbox.core.runtime.LaunchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class HomeUiState(
    val apps: List<InstalledApp> = emptyList(),
    val gms: GmsStatus? = null,
    val usedBytes: Long = 0L,
    val query: String = "",
    val loading: Boolean = true,
    val installing: Boolean = false,
    val hostApps: List<com.tony.opengbox.core.installer.HostApp> = emptyList(),
    val loadingHostApps: Boolean = false,
    val integrityReport: com.tony.opengbox.core.integrity.IntegrityReport? = null,
    val message: String? = null,
) {
    val visibleApps: List<InstalledApp>
        get() = if (query.isBlank()) apps else apps.filter {
            it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }
}

class HomeViewModel(app: Application) : AndroidViewModel(app) {

    private val engine = ContainerEngine.get(app)
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val (apps, gms, used) = withContext(Dispatchers.IO) {
                Triple(engine.apps(), engine.gmsStatus(), engine.usedBytes())
            }
            _state.value = _state.value.copy(
                apps = apps,
                gms = gms,
                usedBytes = used,
                loading = false,
            )
        }
    }

    fun onQueryChange(query: String) {
        _state.value = _state.value.copy(query = query)
    }

    fun install(uri: Uri) {
        viewModelScope.launch {
            _state.value = _state.value.copy(installing = true, message = null)
            when (val r = engine.installer.install(uri)) {
                is InstallOutcome.Success -> {
                    refresh()
                    _state.value = _state.value.copy(
                        installing = false,
                        message = if (r.reinstalled) "已覆盖安装 ${r.app.label}" else "已添加 ${r.app.label}",
                    )
                }

                is InstallOutcome.Failure -> {
                    _state.value = _state.value.copy(installing = false, message = "安装失败：${r.reason}")
                }
            }
        }
    }

    fun uninstall(app: InstalledApp, onDone: () -> Unit) {
        viewModelScope.launch {
            engine.installer.uninstall(app.packageName)
            refresh()
            _state.value = _state.value.copy(message = "已移除 ${app.label}")
            onDone()
        }
    }

    fun launch(app: InstalledApp) {
        when (val r = engine.runtime.launch(app)) {
            is LaunchResult.Failed -> _state.value = _state.value.copy(message = "启动失败：${r.reason}")
            else -> _state.value = _state.value.copy(message = null)
        }
    }

    fun consumeMessage() {
        _state.value = _state.value.copy(message = null)
    }

    /** 扫描某个应用的完整性校验依赖（Play Integrity / SafetyNet / DroidGuard…）。 */
    fun scanIntegrity(app: InstalledApp) {
        viewModelScope.launch {
            val report = engine.integrity.scan(app, force = true)
            _state.value = _state.value.copy(integrityReport = report)
        }
    }

    fun consumeIntegrityReport() {
        _state.value = _state.value.copy(integrityReport = null)
    }

    /** 扫描宿主已安装应用（"可克隆"列表）。 */
    fun loadHostApps() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loadingHostApps = true)
            val list = withContext(Dispatchers.IO) { engine.importableHostApps() }
            _state.value = _state.value.copy(hostApps = list, loadingHostApps = false)
        }
    }

    /** 从宿主导入（克隆）：复制系统 APK 进容器库。 */
    fun importHost(app: com.tony.opengbox.core.installer.HostApp) {
        viewModelScope.launch {
            _state.value = _state.value.copy(installing = true, message = null)
            when (val r = engine.installer.importFromHost(app.apkPath)) {
                is InstallOutcome.Success -> {
                    refresh()
                    _state.value = _state.value.copy(
                        installing = false,
                        message = "已导入 ${r.app.label}",
                    )
                }

                is InstallOutcome.Failure -> {
                    _state.value = _state.value.copy(installing = false, message = "导入失败：${r.reason}")
                }
            }
        }
    }
}
