package com.tony.opengbox.probe

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.ResultReceiver

/** Only the disposable, locally generated peer fixture is a valid target. */
class PeerProbe : Activity() {
    private var connection: ServiceConnection? = null

    private fun watch(peer: String, reply: ResultReceiver) {
        val resolver = applicationContext.contentResolver
        val base = Uri.parse("content://$peer.worker/items")
        val changes = java.util.concurrent.LinkedBlockingQueue<String>()
        fun observer(key: String) = object : android.database.ContentObserver(android.os.Handler(mainLooper)) {
            override fun onChange(self: Boolean, uri: Uri?) {
                changes.offer("$key:$self:$uri")
            }
        }
        val tree = observer("tree")
        val exact = observer("exact")
        Thread {
            try {
                val events = arrayListOf<String>()
                for (suffix in listOf("private", "disabled", "protected", "paths")) {
                    val blocked = Uri.parse("content://$peer.$suffix/items")
                    try {
                        resolver.registerContentObserver(blocked, false, tree)
                        error("Registered restricted observer")
                    } catch (_: SecurityException) { /* expected */ }
                    try {
                        resolver.notifyChange(blocked, null, 0)
                        error("Notified restricted observer")
                    } catch (_: SecurityException) { /* expected */ }
                }
                resolver.registerContentObserver(base, true, tree)
                resolver.registerContentObserver(base, false, exact)
                requireNotNull(resolver.call(base, "signal", null, null))
                repeat(3) { events.add(requireNotNull(changes.poll(6, java.util.concurrent.TimeUnit.SECONDS))) }
                resolver.unregisterContentObserver(tree)
                requireNotNull(resolver.call(base, "signal", null, null))
                events.add(requireNotNull(changes.poll(6, java.util.concurrent.TimeUnit.SECONDS)))
                changes.poll(350, java.util.concurrent.TimeUnit.MILLISECONDS)?.let { events.add(it) }
                reply.send(1, Bundle().apply { putStringArrayList("events", events) })
            } catch (e: Exception) {
                reply.send(-1, Bundle().apply { putString("error", e.javaClass.simpleName) })
            } finally {
                resolver.unregisterContentObserver(tree)
                resolver.unregisterContentObserver(exact)
                runOnUiThread { finish() }
            }
        }.start()
    }

    override fun onDestroy() {
        connection?.let { runCatching { applicationContext.unbindService(it) } }
        super.onDestroy()
    }

    private fun lifecycle(peer: String, reply: ResultReceiver) {
        val context = applicationContext
        fun target(cls: String) = Intent().setClassName(peer, "com.tony.opengbox.peer.Peer\$$cls")
            .putExtra("reply", reply)
        val denied = listOf("Private", "Disabled", "Protected", "Missing").filter { prefix ->
            val intent = target(prefix + "Endpoint")
            try {
                context.startService(intent) != null || context.stopService(intent)
            } catch (_: SecurityException) { false }
        }
        val request = target("WorkerEndpoint")
        val first = context.startService(request.putExtra("marker", "one"))
        val second = context.startService(request.putExtra("marker", "two"))
        reply.send(10, Bundle().apply {
            putStringArrayList("denied", ArrayList(denied))
            putBoolean("names", first == request.component && second == first)
        })
        val conn = object : ServiceConnection {
            override fun onServiceDisconnected(name: ComponentName) = Unit
            override fun onNullBinding(name: ComponentName) {
                reply.send(0, Bundle.EMPTY)
                finish()
            }
            override fun onServiceConnected(name: ComponentName, binder: android.os.IBinder) {
                val stopped = context.stopService(request)
                reply.send(12, Bundle().apply {
                    putBoolean("name", name == request.component)
                    putBoolean("stopped", stopped)
                })
                context.unbindService(this)
                connection = null
                finish()
            }
        }
        connection = conn
        if (!context.bindService(request, conn, android.content.Context.BIND_AUTO_CREATE)) {
            connection = null
            reply.send(0, Bundle.EMPTY)
            finish()
        }
    }

