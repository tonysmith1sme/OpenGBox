package com.tony.opengbox.probe

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Messenger
import android.os.Process
import android.os.ResultReceiver

/** Two activities in separate installations observe an identical private URI. */
class ProbeWatchActivity : Activity() {
    private val main = Handler(android.os.Looper.getMainLooper())
    private val observers = mutableListOf<ContentObserver>()
    private val timeout = Runnable { finish() }

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val reply = intent.getParcelableExtra<ResultReceiver>("reply") ?: return finish()
        val token = intent.getStringExtra("token").orEmpty()
        if (!token.matches(Regex("[a-f0-9]{32}"))) return finish()
        val uri = Uri.parse("content://$packageName.signals/items/$token")
        fun register(role: String, self: Boolean) = object : ContentObserver(main) {
            override fun deliverSelfNotifications() = self
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                reply.send(2, Bundle().apply {
                    putString("role", role)
                    putBoolean("self", selfChange)
                    putString("uri", uri.toString())
                    putInt("pid", Process.myPid())
                })
            }
        }.also {
            contentResolver.registerContentObserver(uri, false, it)
            observers.add(it)
        }
        try {
            val quiet = register("quiet", false)
            val loud = register("loud", true)
            val control = Messenger(Handler(mainLooper) {
                when (it.what) {
                    1 -> contentResolver.notifyChange(uri, quiet, 0)
                    2 -> contentResolver.notifyChange(uri, loud, 0)
                    3 -> {
                        release()
                        reply.send(3, Bundle.EMPTY)
                        finish()
                    }
                }
                true
            })
            main.postDelayed(timeout, 45_000)
            reply.send(1, Bundle().apply {
                putParcelable("control", control)
                putInt("pid", Process.myPid())
            })
        } catch (e: Exception) {
            reply.send(-1, Bundle().apply { putString("error", e.javaClass.simpleName) })
            finish()
        }
    }

    private fun release() {
        main.removeCallbacks(timeout)
        observers.forEach { contentResolver.unregisterContentObserver(it) }
        observers.clear()
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }
}

class ProbeSignalProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       args: Array<out String>?, order: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
}
