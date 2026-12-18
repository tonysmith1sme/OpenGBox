package com.tony.opengbox.probe

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.ResultReceiver

class BindingGuestService : Service() {
    private var reply: ResultReceiver? = null
    private var listener: android.content.BroadcastReceiver? = null

    private fun listen(action: String): Binder {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: Intent) {
                reply?.send(0, Bundle().apply {
                    putString("event", "local")
                    putString("action", intent.action)
                    putString("directory", context.filesDir.absolutePath)
                    putString("target", intent.`package`)
                    putString("type", intent.type)
                    putString("data", intent.dataString)
                    putBoolean("routing", intent.extras?.keySet()?.any { it.startsWith("opengbox.extra.") } == true)
                    putInt("sequence", intent.getIntExtra("sequence", -1))
                    putInt("pid", android.os.Process.myPid())
                })
            }
        }
        val filter = android.content.IntentFilter(action).apply {
            addDataType("text/plain")
            addDataScheme("fixture")
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(receiver, filter)
        listener = receiver
        return object : Binder() {
            override fun onTransact(
                code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int,
            ): Boolean {
                if (code != FIRST_CALL_TRANSACTION || reply == null) return super.onTransact(code, data, reply, flags)
                val sequence = data.readInt()
                val message = Intent(action).setPackage(packageName)
                    .setDataAndType(android.net.Uri.parse("fixture://dynamic/$sequence"), "text/plain")
                    .putExtra("sequence", sequence)
                if (sequence == 0) sendBroadcast(message)
                if (sequence == 1) sendBroadcast(message.addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY))
                if (sequence == 2) {
                    val token = android.app.PendingIntent.getBroadcast(
                        this@BindingGuestService, 2, message.addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY),
                        android.app.PendingIntent.FLAG_ONE_SHOT or android.app.PendingIntent.FLAG_IMMUTABLE,
                    )
                    token.send()
                }
                reply.writeNoException()
                reply.writeInt(android.os.Process.myPid())
                return true
            }
        }
    }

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
        if (name == "fixture.delayed") {
            val gate = requireNotNull(intent.extras?.getBinder("test-gate"))
            val data = android.os.Parcel.obtain()
            val result = android.os.Parcel.obtain()
            try {
                check(gate.transact(android.os.IBinder.FIRST_CALL_TRANSACTION, data, result, 0))
                result.readException()
            } finally { result.recycle(); data.recycle() }
        }
        if (name.matches(Regex("broadcast-[0-9a-f-]{36}"))) return listen(name)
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
        listener?.let { unregisterReceiver(it) }
        listener = null
        signal(null, "destroy")
        super.onDestroy()
    }
}
