package com.tony.opengbox.core

import com.tony.opengbox.core.engine.utils.antidetect.AntiDetectTargets
import com.tony.opengbox.core.engine.gms.proxy.IntegrityApi
import com.tony.opengbox.core.engine.gms.proxy.IntegrityBindInterceptor
import com.tony.opengbox.core.engine.client.GuestStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import com.tony.opengbox.core.engine.client.*

class GuestRuntimeTest {
    @Test fun rejectsEscapingDataDirectoryNames() {
        val root = tmp.newFolder("path-validation")
        for (name in listOf("../outside", "/absolute", "pkg/child", "pkg\\child", "..", "pkg#0")) {
            try {
                com.tony.opengbox.core.storage.ContainerPaths.resolveDataDir(root, 0, name)
                org.junit.Assert.fail("Accepted invalid name: $name")
            } catch (expected: IllegalArgumentException) { }
        }
        assertEquals(File(root, "users/0/data/pkg#10"),
            com.tony.opengbox.core.storage.ContainerPaths.resolveDataDir(root, 0, "pkg#10"))
    }
    @Test fun legacyDataRemainsVisibleOnlyToUserZero() {
        val root = tmp.newFolder("legacy-container")
        val legacy = File(root, "data/com.example.app#2").apply { mkdirs() }
        File(legacy, "account.db").writeText("preserved")
        val existing = GuestStorage(root, "com.example.app", 2, 0).ensure()
        assertEquals(legacy, existing.base)
        assertEquals("preserved", File(existing.base, "account.db").readText())
        val otherUser = GuestStorage(root, "com.example.app", 2, 10).ensure()
        assertEquals(File(root, "users/10/data/com.example.app#2"), otherUser.base)
        assertTrue(!File(otherUser.base, "account.db").exists())
        assertEquals(existing.base, com.tony.opengbox.core.storage.ContainerPaths.resolveDataDir(
            root, 0, "com.example.app#2"))
    }

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `storage maps to container user data dir`() {
        val root = tmp.newFolder("container")
        val storage = GuestStorage(root, "com.example.app").ensure()

        assertEquals(File(root, "users/0/data/com.example.app").absolutePath, storage.base.absolutePath)
        assertEquals(File(root, "users/0/data/com.example.app/files").absolutePath, storage.files.absolutePath)
        assertTrue(storage.files.isDirectory)
        assertTrue(storage.cache.isDirectory)
        assertTrue(storage.external.isDirectory)
    }

    @Test
    fun `storage sanitizes dir names`() {
        val root = tmp.newFolder("container")
        val storage = GuestStorage(root, "com.example.app")
        val dir = storage.dir("../evil name")
        assertTrue(dir.name.startsWith("app_"))
        assertTrue(!dir.name.contains(" "))
        assertTrue(dir.parentFile == storage.base)
    }

    @Test
    fun privateStorageRejectsEscapesAndAcceptsItsOwnDatabasePath() {
        val root = tmp.newFolder("per-instance")
        val first = GuestStorage(root, "fixture.app").ensure()
        val second = GuestStorage(root, "fixture.app", 2).ensure()
        val own = first.database("saved.db")
        assertEquals(own, first.database(own.absolutePath))
        for (name in listOf("", ".", "..", "../outside", "folder/game", "sub\\file", "null\u0000byte",
                second.database("saved.db").absolutePath)) {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { first.database(name) }
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { first.stream(name) }
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { first.externalFiles("../cache") }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { GuestStorage(root, "fixture.app", 0) }
    }

    @Test
    fun nestedCacheDatabaseKeepsItsFullPathWithoutCrossingInstances() {
        val root = tmp.newFolder("cache-sqlite")
        val owner = GuestStorage(root, "fixture.app").ensure()
        val copy = GuestStorage(root, "fixture.app", 2).ensure()
        val nested = File(owner.cache, "pages/items.sqlite")
        assertEquals(nested, owner.database(nested.absolutePath))
        assertTrue(nested.parentFile.isDirectory)
        for (bad in listOf(File(owner.cache, "../cache/escape"), File(copy.cache, "pages/items.sqlite"),
            File(owner.base, "native/other.db"))) {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { owner.database(bad.absolutePath) }
        }
    }

    @Test
    fun `database path stays inside databases dir`() {
        val root = tmp.newFolder("container")
        val storage = GuestStorage(root, "com.example.app").ensure()
        val db = storage.database("test.db")
        assertEquals(storage.databases.absolutePath, db.parentFile?.absolutePath)
    }

    @Test
    fun `integrity actions map to expected apis`() {
        assertEquals(
            IntegrityApi.PLAY_INTEGRITY,
            IntegrityBindInterceptor.ACTION_TO_API["com.google.android.play.core.integrity.service.START"],
        )
        assertEquals(
            IntegrityApi.SAFETYNET,
            IntegrityBindInterceptor.ACTION_TO_API["com.google.android.gms.safetynet.service.START"],
        )
        assertNotNull(IntegrityBindInterceptor.descriptorOf(IntegrityApi.PLAY_INTEGRITY))
    }

    @Test
    fun `droidguard actions are intercepted`() {
        assertEquals(
            IntegrityApi.DROIDGUARD,
            IntegrityBindInterceptor.ACTION_TO_API["com.google.android.gms.droidguard.service.START"],
        )
        assertEquals(
            IntegrityApi.DROIDGUARD,
            IntegrityBindInterceptor.ACTION_TO_API["com.google.android.gms.droidguard.service.BIND"],
        )
    }

    @Test
    fun `sensitive packages auto enable anti detection`() {
        assertTrue(AntiDetectTargets.matches("com.bpi.ng.app"))
        assertTrue(AntiDetectTargets.matches("com.db.pwcc.dbmobile"))
        assertTrue(AntiDetectTargets.matches("com.hanpass.app"))
        assertTrue(!AntiDetectTargets.matches("org.wikipedia"))
    }
}
