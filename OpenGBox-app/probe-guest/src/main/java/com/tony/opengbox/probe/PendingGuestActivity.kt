package com.tony.opengbox.probe

import android.app.Activity
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.os.Bundle
import android.os.ResultReceiver

/** Fixture created inside the guest, triggered by an external holder of its token. */
class PendingGuestActivity : Activity() {
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val reply = intent.reply() ?: return
        try {
            reply.send(9, Bundle().apply {
                putInt("request", requestCode)
                putInt("code", resultCode)
                putBoolean("missing", data == null)
                putString("payload", data?.getParcelableExtra<ScreenMarker>("result")?.value)
                putString("clip", data?.clipData?.getItemAt(0)?.text?.toString())
                putString("data", data?.dataString)
                putString("type", data?.type)
                putString("directory", applicationContext.filesDir.absolutePath)
            })
        } catch (e: Exception) {
            reply.send(-1, Bundle().apply { putString("error", e.javaClass.name) })
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val reply = intent.reply() ?: return finish()
        val kind = intent.getStringExtra("kind")
        if (kind == "launch" && android.os.Build.VERSION.SDK_INT >= 33) {
            try {
                LaunchProbeActivity.result = reply
                val sender = packageManager.getLaunchIntentSenderForPackage(packageName)
                reply.send(5, Bundle().apply { putParcelable("sender", sender) })
            } catch (e: Exception) {
                LaunchProbeActivity.result = null
                reply.send(-1, Bundle().apply { putString("error", e.javaClass.name) })
            }
            return
        }
        if (kind == "install" || kind == "invalidInstall") {
            startInstallProbe(this, reply, kind == "install")
            return
        }
        val request = intent.getIntExtra("request", 0)
        if (kind?.startsWith("result") == true) {
            if (savedInstanceState != null) return
            try {
                startActivityForResult(Intent(this, StateGuestActivity::class.java)
                    .setData(android.net.Uri.parse("fixture://pending/$request"))
                    .putExtra("return", kind)
                    .putExtra("recreate", kind == "resultRecreate"), 0x7b21)
            } catch (e: Exception) {
                reply.send(-1, Bundle().apply { putString("error", e.javaClass.name) })
                finish()
            }
            return
        }
        val flags = (if (intent.getBooleanExtra("immutable", false)) PendingIntent.FLAG_IMMUTABLE
            else if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0) or
            PendingIntent.FLAG_UPDATE_CURRENT
        val callback = Intent(this, PendingGuestService::class.java)
            .setDataAndType(android.net.Uri.parse("fixture://pending/$request"), "text/plain")
            .putExtra("reply", reply)
            .putExtra("fixed", "creator")
        try {
            if (kind?.startsWith("screen") == true) {
                val requestFrom = if (kind.startsWith("screenContext")) applicationContext else this
                val page = Intent(callback).apply {
                    setClass(this@PendingGuestActivity, StateGuestActivity::class.java)
                    action = "fixture.IMPLICIT"
                    clipData = android.content.ClipData.newPlainText("fixture", "clip-$request")
                    putExtra("page-marker", ScreenMarker("guest-$request"))
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                }
                val alias = Intent(page).setComponent(null).setPackage(packageName).setAction("fixture.ALIAS")
                when {
                    kind.contains("Share") -> {
                        val share = page.setComponent(null).setAction(Intent.ACTION_SEND)
                            .setDataAndType(null, "text/x-opengbox-fixture")
                            .addCategory("$packageName.LOCAL_ONLY")
                            .putExtra(Intent.EXTRA_TEXT, "fixture-$request")
                        if (kind.endsWith("Image") || kind.endsWith("Images")) {
                            val multiple = kind.endsWith("Images")
                            val images = (1..(if (multiple) 2 else 1)).mapTo(ArrayList()) {
                                android.net.Uri.parse("content://com.tony.opengbox.test.images/$it")
                            }
                            share.removeExtra(Intent.EXTRA_TEXT)
                            share.type = "image/png"
                            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            share.clipData = android.content.ClipData.newRawUri("fixture", images.first()).apply {
                                images.drop(1).forEach { addItem(android.content.ClipData.Item(it)) }
                            }
                            if (multiple) share.setAction(Intent.ACTION_SEND_MULTIPLE)
                                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, images)
                            else share.putExtra(Intent.EXTRA_STREAM, images.first())
                        }
                        val chooser = Intent.createChooser(share, "Fixture").apply {
                            putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,
                                arrayOf(android.content.ComponentName(packageName, "$packageName.AliasEntry")))
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                        }
                        requestFrom.startActivity(chooser)
                    }
                    kind == "screenPendingStack" -> {
                        val token = PendingIntent.getActivities(this, request, arrayOf(page, alias.setFlags(0)),
                            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
                        reply.send(8, Bundle().apply { putParcelable("token", token) })
                    }
                    kind.endsWith("Missing") -> {
                        try {
                            requestFrom.startActivity(alias.setAction("fixture.MISSING"))
                            reply.send(-1, Bundle().apply { putString("error", "Unmatched page launched") })
                        } catch (_: android.content.ActivityNotFoundException) {
                            reply.send(7, Bundle.EMPTY)
                        }
                    }
                    kind.endsWith("Stack") -> requestFrom.startActivities(arrayOf(page, alias.setFlags(0)))
                    kind.endsWith("Unscoped") -> requestFrom.startActivity(page.setComponent(null))
                    kind.endsWith("Alias") -> requestFrom.startActivity(alias)
                    else -> requestFrom.startActivity(page)
                }
                return
            }
            if (kind?.startsWith("implicit") == true || kind == "alias" || kind == "direct") {
                callback.component = null
                callback.setPackage(packageName)
                callback.action = if (kind == "alias") "fixture.ALIAS" else "fixture.IMPLICIT"
            }
            val token = when (kind) {
                "category", "categoryDefault", "categoryReplace" -> {
                    callback.setClass(this, PendingGuestReceiver::class.java)
                    if (kind != "category") callback.addCategory("fixture.EXISTING")
                    val options = if (kind == "categoryReplace") flags or Intent.FILL_IN_CATEGORIES else flags
                    PendingIntent.getBroadcast(this, request, callback, options)
                }
                "direct" -> {
                    sendBroadcast(callback)
                    return
                }
                "implicitActivity", "alias" -> PendingIntent.getActivity(
                    this, request, callback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS), flags,
                )
                "implicitService" -> PendingIntent.getService(this, request, callback, flags)
                "implicitBroadcast" -> PendingIntent.getBroadcast(this, request, callback, flags)
                "implicitBackground" -> PendingIntent.getBroadcast(
                    this, request, callback.setAction("fixture.BACKGROUND"), flags,
                )
                "activity", "recreate" -> PendingIntent.getActivity(
                    this, request, callback.setClass(this, StateGuestActivity::class.java)
                        .putExtra("recreate", kind == "recreate")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS), flags,
                )
                "broadcast", "async", "alarm", "alarmCancel" -> PendingIntent.getBroadcast(
                    this, request, callback.setClass(this, PendingGuestReceiver::class.java)
                        .putExtra("async", kind == "async"), flags,
                )
                "service" -> PendingIntent.getService(this, request, callback, flags)
                "foreground" -> PendingIntent.getForegroundService(this, request, callback, flags)
                else -> error("Unsupported fixture")
            }
            // Only the test APK's non-exported controller in a disposable
            // copy can exercise a cold callback. No caller-supplied PID.
            val cold = intent.getBooleanExtra("cold", false)
            val directory = applicationContext.filesDir
            if (cold) {
                val owner = directory.parentFile!!.name
                check(owner.substringBefore('#') == "com.tony.opengbox.probe")
                check((owner.substringAfter('#', "0").toIntOrNull() ?: 0) > 1)
                check(java.io.File(directory, "cold-$request").delete())
            }
            if (kind == "alarm" || kind == "alarmCancel") {
                val alarms = applicationContext.getSystemService(android.app.AlarmManager::class.java)
                // Inexact, non-wakeup, no special access. Android chooses the actual dispatch time.
                alarms.set(android.app.AlarmManager.ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime() + 3000L, token)
                if (kind == "alarmCancel") alarms.cancel(token)
            }
            reply.send(1, Bundle().apply {
                putParcelable("token", token)
                putInt("creatorPid", android.os.Process.myPid())
                if (cold) putBinder("lifetime", android.os.Binder())
            })
            if (cold) {
                finish()
                android.os.Handler(mainLooper).postDelayed({ kotlin.system.exitProcess(0) }, 450)
            }
        } catch (e: Exception) {
            reply.send(-1, Bundle().apply { putString("error", e.javaClass.name) })
        }
    }
}

