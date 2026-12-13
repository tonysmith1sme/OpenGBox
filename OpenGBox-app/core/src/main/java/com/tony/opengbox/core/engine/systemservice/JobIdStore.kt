package com.tony.opengbox.core.engine.systemservice

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** SQLite write transactions serialize allocation across guest processes. */
internal class JobIdStore(context: Context) : SQLiteOpenHelper(context, "container-jobs.db", null, 1) {
    companion object {
        private val stores = mutableMapOf<String, JobIdStore>()
        @Synchronized
        fun get(context: Context): JobIdStore {
            val application = context.applicationContext ?: context
            val path = application.getDatabasePath("container-jobs.db").absolutePath
            return stores.getOrPut(path) { JobIdStore(application) }
        }
    }
    private val legacy = context.getSharedPreferences("container_jobs", Context.MODE_PRIVATE)
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE mappings (identity TEXT PRIMARY KEY, host_id INTEGER NOT NULL UNIQUE)")
        for ((identity, value) in legacy.all) if (value is Int) {
            db.insertOrThrow("mappings", null, ContentValues().apply {
                put("identity", identity); put("host_id", value)
            })
        }
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    private fun lookup(db: SQLiteDatabase, key: String): Int? =
        db.query("mappings", arrayOf("host_id"), "identity=?", arrayOf(key), null, null, null).use {
            if (it.moveToFirst()) it.getInt(0) else null
        }
    fun find(key: String): Int? = lookup(readableDatabase, key)
    fun allocate(key: String): Int {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val id = lookup(db, key) ?: run {
                val last = db.rawQuery("SELECT MAX(host_id) FROM mappings", null).use {
                    it.moveToFirst(); if (it.isNull(0)) 100000 else maxOf(100000, it.getInt(0))
                }
                val next = Math.addExact(last, 1)
                db.insertOrThrow("mappings", null, ContentValues().apply {
                    put("identity", key); put("host_id", next)
                })
                next
            }
            db.setTransactionSuccessful()
            return id
        } finally { db.endTransaction() }
    }
    fun ids(prefix: String): List<Int> = readableDatabase.query(
        "mappings", arrayOf("identity", "host_id"), null, null, null, null, null,
    ).use { cursor -> buildList {
        while (cursor.moveToNext()) if (cursor.getString(0).startsWith(prefix)) add(cursor.getInt(1))
    } }
}
