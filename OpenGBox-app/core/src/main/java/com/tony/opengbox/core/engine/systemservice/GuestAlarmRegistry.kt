package com.tony.opengbox.core.engine.systemservice

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.ResultReceiver
import android.os.SystemClock
import com.tony.opengbox.core.engine.logger.Logger
import com.tony.opengbox.core.engine.model.InstalledApp

/**
 * The non-exported host process keeps only operation handles and scope.
 * No Intent contents are read. Handles survive the scheduling slot exiting,
 * but cannot be serialized across an Android restart or host process death.
 */
class GuestAlarmRegistry : ContentProvider() {
    private data class Registration(val owner: String, val expires: Long, val cancel: ResultReceiver?)
    private val entries = mutableMapOf<Any, Registration>()
    override fun onCreate() = true

    @Synchronized
    @Suppress("DEPRECATION")
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        check(Binder.getCallingUid() == Process.myUid())
        val owner = requireNotNull(arg).also { require(it.isNotBlank()) }
        val now = SystemClock.elapsedRealtime()
        entries.entries.removeAll { (key, value) ->
            value.expires < now || key is IBinder && !key.isBinderAlive
        }
        when (method) {
            "set", "remove" -> {
                val operation = extras?.getParcelable<PendingIntent>("operation")
                if (operation != null) require(operation.creatorUid == Process.myUid())
                val key = operation ?: requireNotNull(extras?.getBinder("listener"))
                if (method == "set") {
                    val expires = requireNotNull(extras).getLong("expires", Long.MAX_VALUE)
                    entries[key] = Registration(owner, expires, extras.getParcelable("stop"))
                } else if (entries[key]?.owner == owner) entries.remove(key)
            }
            "cancel" -> {
                val alarms = requireNotNull(context).getSystemService(AlarmManager::class.java)
                val iterator = entries.iterator()
                while (iterator.hasNext()) {
                    val (key, record) = iterator.next()
                    if (record.owner != owner) continue
                    when (key) {
                        is PendingIntent -> alarms.cancel(key)
                        is IBinder -> requireNotNull(record.cancel).send(0, null)
                        else -> error("Invalid alarm handle")
                    }
                    iterator.remove()
                }
            }
            "count" -> Unit
            else -> throw IllegalArgumentException()
        }
        return Bundle().apply { putInt("count", entries.values.count { it.owner == owner }) }
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        private fun request(host: Context, app: InstalledApp, method: String, data: Bundle? = null): Int {
            val uri = Uri.parse("content://${host.packageName}.guestalarms")
            val owner = app.processKey + "|" + app.installationId
            return requireNotNull(host.contentResolver.call(uri, method, owner, data)).getInt("count")
        }

        internal fun record(host: Context, app: InstalledApp, operation: PendingIntent?, listener: IBinder?, stop: ResultReceiver?,
                            added: Boolean, type: Int?, timing: List<Long>) {
            if (operation != null && operation.creatorUid != Process.myUid()) return
            val data = Bundle()
            data.putParcelable("operation", operation)
            data.putBinder("listener", listener)
            data.putParcelable("stop", stop)
            // One-shot handles have no completion signal. Give Android a day
            // beyond the requested window for idle / battery batching.
            if (added && timing.size >= 3 && timing[2] == 0L && type != null) {
                val now = SystemClock.elapsedRealtime()
                val clock = if (type == AlarmManager.RTC || type == AlarmManager.RTC_WAKEUP) System.currentTimeMillis() else now
                val wait = (timing[0] - clock).coerceAtLeast(0)
                val expires = try {
                    Math.addExact(Math.addExact(now, wait), Math.addExact(timing[1].coerceAtLeast(0), 86_400_000L))
                } catch (_: ArithmeticException) { Long.MAX_VALUE }
                data.putLong("expires", expires)
            }
            try {
                request(host, app, if (added) "set" else "remove", data)
            } catch (e: Exception) {
                // The system call already succeeded. Do not schedule twice.
                Logger.w("Alarm registration unavailable: ${e.javaClass.simpleName}")
            }
        }

        fun count(host: Context, app: InstalledApp) = request(host, app, "count")

        fun cancel(host: Context, app: InstalledApp) {
            if (Build.VERSION.SDK_INT >= 34) check(request(host, app, "cancel") == 0)
        }
    }
}
