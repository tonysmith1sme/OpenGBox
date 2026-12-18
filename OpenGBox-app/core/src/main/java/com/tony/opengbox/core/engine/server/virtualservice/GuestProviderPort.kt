package com.tony.opengbox.core.engine.server.virtualservice

import android.content.ContentProvider
import android.content.Context
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.os.Process
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.client.GuestAppRuntime
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import com.tony.opengbox.core.engine.proxy.StubRegistry
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Acquire the real framework holder from the provider's own slot. The
 * private stub is only a rendezvous. Queries and calls go to the provider
 * itself, with no copying of cursor data through the host application. */
internal object GuestProviderPort {
    const val ACQUIRE = "opengbox.provider.acquire"

    @Suppress("DEPRECATION")
    fun acquire(host: Context, authority: String, app: InstalledApp, info: ProviderInfo): Parcelable? {
        val process = info.processName ?: return null
        if (!process.startsWith(app.packageName + ":")) return null
        val engine = ContainerEngine.get(host)
        val index = engine.processSlots.assignExclusive(app.processKeyFor(process)) ?: return null
        if (index == SlotProcesses.currentIndex(host.packageName)) return null
        val stub = Uri.parse("content://${host.packageName}.stub.p${StubRegistry.slotName(index)}")
        val request = Bundle().apply {
            putString("package", app.packageName)
            putString("installation", app.installationId)
            putInt("user", app.userId)
            putInt("instance", app.instanceId)
            putString("class", info.name)
            putString("process", process)
        }
        val client = host.contentResolver.acquireUnstableContentProviderClient(stub) ?: return null
        return client.use {
            it.call(ACQUIRE, authority, request)?.getParcelable<Parcelable>("holder")
        }
    }

    fun serve(stub: ContentProvider, authority: String?, args: Bundle?): Bundle? {
        if (Binder.getCallingUid() != Process.myUid() || args == null || authority.isNullOrEmpty()) return null
        val host = stub.context?.applicationContext ?: return null
        val index = SlotProcesses.currentIndex(host.packageName)
        if (index <= 0 || StubRegistry.providerClass(index) != stub.javaClass.name) return null
        val engine = ContainerEngine.get(host)
        val pkg = args.getString("package") ?: return null
        val process = args.getString("process") ?: return null
        if (!process.startsWith("$pkg:")) return null
        val app = engine.registry.find(pkg, args.getInt("instance", 0)) ?: return null
        if (app.userId != args.getInt("user", -1) || app.userId != engine.settings.currentUserId ||
            app.installationId != args.getString("installation") ||
            engine.processSlots.indexOf(app.processKeyFor(process)) != index) return null
        val target = CrossAppProviderBootstrap.resolve(authority, engine, host, app) ?: return null
        if (target.app != app || target.provider.name != args.getString("class") ||
            target.provider.processName != process) return null

        val task = FutureTask {
            val owner = GuestAppRuntime.processApp
            if (owner != null && (owner.processKey != app.processKey || owner.installationId != app.installationId ||
                    GuestAppRuntime.requestedProcessName != process)) return@FutureTask null
            if (engine.registry.find(pkg, app.instanceId) != app ||
                engine.processSlots.indexOf(app.processKeyFor(process)) != index) return@FutureTask null
            GuestAppRuntime.requestedProcessName = process
            engine.installFrameworkHooks()
            GuestAppRuntime.get(app, host)
            val actual = GuestProviderRegistry.infoOf(authority) ?: return@FutureTask null
            if (actual.name != target.provider.name || actual.packageName != pkg || actual.processName != process)
                return@FutureTask null
            val holder = GuestProviderRegistry.holderFor(authority) as? Parcelable ?: return@FutureTask null
            Bundle().apply { putParcelable("holder", holder) }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) task.run()
        else if (!Handler(Looper.getMainLooper()).post(task)) return null
        return try {
            task.get(15, TimeUnit.SECONDS)
        } catch (e: Exception) {
            task.cancel(false)
            com.tony.opengbox.core.engine.logger.Logger.w("Provider slot unavailable: ${e.javaClass.simpleName}")
            null
        }
    }
}
