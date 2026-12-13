package com.tony.opengbox.core.installer

import android.content.pm.PackageInstaller
import com.tony.opengbox.core.engine.reflect.HiddenApi
import java.lang.reflect.Proxy
import android.content.Context

/** Fail closed until virtual sessions are available; never expose host writes. */
object IsolatedPackageInstaller {
    @Volatile private var host: Context? = null
    fun initialize(context: Context) { host = context }
    @JvmStatic
    fun create(base: PackageInstaller): PackageInstaller {
        val iface = Class.forName("android.content.pm.IPackageInstaller")
        val blocker = VirtualInstallSessions(requireNotNull(host) { "Container installer not initialized" }).proxy(iface)
        return requireNotNull(InstallerTransport.create(blocker, requireNotNull(host).packageName, 0)) {
            "Cannot construct isolated installer"
        }
    }
}
