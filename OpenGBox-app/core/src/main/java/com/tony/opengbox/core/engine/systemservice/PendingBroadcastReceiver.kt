package com.tony.opengbox.core.engine.systemservice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.ReceiverCallNotAllowedException
import android.content.ServiceConnection
import android.os.Handler
import com.tony.opengbox.core.engine.logger.Logger

/** One non-exported entry per guest process. Keep manifest and dynamic delivery separate. */
abstract class PendingBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Wake the process so its pending registry change can be observed.
        // This signal has no guest payload and cannot select or terminate an app.
        if (intent.action == com.tony.opengbox.core.engine.proxy.LiveProcessSlot.WAKE_FOR_RETIREMENT &&
            !intent.hasExtra(PendingIntentRoute.KEY_KIND)) return
        try {
            val delivery = PendingIntentProxy.decode(context, intent, javaClass)
            require(delivery.kind == PendingIntentRoute.BROADCAST)
            val instance = delivery.instance
            val original = Intent(delivery.original)
            val explicit = original.component
            if (explicit == null && delivery.sameOwner) {
                instance.context.notifyRegisteredReceivers(original)
            }
            if (original.flags and Intent.FLAG_RECEIVER_REGISTERED_ONLY != 0) return
            val info = if (explicit != null) instance.packageManager.getReceiverInfo(explicit, 0) else {
                val matches = instance.packageManager.queryBroadcastReceivers(original, 0)
                    .mapNotNull { it.activityInfo }
                    .filter { runCatching { delivery.checkAccess(it) }.isSuccess }
                val first = matches.firstOrNull() ?: return
                // Each component needs a distinct PendingResult so goAsync on
                // one receiver cannot finish or invalidate another receiver.
                for (other in matches.drop(1)) forward(context, delivery, other)
                original.setClassName(instance.app.packageName, first.name)
                first
            }
            delivery.checkAccess(info)
            val declared = info.processName?.takeIf { it.isNotBlank() && it != info.packageName }
            if (declared != delivery.process) {
                require(delivery.process == null) { "Unexpected receiver process" }
                forward(context, delivery, info)
                return
            }
            val receiver = instance.componentFactory.receiver(instance.loader, info.name, original)
            val restricted = ReceiverContext(instance.context)
            val setter = BroadcastReceiver::class.java.getDeclaredMethod(
                "setPendingResult", PendingResult::class.java,
            )
            // The framework owns the result until goAsync(). After the transfer,
            // the guest may take ownership again, in which case only it finishes.
            val result = goAsync()
            try {
                setter.invoke(receiver, result)
            } catch (failure: Exception) {
                result?.finish()
                throw failure
            }
            try {
                receiver.onReceive(restricted, original)
            } finally {
                receiver.goAsync()?.finish()
            }
        } catch (failure: Exception) {
            Logger.i("Pending broadcast rejected: ${failure.javaClass.simpleName}")
        }
    }

    private fun forward(
        context: Context, delivery: PendingIntentProxy.Delivery, info: android.content.pm.ActivityInfo,
    ) {
        delivery.checkAccess(info)
        val app = delivery.instance.app
        val process = info.processName?.takeIf { it.isNotBlank() && it != app.packageName }
        val slots = delivery.engine.processSlots
        val index = if (process == null) requireNotNull(slots.indexOf(app.processKey))
            else requireNotNull(slots.assignExclusive(app.processKeyFor(process))) { "No private slot for receiver" }
        val target = PendingIntentRoute.Target(app.packageName, app.instanceId, app.userId,
            index, delivery.creator, process, app.installationId, delivery.creatorInstallation)
        val explicit = Intent(delivery.original).setClassName(app.packageName, info.name)
        val proxy = PendingIntentProxy.wrap(explicit, context.packageName, PendingIntentRoute.BROADCAST, target)
        context.sendOrderedBroadcast(proxy, null, null, null, resultCode, resultData, getResultExtras(false))
    }
}

private class ReceiverContext(base: Context) : ContextWrapper(base) {
    private fun denied(): Nothing = throw ReceiverCallNotAllowedException(
        "Manifest receivers cannot bind services or register receivers",
    )

    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean = denied()

    override fun bindService(service: Intent, flags: Int, executor: java.util.concurrent.Executor, conn: ServiceConnection): Boolean = denied()

    override fun bindService(service: Intent, conn: ServiceConnection, flags: Context.BindServiceFlags): Boolean = denied()

    override fun bindService(service: Intent, flags: Context.BindServiceFlags, executor: java.util.concurrent.Executor, conn: ServiceConnection): Boolean = denied()

    override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter): Intent? =
        if (receiver == null) super.registerReceiver(null, filter) else denied()

    override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter, flags: Int): Intent? =
        if (receiver == null) super.registerReceiver(null, filter, flags) else denied()

    override fun registerReceiver(
        receiver: BroadcastReceiver?, filter: IntentFilter, permission: String?, scheduler: Handler?,
    ): Intent? = if (receiver == null) super.registerReceiver(null, filter, permission, scheduler) else denied()

    override fun registerReceiver(
        receiver: BroadcastReceiver?, filter: IntentFilter, permission: String?, scheduler: Handler?, flags: Int,
    ): Intent? = if (receiver == null) super.registerReceiver(null, filter, permission, scheduler, flags) else denied()
}
