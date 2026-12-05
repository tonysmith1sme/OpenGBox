package com.tony.opengbox.ui.about

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tony.opengbox.core.update.GitHubUpdateClient
import com.tony.opengbox.core.update.UpdateCheck
import com.tony.opengbox.core.update.UpdateDownloader
import com.tony.opengbox.core.update.UpdateInstaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 关于页的"检查更新"状态机。
 *
 * 一条链路：查 GitHub Release → 比版本 → 自动下载 APK → 校验 → 交给系统安装器。
 * 每一步都要能在界面上**如实**反映，尤其这几种容易被忽略的情况：
 * - 仓库还没有任何 Release（GitHub 返回 404，不是网络错误）；
 * - 只有预发布版本（`/releases/latest` 也是 404，退化成列表里最新一条）；
 * - 系统还没允许"安装未知应用"（要引导去授权，而不是报错）。
 */
class UpdateViewModel(app: Application) : AndroidViewModel(app) {

    sealed interface Ui {
        data object Idle : Ui
        data object Checking : Ui
        data class NoRelease(val detail: String) : Ui
        data class UpToDate(val local: String, val latest: String) : Ui
        data class Downloading(
            val tag: String,
            val percent: Int,
            val stage: String,
            val bytes: Long,
            val total: Long,
        ) : Ui

        /** 下载完成并已拉起安装器（`auto = true`），或等待用户点"安装"。 */
        data class Ready(
            val tag: String,
            val notes: String,
            val apk: File,
            val installStarted: Boolean,
            val prerelease: Boolean,
        ) : Ui

        /** 需要先允许"安装未知应用"。 */
        data class NeedsPermission(val tag: String, val apk: File) : Ui
        data class Failed(val message: String) : Ui
    }

    private val client = GitHubUpdateClient()
    private val downloader = UpdateDownloader(getApplication())
    private val installer = UpdateInstaller(getApplication())

    private val _state = MutableStateFlow<Ui>(Ui.Idle)
    val state: StateFlow<Ui> = _state.asStateFlow()

    private var job: Job? = null

    /** 上次成功下载但没装成的包（供"去授权"后重试）。 */
    private var pendingApk: File? = null
    private var pendingTag: String = ""

    /**
     * 检查并（可选）自动下载 + 自动发起安装。
     *
     * @param localVersion 当前 `versionName`
     */
    fun checkForUpdates(localVersion: String, autoInstall: Boolean = true) {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            _state.value = Ui.Checking
            val abi = Build.SUPPORTED_ABIS?.firstOrNull()
            val check = withContext(Dispatchers.IO) {
                runCatching { client.check(localVersion, abi, preferDebug = isDebugSigned()) }
                    .getOrElse { UpdateCheck.Failed("检查失败：${it.javaClass.simpleName}: ${it.message}") }
            }
            when (check) {
                is UpdateCheck.NoRelease -> _state.value = Ui.NoRelease(
                    "该仓库还没有发布任何 Release（GitHub 返回 404）。",
                )

                is UpdateCheck.UpToDate -> _state.value = Ui.UpToDate(
                    localVersion,
                    com.tony.opengbox.core.update.VersionComparator.display(check.latestTag),
                )

                is UpdateCheck.Failed -> _state.value = Ui.Failed(check.message)

                is UpdateCheck.Available -> downloadAndInstall(check, autoInstall)
            }
        }
    }

    private suspend fun downloadAndInstall(check: UpdateCheck.Available, autoInstall: Boolean) {
        val tag = check.release.tag
        _state.value = Ui.Downloading(tag, 0, "准备下载", 0, check.apk.size)
        val downloaded = withContext(Dispatchers.IO) {
            runCatching {
                downloader.download(check.release, check.apk) { progress ->
                    _state.value = Ui.Downloading(
                        tag = tag,
                        percent = progress.percent.coerceIn(0, 100),
                        stage = progress.stage,
                        bytes = progress.bytes,
                        total = progress.total,
                    )
                }.getOrThrow()
            }
        }
        if (downloaded.isFailure) {
            _state.value = Ui.Failed(
                "下载失败：${downloaded.exceptionOrNull()?.message ?: "未知原因"}",
            )
            return
        }
        val apk = downloaded.getOrThrow()
        pendingApk = apk
        pendingTag = tag
        val notes = check.release.notes.trim()

        // 交给系统安装器之前先自己核对签名：装错包时用户只会看到系统那句
        // "更新包与已安装应用的签名不一致"，完全不知道该怎么办。
        when (val verdict = com.tony.opengbox.core.update.UpdateSignature.check(getApplication(), apk.absolutePath)) {
            is com.tony.opengbox.core.update.UpdateSignature.Verdict.Match -> Unit

            is com.tony.opengbox.core.update.UpdateSignature.Verdict.Mismatch -> {
                val debugHint = if (isDebugSigned()) {
                    "\n当前安装的是 debug 版：Release 里的 debug 包由 CI 用另一把调试密钥签名，" +
                        "与本机构建无法互相覆盖。请下载 signed release 包安装。"
                } else {
                    "\n请到 Release 页面手动下载 signed 包，或卸载后重装。"
                }
                _state.value = Ui.Failed(
                    "更新包（${check.apk.name}）与本机已安装版本签名不一致，已取消安装。\n" +
                        "已安装：${verdict.installed}… / 更新包：${verdict.incoming}…" + debugHint,
                )
                return
            }

            is com.tony.opengbox.core.update.UpdateSignature.Verdict.Unknown -> Unit
        }

        if (!autoInstall) {
            _state.value = Ui.Ready(tag, notes, apk, installStarted = false, check.release.prerelease)
            return
        }
        when (val result = installer.launch(apk)) {
            is UpdateInstaller.Result.Started ->
                _state.value = Ui.Ready(tag, notes, apk, installStarted = true, check.release.prerelease)

            is UpdateInstaller.Result.NeedsPermission ->
                _state.value = Ui.NeedsPermission(tag, apk)

            is UpdateInstaller.Result.Failed -> _state.value = Ui.Failed(result.message)
        }
    }

    /** 本机是 debug 签名还是正式签名：决定下 debug 包还是 release 包。 */
    private fun isDebugSigned(): Boolean = com.tony.opengbox.core.update.BuildIdentity
        .isDebugSigned(getApplication(), fallback = isDebuggable())

    /** 读不到签名时的兜底：debug 包一定是可调试的，正式包不是。 */
    private fun isDebuggable(): Boolean =
        (getApplication<android.app.Application>().applicationInfo.flags and
            android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** 用户点"安装"（Ready / NeedsPermission 之后）。 */
    fun installPending() {
        val apk = pendingApk ?: return
        when (val result = installer.launch(apk)) {
            is UpdateInstaller.Result.Started ->
                _state.value = Ui.Ready(pendingTag, "", apk, installStarted = true, prerelease = false)

            is UpdateInstaller.Result.NeedsPermission ->
                _state.value = Ui.NeedsPermission(pendingTag, apk)

            is UpdateInstaller.Result.Failed -> _state.value = Ui.Failed(result.message)
        }
    }

    /** 授权页回来后重试（由界面在 onResume/按钮里调用）。 */
    fun retryIfGranted() {
        if (_state.value is Ui.NeedsPermission && installer.canInstallPackages()) installPending()
    }

    /** 清掉已下载的包与状态（省缓存）。 */
    fun clearDownloaded() {
        pendingApk = null
        pendingTag = ""
        downloader.clear()
        _state.value = Ui.Idle
    }

    /** 已下载包的大小（显示用）。 */
    fun downloadedBytes(): Long = pendingApk?.length() ?: 0L
}
