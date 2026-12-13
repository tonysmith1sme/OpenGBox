package com.tony.opengbox.core.engine.spoof

import android.os.WorkSource
import android.os.IBinder

/** GBox z1 attribution adaptation; real power operations and errors are preserved. */
object PowerServiceAdapter {
    fun install(hostPackage: String, log: (String) -> Unit): ServiceBinderSpoofer.Result =
        ServiceBinderSpoofer.install(
            serviceName = "power",
            interfaceName = "android.os.IPowerManager",
            label = "power",
            log = log,
            propagateFailures = true,
        ) { method, args, _, _ ->
            when (method) {
                "acquireWakeLock", "acquireWakeLockAsync" -> {
                    // Framework: token, flags, tag, packageName, WorkSource, ...
                    if (args?.getOrNull(0) is IBinder && args.getOrNull(1) is Int &&
                        args.getOrNull(2) is String && args.getOrNull(3) is String
                    ) args[3] = hostPackage
                    args?.indices?.forEach { if (args[it] is WorkSource) args[it] = null }
                }
                "updateWakeLockWorkSource" ->
                    args?.indices?.forEach { if (args[it] is WorkSource) args[it] = null }
            }
            null // Always invoke the actual system service, including release.
        }
}
