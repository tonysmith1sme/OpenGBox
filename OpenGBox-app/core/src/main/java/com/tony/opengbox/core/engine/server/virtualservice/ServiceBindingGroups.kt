package com.tony.opengbox.core.engine.server.virtualservice

import android.app.Service
import android.content.Intent
import android.os.IBinder

/** One binding record per Intent.filterEquals group, owned by one service.
 * All guest callbacks run on the main thread. Extras never identify a binding. */
internal class ServiceBindingGroups {
    class Group(val intent: Intent, val binder: IBinder?) {
        var clients = 0
        var rebind = false
        var unbound = false
    }

    private val groups = mutableListOf<Group>()
    val connections: Int get() = groups.sumOf { it.clients }

    fun acquire(service: Service, intent: Intent, bind: (Intent) -> IBinder?): Group {
        val snapshot = Intent(intent)
        val group = groups.firstOrNull { it.intent.filterEquals(snapshot) } ?: run {
            val binder = bind(Intent(snapshot))
            Group(snapshot, binder).also { groups.add(it) }
        }
        if (group.clients == 0 && group.rebind) {
            group.rebind = false
            group.unbound = false
            service.onRebind(snapshot)
        }
        group.clients++
        return group
    }

    fun release(service: Service, group: Group) {
        check(group.clients > 0)
        if (--group.clients == 0 && !group.unbound) {
            group.unbound = true
            group.rebind = service.onUnbind(Intent(group.intent))
        }
    }

    fun destroy(service: Service) {
        val active = groups.filter { it.clients > 0 && !it.unbound }
        groups.clear()
        active.forEach { runCatching { service.onUnbind(Intent(it.intent)) } }
    }
}