    private fun send(peer: String, kind: String, reply: ResultReceiver) {
        if (kind == "Lifecycle") return lifecycle(peer, reply)
        require(kind.matches(Regex("(Private|Protected|Disabled)?(Page|Receiver|Endpoint)|Notice")))
        val marker = "${android.os.Process.myPid()}-$kind"
        val remote = Intent().apply {
            if (kind == "Notice") {
                action = "$peer.NOTICE"
                setPackage(peer)
            } else setClassName(peer, "com.tony.opengbox.peer.Peer\$$kind")
            putExtra("marker", marker)
            putExtra("reply", reply)
        }
        try {
            when {
                kind.endsWith("Page") -> {
                    applicationContext.startActivity(remote.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    finish()
                }
                kind.endsWith("Endpoint") -> {
                    val conn = object : ServiceConnection {
                        override fun onServiceDisconnected(name: ComponentName) = Unit
                        override fun onNullBinding(name: ComponentName) {
                            reply.send(0, Bundle.EMPTY)
                            finish()
                        }
                        override fun onServiceConnected(name: ComponentName, binder: android.os.IBinder) {
                            val messenger = android.os.Messenger(binder)
                            messenger.send(android.os.Message.obtain().apply {
                                data = Bundle().apply {
                                    putString("marker", marker)
                                    putParcelable("reply", reply)
                                }
                            })
                            finish()
                        }
                    }
                    connection = conn
                    if (!applicationContext.bindService(remote, conn, android.content.Context.BIND_AUTO_CREATE)) {
                        reply.send(0, Bundle.EMPTY)
                        finish()
                    }
                }
                else -> {
                    applicationContext.sendBroadcast(remote)
                    reply.send(3, Bundle.EMPTY)
                    finish()
                }
            }
        } catch (_: SecurityException) {
            reply.send(0, Bundle.EMPTY)
            finish()
        } catch (_: android.content.ActivityNotFoundException) {
            reply.send(0, Bundle.EMPTY)
            finish()
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val reply = intent.getParcelableExtra<ResultReceiver>("reply") ?: return finish()
        try {
            val token = requireNotNull(intent.getStringExtra("peer"))
            require(token.matches(Regex("[a-f0-9]{32}")))
            val peer = "com.tony.opengbox.testset.p$token"
            if (intent.getBooleanExtra("watch", false)) return watch(peer, reply)
            val kind = intent.getStringExtra("kind")
            if (kind != null) {
                reply.send(4, Bundle().apply { putInt("pid", android.os.Process.myPid()) })
                send(peer, kind, reply)
                return
            }
            fun read(name: String): Bundle? {
                val authority = "$peer.$name"
                return try {
                    applicationContext.contentResolver.call(Uri.parse("content://$authority"), "probe", null, null)
                } catch (_: IllegalArgumentException) { null }
                  catch (_: SecurityException) { null }
            }
            if (intent.getBooleanExtra("worker", false)) {
                val result = requireNotNull(read("worker"))
                val alias = requireNotNull(read("workerAlias"))
                result.putInt("alias", alias.getInt("instance"))
                result.putInt("callerPid", android.os.Process.myPid())
                val items = arrayListOf<String>()
                val uri = Uri.parse("content://$peer.worker/items")
                requireNotNull(applicationContext.contentResolver.query(uri, null, null, null, null)).use {
                    while (it.moveToNext()) {
                        check(it.getInt(1) == result.getInt("pid"))
                        items.add(it.getString(0))
                    }
                }
                result.putStringArrayList("items", items)
                reply.send(1, result)
                finish()
                return
            }
            val first = requireNotNull(read("public"))
            val alias = requireNotNull(read("alias"))
            reply.send(1, Bundle().apply {
                putBundle("first", first)
                putInt("alias", alias.getInt("instance"))
                for (key in listOf("private", "disabled", "protected", "paths")) {
                    putBoolean(key, read(key) != null)
                }
            })
        } catch (failure: Exception) {
            reply.send(-1, Bundle().apply { putString("error", failure.javaClass.simpleName) })
        }
        finish()
    }
}
