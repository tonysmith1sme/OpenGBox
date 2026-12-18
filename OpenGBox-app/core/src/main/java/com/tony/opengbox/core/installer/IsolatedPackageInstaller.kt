package com.tony.opengbox.core.installer

import android.content.pm.PackageInstaller
import com.tony.opengbox.core.engine.reflect.HiddenApi
import java.lang.reflect.Proxy
import android.content.Context

/** Only the private session transport is exposed to guests. */
object IsolatedPackageInstaller {
    @Volatile private var host: Context? = null
    fun initialize(context: Context) { host = context }
    @JvmStatic
    fun create(base: PackageInstaller): PackageInstaller = create(base, requireNotNull(host).packageName, 0)

    @JvmStatic @JvmOverloads
    fun create(base: PackageInstaller, installerPackage: String, userId: Int, instanceId: Int = 1): PackageInstaller {
        require(userId >= 0 && instanceId > 0 && installerPackage.isNotBlank())
        val iface = Class.forName("android.content.pm.IPackageInstaller")
        val blocker = VirtualInstallSessions(requireNotNull(host) { "Container installer not initialized" },
            installerPackage, userId, instanceId).proxy(iface)
        return requireNotNull(InstallerTransport.create(blocker, installerPackage, userId)) {
            "Cannot construct isolated installer"
        }
    }
}
