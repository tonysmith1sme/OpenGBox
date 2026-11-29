package com.tony.opengbox.core

import com.tony.opengbox.core.integrity.IntegrityApi
import com.tony.opengbox.core.integrity.IntegrityBindInterceptor
import com.tony.opengbox.core.runtime.GuestStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GuestRuntimeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `storage maps to container user data dir`() {
        val root = tmp.newFolder("container")
        val storage = GuestStorage(root, "com.example.app").ensure()

        assertEquals(File(root, "data/com.example.app").absolutePath, storage.base.absolutePath)
        assertEquals(File(root, "data/com.example.app/files").absolutePath, storage.files.absolutePath)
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
}