class LaunchProbeActivity : Activity() {
    companion object { var result: ResultReceiver? = null }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val reply = result
        result = null
        reply?.send(6, Bundle().apply {
            putString("component", intent.component?.className)
            putString("action", intent.action)
            putBoolean("info", intent.hasCategory(Intent.CATEGORY_INFO))
            putBoolean("injected", intent.hasExtra("injected"))
        })
        finish()
    }
}

@Suppress("DEPRECATION")
private fun Intent.reply() = getParcelableExtra<ResultReceiver>("reply")

internal fun Intent.report(kind: String, resultCode: Int = 0, details: Bundle? = null) {
    reply()?.send(2, Bundle().also {
        if (details != null) it.putAll(details)
        it.putString("kind", kind)
        it.putInt("pid", android.os.Process.myPid())
        it.putStringArrayList("categories", ArrayList(categories.orEmpty()))
        it.putString("component", component?.className)
        it.putString("action", action)
        it.putString("type", type)
        it.putString("data", dataString)
        it.putString("fixed", getStringExtra("fixed"))
        it.putInt("status", getIntExtra("status", -1))
        it.putBoolean("hostExtras", extras?.keySet()?.any { key -> key.startsWith("opengbox.extra.") } == true)
        it.putInt("resultCode", resultCode)
    })
}

class PendingGuestService : Service() {
    override fun onBind(intent: Intent?): android.os.IBinder? {
        intent?.report("unexpected-bind")
        return null
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.report("service", details = Bundle().apply {
            putString("directory", applicationContext.filesDir.absolutePath)
        })
        stopSelf(startId)
        return START_NOT_STICKY
    }
}

class WorkerGuestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.report("background", resultCode, Bundle().apply {
            putInt("pid", android.os.Process.myPid())
            putString("directory", context.dataDir.absolutePath)
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                putString("process", android.app.Application.getProcessName())
            }
        })
    }
}

class PendingGuestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        check(context.packageName == "com.tony.opengbox.probe")
        if (intent.getBooleanExtra("async", false)) {
            val pending = requireNotNull(goAsync())
            android.os.Handler(context.mainLooper).post {
                pending.finish()
                intent.report("async", pending.resultCode)
            }
        } else intent.report("broadcast", resultCode, Bundle().apply {
            putString("directory", context.filesDir.absolutePath)
        })
    }
}
