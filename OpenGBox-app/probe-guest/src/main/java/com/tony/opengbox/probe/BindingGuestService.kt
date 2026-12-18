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
        val name = intent.action.orEmpty()
        if (name.matches(Regex("prefs-[0-9a-f-]{36}"))) {
            val settings = getSharedPreferences(name, MODE_PRIVATE)
            return object : Binder() {
                override fun onTransact(
                    code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int,
                ): Boolean {
                    if (code != FIRST_CALL_TRANSACTION || reply == null) {
                        return super.onTransact(code, data, reply, flags)
                    }
                    repeat(12) {
                        check(settings.edit().putInt("remote.$it", it).commit())
                    }
                    reply.writeNoException()
                    reply.writeInt(android.os.Process.myPid())
                    return true
                }
            }
        }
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
