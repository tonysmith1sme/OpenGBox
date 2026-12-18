package com.tony.opengbox.probe

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.ResultReceiver

class BindingGuestService : Service() {
    private var reply: ResultReceiver? = null

    @Suppress("DEPRECATION")
    private fun signal(intent: Intent?, event: String) {
        intent?.getParcelableExtra<ResultReceiver>("reply")?.let { reply = it }
        reply?.send(0, Bundle().apply {
            putString("event", event)
            putString("action", intent?.action)
            putString("directory", filesDir.absolutePath)
            putString("locales", resources.configuration.locales.toLanguageTags())
        })
    }

    override fun onBind(intent: Intent): Binder {
        signal(intent, "bind")
        return Binder().apply { attachInterface(null, "fixture.${intent.action}") }
    }

    override fun onUnbind(intent: Intent): Boolean {
        signal(intent, "unbind")
        return true
    }

    override fun onRebind(intent: Intent) = signal(intent, "rebind")

    override fun onDestroy() {
        signal(null, "destroy")
        super.onDestroy()
    }
}
