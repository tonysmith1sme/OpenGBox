package com.tony.opengbox

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.engine.client.GuestStorage
import com.tony.opengbox.core.engine.context.GuestContext
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class GuestStorageContractTest {
    private val host = InstrumentationRegistry.getInstrumentation().targetContext
    private val key = "fixture-" + UUID.randomUUID()
    private val root = File(host.cacheDir, key)
    private fun guest(id: Int, user: Int = 0) = GuestContext(
        host, host.packageName, id, host.classLoader, host.resources,
        storage = GuestStorage(root, host.packageName, id, user),
    )

    @After fun cleanup() { root.deleteRecursively() }

    @Test fun filesAndDirectoriesBelongToTheLoadedInstance() {
        val original = guest(1)
        val copy = guest(2)
        val user = guest(1, 12)
        val contexts = listOf(original, copy, user)
        fun read(context: Context) = context.openFileInput(key).bufferedReader().use { it.readText() }
        contexts.forEachIndexed { index, context ->
            context.openFileOutput(key, 0).use { it.write("file-$index".toByteArray()) }
            context.openFileOutput(key, Context.MODE_APPEND).use { it.write("+".toByteArray()) }
            assertTrue(key in context.fileList())
            assertEquals(File(context.filesDir, key), context.getFileStreamPath(key))
            for (dir in listOf(context.filesDir, context.noBackupFilesDir, context.cacheDir, context.codeCacheDir,
                context.getDir("saves", 0), context.getExternalFilesDirs("Music").single(),
                context.externalCacheDirs.single(), context.obbDirs.single(), context.externalMediaDirs.single())) {
                assertTrue(dir.isDirectory && dir.toPath().startsWith(context.dataDir.toPath()))
            }
            assertEquals(context.obbDir, context.obbDirs.single())
            assertEquals(context.externalCacheDir, context.externalCacheDirs.single())
        }
        assertFalse(key in host.fileList())
        assertEquals("file-0+", read(original.createDeviceProtectedStorageContext()))
        assertEquals("file-1+", read(guest(2)))
        assertEquals("file-2+", read(user))
        assertTrue(copy.deleteFile(key))
        assertFalse(copy.deleteFile(key))
        assertEquals("file-0+", read(original))
        assertEquals("file-2+", read(user))
        original.openFileOutput(key, 0).use { it.write(65) }
        assertEquals("A", read(original))
    }

    @Test fun sqliteOpenQueriesAndDeleteAreInstanceLocal() {
        val first = guest(1)
        val other = guest(2)
        listOf(first, other).forEachIndexed { index, context ->
            context.openOrCreateDatabase(key, Context.MODE_ENABLE_WRITE_AHEAD_LOGGING, null).use { db ->
                assertEquals(context.getDatabasePath(key).absolutePath, db.path)
                db.execSQL("CREATE TABLE sample (id INTEGER)")
                db.execSQL("INSERT INTO sample VALUES (?)", arrayOf(index))
            }
            assertTrue(key in context.databaseList())
        }
        assertFalse(key in host.databaseList())
        assertFalse(other.moveDatabaseFrom(first, key))
        assertTrue(first.moveDatabaseFrom(first.createDeviceProtectedStorageContext(), key))
        assertTrue(other.deleteDatabase(key))
        assertFalse(key in other.databaseList())
        first.openOrCreateDatabase(key, Context.MODE_PRIVATE, null, null).use { db ->
            db.rawQuery("SELECT id FROM sample", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
        assertTrue(first.deleteDatabase(key))
    }

    @Test fun nestedCacheDatabasePreservesLegacyFilesAndRejectsDirectoryAliases() {
        val first = guest(1)
        val copy = guest(2)
        val path = File(first.cacheDir, "pages/$key.db")
        first.openOrCreateDatabase(path.path, 0, null).use { assertEquals(path.path, it.path) }
        assertTrue(first.deleteDatabase(path.path))
        val old = File(first.dataDir, "databases/" + path.path.removePrefix("/"))
        old.parentFile!!.mkdirs()
        old.writeText("previous")
        assertEquals(old, first.getDatabasePath(path.path))
        val linked = File(first.cacheDir, "linked")
        android.system.Os.symlink(copy.cacheDir.path, linked.path)
        try {
            first.openOrCreateDatabase(File(linked, key).path, 0, null).close()
            fail("Accepted a foreign cache directory")
        } catch (expected: IllegalArgumentException) {}
        assertFalse(File(copy.cacheDir, key).exists())
    }

    @Test fun workManagerCanOpenItsOwnNoBackupDatabaseOnly() {
        val first = guest(1)
        val path = File(first.noBackupFilesDir, key).absolutePath
        val helper = object : android.database.sqlite.SQLiteOpenHelper(first, path, null, 1) {
            override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {
                db.execSQL("CREATE TABLE work (id INTEGER)")
            }
            override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, old: Int, new: Int) = Unit
        }
        helper.use { assertEquals(path, it.writableDatabase.path) }
        try {
            guest(2).deleteDatabase(path)
            fail("Accepted a foreign no-backup path")
        } catch (expected: IllegalArgumentException) {}
        assertTrue(first.deleteDatabase(path))
    }

    @Test fun fileApisRejectTraversalAbsoluteNamesAndLinksToAnotherInstance() {
        val original = guest(1)
        val copy = guest(2)
        val target = File(original.filesDir, key).apply { writeText("unchanged") }
        android.system.Os.symlink(target.path, File(copy.filesDir, key).path)
        for (name in listOf("../$key", target.path, key)) {
            try {
                copy.openFileOutput(name, 0).close()
                fail("Accepted a foreign file")
            } catch (expected: IllegalArgumentException) {}
        }
        try {
            copy.deleteDatabase(original.getDatabasePath(key).absolutePath)
            fail("Accepted a foreign database")
        } catch (expected: IllegalArgumentException) {}
        assertEquals("unchanged", target.readText())
    }
}
