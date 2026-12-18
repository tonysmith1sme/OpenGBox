package com.tony.opengbox.ui.home

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.installer.InstallOutcome
import com.tony.opengbox.core.engine.model.GmsStatus
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.proxy.LaunchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.tony.opengbox.core.engine.proxy.*
import com.tony.opengbox.core.engine.systemservice.*

data class ProvisionUi(
    val running: Boolean = false,
    val stage: String = "",
    val percent: Int = 0,
    val error: String? = null,
) {
    val visible: Boolean get() = running || error != null
}

data class HomeUiState(
    val apps: List<InstalledApp> = emptyList(),
    val gms: GmsStatus? = null,
    val usedBytes: Long = 0L,
    val query: String = "",
    val loading: Boolean = true,
    val installing: Boolean = false,
    /** 正在安装的应用名（安装期间给用户看的，避免"点了没反应"）。 */
    val installingLabel: String = "",
    /** 由内置资产装进来的包：列表里打「内置」标记，但**不过滤**。 */
    val bundledPackages: Set<String> = emptySet(),
    val hostApps: List<com.tony.opengbox.core.installer.HostApp> = emptyList(),
    val loadingHostApps: Boolean = false,
    val integrityReport: com.tony.opengbox.core.engine.gms.proxy.IntegrityReport? = null,
    val provision: ProvisionUi = ProvisionUi(),
    val bundledAvailable: Boolean = false,
    val message: String? = null,
) {
    val visibleApps: List<InstalledApp>
        get() {
            val matched = if (query.isBlank()) apps else apps.filter {
                it.label.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true)
            }
            return com.tony.opengbox.core.engine.model.AppListOrder
                .arrange(matched, bundledPackages)
                .map { it.app }
        }

    /** 与 [visibleApps] 同序的「内置」标记，供列表打徽章。 */
    val visibleBundledFlags: Map<String, Boolean>
        get() = com.tony.opengbox.core.engine.model.AppListOrder
            .arrange(visibleApps, bundledPackages)
            .associate { it.app.instanceKey to it.bundled }
}

class HomeViewModel(app: Application) : AndroidViewModel(app) {

    private val engine = ContainerEngine.get(app)
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    init {
        provisionBundled()
        refresh()
    }

    /**
     * 首装即就绪：把 APK 内置的 microG 装进容器（GBox 的行为）。
     *
     * 已就绪时只读一次登记表；用户手动删掉 microG 后下次启动会自动补装。
     */
    fun provisionBundled() {
        viewModelScope.launch {
            val upToDate = withContext(Dispatchers.IO) {
                runCatching { engine.provisioner.isUpToDate() }.getOrDefault(true)
            }
            if (upToDate) {
                _state.value = _state.value.copy(provision = ProvisionUi())
                return@launch
            }
            _state.value = _state.value.copy(
                provision = ProvisionUi(running = true, stage = "正在准备内置 microG"),
            )
            val summary = engine.provisioner.ensureInstalled { stage, percent ->
                _state.value = _state.value.copy(
                    provision = _state.value.provision.copy(stage = stage, percent = percent),
                )
            }
            val failed = summary.failed
            _state.value = _state.value.copy(
                provision = ProvisionUi(
                    running = false,
                    percent = 100,
                    stage = if (failed.isEmpty()) "内置组件已就绪" else "部分组件安装失败",
                    error = failed.firstOrNull()?.let { (name, reason) -> "$name：$reason" },
                ),
                message = when {
                    failed.isNotEmpty() -> "内置 microG 安装失败：${failed.first().second}"
                    summary.changed -> "已内置 microG ${summary.tag ?: ""}，容器已就绪"
                    else -> _state.value.message
                },
            )
            refresh()
        }
    }

    fun dismissProvisionError() {
        _state.value = _state.value.copy(provision = ProvisionUi())
    }

    private data class Snapshot(
        val apps: List<InstalledApp>,
        val bundledPackages: Set<String>,
        val gms: GmsStatus,
        val used: Long,
        val available: Boolean,
    )

    fun refresh() {
        viewModelScope.launch {
            val snap = withContext(Dispatchers.IO) {
                Snapshot(
                    // 不过滤：装成功就必须看得到（内置的只做标记，排在后面）
                    apps = engine.apps(),
                    bundledPackages = runCatching { engine.provisionedPackages() }
                        .getOrDefault(emptySet()),
                    gms = engine.gmsStatus(),
                    used = engine.usedBytes(),
                    available = runCatching { engine.presets.bundledAvailable() }.getOrDefault(false),
                )
            }
            _state.value = _state.value.copy(
                apps = snap.apps,
                bundledPackages = snap.bundledPackages,
                gms = snap.gms,
                usedBytes = snap.used,
                bundledAvailable = snap.available,
                loading = false,
            )
        }
    }

    fun onQueryChange(query: String) {
        _state.value = _state.value.copy(query = query)
    }

    fun install(uri: Uri) {
        viewModelScope.launch {
            _state.value = _state.value.copy(
                installing = true,
                installingLabel = guessLabel(uri),
                message = null,
            )
            when (val r = engine.installer.install(uri)) {
                is InstallOutcome.Success -> {
                    refresh()
                    _state.value = _state.value.copy(
                        installing = false,
                        installingLabel = "",
                        message = if (r.reinstalled) "已覆盖安装 ${r.app.label}" else "已添加 ${r.app.label}",
                    )
                }

                is InstallOutcome.Failure -> {
                    _state.value = _state.value.copy(
                        installing = false,
                        installingLabel = "",
                        message = "安装失败：${r.reason}",
                    )
                }
            }
        }
    }

    /** 安装期间先给个名字（真正解析在安装流程里），避免横幅空着。 */
    private fun guessLabel(uri: Uri): String {
        val name = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        return name.removeSuffix(".apk").takeIf { it.isNotBlank() } ?: "所选安装包"
    }

    fun uninstall(app: InstalledApp, onDone: () -> Unit) {
        viewModelScope.launch {
            val removed = engine.installer.uninstall(app.packageName, app.instanceId, app.userId)
            refresh()
            _state.value = _state.value.copy(message = if (removed) {
                "已移除 ${app.displayLabel}"
            } else {
                "无法移除 ${app.displayLabel}，请关闭该应用后重试"
            })
            if (removed) onDone()
        }
    }

    /** 多开：为已有应用创建独立实例（独立数据目录/槽位/uid）。 */
    fun cloneInstance(app: InstalledApp) {
        viewModelScope.launch {
            _state.value = _state.value.copy(
                installing = true,
                installingLabel = app.label,
                message = null,
            )
            when (val r = engine.installer.createInstance(app)) {
                is InstallOutcome.Success -> {
                    refresh()
                    _state.value = _state.value.copy(
                        installing = false,
                        installingLabel = "",
                        message = "已创建多开：${r.app.displayLabel}",
                    )
                }

                is InstallOutcome.Failure -> {
                    _state.value = _state.value.copy(
                        installing = false,
                        installingLabel = "",
                        message = "多开失败：${r.reason}",
                    )
                }
            }
        }
    }

    /** 添加到桌面（容器应用的快捷方式）。 */
    fun addShortcut(app: InstalledApp) {
        val result = com.tony.opengbox.core.engine.systemservice.Shortcuts.publish(getApplication(), app)
        _state.value = _state.value.copy(message = result.note)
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
            when (val r = engine.installer.importFromHost(app.apkPath, expectedPackage = app.packageName)) {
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
