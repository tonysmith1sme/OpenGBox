package com.tony.opengbox.core.engine.systemservice

import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.tony.opengbox.core.engine.model.InstalledApp

/** Only addresses posted by this bridge. No notification bodies, actions or
 * device notification enumeration. A sequence identifies each replacement.
 * A later post with the same tag and ID must survive an earlier bulk cancel. */
class GuestNotificationLedger(context: Context, name: String?) : SQLiteOpenHelper(context, name, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE notifications (
            seq INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, tag TEXT NOT NULL,
            nid INTEGER NOT NULL, service INTEGER NOT NULL, UNIQUE(owner, tag, nid))""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private inline fun <T> change(block: SQLiteDatabase.() -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val result = db.block()
            db.setTransactionSuccessful()
            return result
        } finally { db.endTransaction() }
    }

    fun post(scope: GuestNotificationScope, tag: String?, id: Int, foreground: Boolean,
             publish: (String, Int) -> Unit): Boolean {
        val hostTag = scope.tag(tag)
        return change {
            val previous = query("notifications", arrayOf("service"), "owner=? AND tag=? AND nid=?",
                arrayOf(scope.deliveryKey, hostTag, id.toString()), null, null, null).use {
                if (it.moveToFirst()) it.getInt(0) else null
            }
            replaceOrThrow("notifications", null, ContentValues().apply {
                put("owner", scope.deliveryKey)
                put("tag", hostTag)
                put("nid", id)
                put("service", if (foreground || previous == 1) 1 else 0)
            })
            publish(hostTag, id)
            previous == null
        }
    }

    fun cancel(scope: GuestNotificationScope, tag: String?, id: Int, remove: (String, Int) -> Unit) {
        val hostTag = scope.tag(tag)
        change {
            remove(hostTag, id)
            delete("notifications", "owner=? AND tag=? AND nid=?",
                arrayOf(scope.deliveryKey, hostTag, id.toString()))
        }
    }

    private data class Address(val seq: Long, val tag: String, val id: Int)

    /** Capture the set at entry. Release the cursor before calling Android.
     * Only a failed address remains queued for a future cleanup attempt. */
    fun cancelAll(scope: GuestNotificationScope, includeForeground: Boolean = false,
                  remove: (String, Int) -> Unit): Int {
        val selection = if (includeForeground) "owner=?" else "owner=? AND service=0"
        val batch = readableDatabase.query("notifications", arrayOf("seq", "tag", "nid"), selection,
            arrayOf(scope.deliveryKey), null, null, "seq").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Address(cursor.getLong(0), cursor.getString(1), cursor.getInt(2)))
            }
        }
        var removed = 0
        for (item in batch) {
            try {
                val found = change {
                    val current = delete("notifications", "owner=? AND seq=?",
                        arrayOf(scope.deliveryKey, item.seq.toString())) == 1
                    if (current) remove(item.tag, item.id)
                    current
                }
                if (found) removed++
            } catch (_: RuntimeException) {
                // The per-address transaction rolled back. Other tags remain independent.
            }
        }
        return removed
    }

    internal companion object {
        private const val DB = "container-notifications.db"
        private var store: GuestNotificationLedger? = null

        @Synchronized fun get(context: Context): GuestNotificationLedger =
            store ?: GuestNotificationLedger(context.applicationContext, DB).also { store = it }

        fun retire(context: Context, app: InstalledApp) {
            if (!context.getDatabasePath(DB).exists()) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            get(context).cancelAll(GuestNotificationScope(app.packageName, app.userId, app.instanceId,
                app.installationId), includeForeground = true, manager::cancel)
        }
    }
}
