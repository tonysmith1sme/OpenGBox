package com.tony.opengbox.probe

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.os.ResultReceiver

/** Only the disposable, locally generated peer fixture is a valid target. */
class PeerProbe : Activity() {
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val reply = intent.getParcelableExtra<ResultReceiver>("reply") ?: return finish()
        try {
            val token = requireNotNull(intent.getStringExtra("peer"))
            require(token.matches(Regex("[a-f0-9]{32}")))
            val peer = "com.tony.opengbox.testset.p$token"
            fun read(name: String): Bundle? {
                val authority = "$peer.$name"
                return try {
                    applicationContext.contentResolver.call(Uri.parse("content://$authority"), "probe", null, null)
                } catch (_: IllegalArgumentException) { null }
                  catch (_: SecurityException) { null }
            }
            val first = requireNotNull(read("public"))
            val alias = requireNotNull(read("alias"))
            reply.send(1, Bundle().apply {
                putBundle("first", first)
                putInt("alias", alias.getInt("instance"))
                for (key in listOf("private", "disabled", "protected", "paths", "worker")) {
                    putBoolean(key, read(key) != null)
                }
            })
        } catch (failure: Exception) {
            reply.send(-1, Bundle().apply { putString("error", failure.javaClass.simpleName) })
        } finally { finish() }
    }
}
