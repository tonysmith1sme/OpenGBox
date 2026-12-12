package com.tony.opengbox.core.installer

import android.content.pm.PackageInstaller
import com.tony.opengbox.core.engine.reflect.HiddenApi
import java.lang.reflect.Proxy

/** Fail closed until virtual sessions are available; never expose host writes. */
object IsolatedPackageInstaller {
    @JvmStatic
    fun create(base: PackageInstaller): PackageInstaller {
        val iface = Class.forName("android.content.pm.IPackageInstaller")
        val blocker = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, _ ->
            when (method.name) {
                "toString" -> "ContainerPackageInstaller(unavailable)"
                "hashCode" -> System.identityHashCode(base)
                "equals" -> false
                else -> throw UnsupportedOperationException("Virtual install sessions are not ready: ${method.name}")
            }
        }
        val constructor = PackageInstaller::class.java.declaredConstructors.firstOrNull {
            it.parameterTypes.any { type -> type == iface }
        } ?: error("Cannot construct isolated PackageInstaller")
        constructor.isAccessible = true
        val values = constructor.parameterTypes.map { type ->
            when {
                type == iface -> blocker
                type == String::class.java -> "com.tony.opengbox"
                type == Int::class.javaPrimitiveType -> 0
                type == Boolean::class.javaPrimitiveType -> false
                else -> null
            }
        }.toTypedArray()
        return constructor.newInstance(*values) as PackageInstaller
    }
}
