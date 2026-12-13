package com.tony.opengbox.core.engine.client

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build

/** Mirrors GBox client/k.H0: install the guest XML before guest initialization. */
internal object GuestNetworkSecurity {
    fun beforeService(context: Context, log: (String) -> Unit) {
        if (Build.VERSION.SDK_INT < 30 || context.packageName !in setOf(
                "com.google.android.gms", "com.google.android.gsf", "com.android.vending")) return
        replace(context, "handleNewApplication", false, log)
    }

    fun install(context: Context, log: (String) -> Unit) {
        if (Build.VERSION.SDK_INT < 24) return
        replace(context, "install", true, log)
    }

    @Synchronized
    private fun replace(context: Context, method: String, requireXml: Boolean, log: (String) -> Unit) {
        runCatching {
            val resource = com.tony.opengbox.core.engine.reflect.NativeFields.find(ApplicationInfo::class.java, "networkSecurityConfigRes", "I")
                .apply { isAccessible = true }.getInt(context.applicationInfo)
            if (requireXml && resource == 0) return
            // Resolve through the guest AssetManager before replacing global state.
            if (resource != 0) context.resources.getXml(resource).close()
            val config = Class.forName("android.security.net.config.ApplicationConfig")
            val singleton = com.tony.opengbox.core.engine.reflect.NativeFields.find(config, "sInstance", "Landroid/security/net/config/ApplicationConfig;", true)
            val provider = Class.forName("android.security.net.config.NetworkSecurityConfigProvider")
            val install = com.tony.opengbox.core.engine.reflect.NativeMethods.staticContextMethod(provider, method)
            val previous = singleton.get(null)
            try {
                singleton.set(null, null)
                install.invoke(null, context)
                check(singleton.get(null) != null) { "ApplicationConfig not initialized" }
                log("Guest NetworkSecurityConfig $method ready for ${context.packageName}")
            } catch (failure: Throwable) {
                // Some Android versions update sInstance before provider insertion
                // throws. Keep that valid guest instance; otherwise restore host.
                if (singleton.get(null) == null) {
                    singleton.set(null, previous)
                    throw (failure.cause ?: failure)
                }
                val cause = failure.cause ?: failure
                log("Guest NetworkSecurityConfig ready for ${context.packageName}; provider install reported ${cause.javaClass.simpleName}: ${cause.message?.take(160)}")
            }
        }.onFailure {
            log("Guest NetworkSecurityConfig: ${it.javaClass.simpleName}: ${it.message?.take(160)}")
        }
    }
}
