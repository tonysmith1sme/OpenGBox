package com.tony.opengbox.core

import android.content.Context
import androidx.annotation.MainThread
import com.tony.opengbox.core.gms.GmsEnvironment
import com.tony.opengbox.core.integrity.IntegrityManager
import com.tony.opengbox.core.installer.ApkInspector
import com.tony.opengbox.core.installer.AppInstaller
import com.tony.opengbox.core.model.GmsStatus
import com.tony.opengbox.core.model.InstalledApp
import com.tony.opengbox.core.runtime.ContainerRuntime
import com.tony.opengbox.core.storage.AppRegistry
import com.tony.opengbox.core.storage.AppSettings
import com.tony.opengbox.core.storage.ContainerPaths

/**
 * 容器引擎门面：UI 层只跟它打交道。
 *
 * 所有路径都在应用私有目录下（`files/container/users/<id>/…`），不需要任何存储权限。
 */
class ContainerEngine private constructor(context: Context) {

    private val appContext = context.applicationContext

    val paths = ContainerPaths(appContext)
    val settings = AppSettings(appContext)
    val registry = AppRegistry(paths.registryFile(settings.currentUserId))
    val inspector = ApkInspector(appContext)
    val installer = AppInstaller(appContext, paths, registry, inspector)
    val runtime = ContainerRuntime(appContext)
    val gms = GmsEnvironment(appContext)
    val integrity = IntegrityManager(appContext)
    private val hostScanner = com.tony.opengbox.core.installer.HostAppScanner(appContext)

    fun apps(): List<InstalledApp> =
        registry.list().sortedBy { it.label.lowercase() }

    /** 宿主已安装、但还没进容器库的应用（"可克隆"列表）。 */
    fun importableHostApps(): List<com.tony.opengbox.core.installer.HostApp> {
        val installed = registry.list().map { it.packageName }.toSet()
        return hostScanner.scan(excludePackages = installed)
    }

    fun gmsStatus(): GmsStatus = gms.detect()

    /** 容器占用空间（APK + 图标）。 */
    fun usedBytes(): Long = runCatching {
        paths.appsDir(settings.currentUserId).walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }.getOrDefault(0L)

    @MainThread
    companion object {
        @Volatile
        private var instance: ContainerEngine? = null

        fun get(context: Context): ContainerEngine =
            instance ?: synchronized(this) {
                instance ?: ContainerEngine(context).also { instance = it }
            }
    }
}
