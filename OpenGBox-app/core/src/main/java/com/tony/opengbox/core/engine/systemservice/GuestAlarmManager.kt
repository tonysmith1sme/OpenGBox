package com.tony.opengbox.core.engine.systemservice

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IInterface
import android.os.ResultReceiver
import com.tony.opengbox.core.engine.model.InstalledApp
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Android 14 added package-wide cancellation. All guests share the host
 * package. Give each guest Context its own manager and translate only that
 * operation to individual cancellations. The system remains the scheduler.
 */
internal object GuestAlarmManager {
    private val serviceField by lazy {
        AlarmManager::class.java.getDeclaredField("mService").apply { isAccessible = true }
    }
    private val serviceType get() = serviceField.type

    private fun Method.forward(target: Any, args: Array<out Any?>): Any? = try {
        invoke(target, *args)
    } catch (cause: InvocationTargetException) {
        throw cause.targetException
    }

    fun create(host: Context, system: AlarmManager, app: InstalledApp): AlarmManager {
        if (android.os.Build.VERSION.SDK_INT < 34) return system
        val isolated = host.createConfigurationContext(android.content.res.Configuration())
        val manager = requireNotNull(isolated.getSystemService(AlarmManager::class.java))
        check(manager !== system) { "Context returned a shared alarm manager" }
        val service = requireNotNull(serviceField.get(manager))
        val cancellingListener = ThreadLocal<IInterface>()
        val scoped = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(serviceType)) { _, method, incoming ->
            val args = incoming.orEmpty()
            when (method.name) {
                "removeAll", "cancelAll" -> {
                    // Never send a package-wide operation to the platform, even
                    // when the registry is empty or the caller was uninstalled.
                    GuestAlarmRegistry.cancel(host, app)
                    null
                }
                "set", "remove" -> {
                    val index = method.parameterTypes.indexOfFirst { it.name == "android.app.IAlarmListener" }
                    if (method.name == "remove") cancellingListener.get()?.let { listener ->
                        // The framework chooses the single-remove signature.
                        // Keep its arguments except the two mutually exclusive targets.
                        require(index >= 0 && method.parameterTypes[index].isInstance(listener))
                        val one = Array<Any?>(args.size) { i -> when {
                            i == index -> listener
                            args[i] is PendingIntent -> null
                            else -> args[i]
                        } }
                        return@newProxyInstance method.forward(service, one)
                    }
                    val result = method.forward(service, args)
                    val operation = args.filterIsInstance<PendingIntent>().firstOrNull()
                    val listener = args.getOrNull(index) as? IInterface
                    if (operation != null || listener != null) {
                        val timing = if (method.name == "set") args.filterIsInstance<Long>() else emptyList()
                        // Listeners die with their process. Keep cancellation
                        // next to the original callback, passing only a signal.
                        val cancel = if (listener != null && method.name == "set") object : ResultReceiver(null) {
                            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                                // A private, unscheduled address invokes the manager's
                                // public cancel operation. No broadcast is ever sent.
                                val address = Intent("opengbox.remove." + java.util.UUID.randomUUID())
                                    .setPackage(host.packageName)
                                val single = PendingIntent.getBroadcast(host, 0, address, PendingIntent.FLAG_IMMUTABLE)
                                cancellingListener.set(listener)
                                try { manager.cancel(single) }
                                finally { cancellingListener.remove(); single.cancel() }
                            }
                        } else null
                        GuestAlarmRegistry.record(host, app, operation, listener?.asBinder(), cancel, method.name == "set",
                            args.filterIsInstance<Int>().firstOrNull(), timing)
                    }
                    result
                }
                else -> method.forward(service, args)
            }
        }
        serviceField.set(manager, scoped)
        check(serviceField.get(manager) === scoped && serviceField.get(system) !== scoped)
        return manager
    }
}
