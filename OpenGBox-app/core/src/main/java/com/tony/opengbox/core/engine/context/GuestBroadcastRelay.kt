package com.tony.opengbox.core.engine.context

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import androidx.core.content.ContextCompat
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope

/**
 * An app-scoped broadcast must reach the same instance's live guest processes,
 * never every receiver registered by the host UID. Keep the original Intent
 * nested until the recipient's class loader is available.
 */
internal class GuestBroadcastRelay(
    private val host: Context,
    private val guest: GuestContext,
    user: Int,
    instance: Int,
) {
    private val action = "${host.packageName}.private.BROADCAST.$user.$instance.${guest.packageName}"
    private var attached = false
    private val bridge = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != action || intent.`package` != host.packageName) return
            if (!intent.hasExtra(GuestIntentEnvelope.ORIGINAL)) return
            val source = runCatching { GuestIntentEnvelope.restore(intent, guest.classLoader) }.getOrNull() ?: return
            if (source.component != null || source.`package` != guest.packageName) return
            guest.receivers.deliver(source)
        }
    }

    @Synchronized fun attach(receiver: BroadcastReceiver, filter: IntentFilter, scheduler: Handler? = null) {
        if (!attached) {
            ContextCompat.registerReceiver(host, bridge, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            attached = true
        }
        guest.receivers.register(receiver, filter, guest, scheduler)
    }

    @Synchronized fun detach(receiver: BroadcastReceiver) {
        guest.receivers.unregister(receiver)
        if (attached && guest.receivers.count() == 0) {
            host.unregisterReceiver(bridge)
            attached = false
        }
    }

    fun wrap(source: Intent): Intent = Intent(action).apply {
        setPackage(host.packageName)
        flags = Intent.FLAG_RECEIVER_REGISTERED_ONLY or (source.flags and Intent.FLAG_RECEIVER_FOREGROUND)
        putExtra(GuestIntentEnvelope.ORIGINAL, Intent(source))
    }

    fun send(source: Intent) = host.sendBroadcast(wrap(source))
}
