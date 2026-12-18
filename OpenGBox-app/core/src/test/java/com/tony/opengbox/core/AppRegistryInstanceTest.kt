package com.tony.opengbox.core

import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.storage.AppRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 登记表的多实例语义（多开）与原子写。
 *
 * 用真实文件 + 真 org.json 跑（不是 mock），因为这里要验证的正是
 * "写出去再读回来还对不对" —— 多开最怕的就是重装后实例号错乱。
 */
class AppRegistryInstanceTest {
    @Test fun replacementWithIdenticalTimestampAndLengthInvalidatesTheCachedSnapshot() {
        val dir = java.nio.file.Files.createTempDirectory("registry-replacement").toFile()
        try {
            val file = File(dir, "apps.json")
            val writer = AppRegistry(file)
            val reader = AppRegistry(file)
            assertTrue(reader.list().isEmpty())
            val original = app("com.a", 1, 1).copy(splits = listOf("a", "b"))
            writer.upsert(original)
            val size = file.length()
            val modified = java.nio.file.Files.getLastModifiedTime(file.toPath())
            val before = reader.list()
            org.junit.Assert.assertSame(before, reader.list())
            assertTrue(runCatching { (before as MutableList).clear() }.isFailure)
            assertTrue(runCatching { (before.single().splits as MutableList).clear() }.isFailure)
            val changed = original.copy(versionCode = 2)
            writer.upsert(changed)
            java.nio.file.Files.setLastModifiedTime(file.toPath(), modified)
            assertEquals(size, file.length())
            assertEquals(changed, reader.find("com.a"))
            assertEquals(original, before.single())
            assertTrue(file.delete())
            assertTrue(reader.list().isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun onlyLegacyDefaultInstallationsMayImportGuestQualifiedPreferences() {
        val dir = java.nio.file.Files.createTempDirectory("guest-prefs-migration").toFile()
        try {
            val file = File(dir, "apps.json")
            val registry = AppRegistry(file)
            registry.upsert(app("com.a", 1, 1))
            registry.upsert(app("com.a", 2, 2))
            registry.upsert(app("com.b", 1, 3).copy(userId = 4))
            assertTrue(registry.list().none { it.legacyPreferences })
            val json = org.json.JSONObject(file.readText())
            val apps = json.getJSONArray("apps")
            for (i in 0 until apps.length()) apps.getJSONObject(i).remove("legacyPreferences")
            file.writeText(json.toString())
            val legacy = AppRegistry(file)
            assertEquals(listOf("com.a"), legacy.list().filter { it.legacyPreferences }.map { it.processKey })
            legacy.upsert(app("com.new", 1, 4))
            assertEquals(listOf("com.a"), registry.list().filter { it.legacyPreferences }.map { it.processKey })
        } finally { dir.deleteRecursively() }
    }

    @Test fun independentRegistryObjectsDoNotLoseConcurrentUpserts() {
        val directory = java.nio.file.Files.createTempDirectory("registry-writers").toFile()
        val file = File(directory, "apps.json")
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val ready = java.util.concurrent.CountDownLatch(1)
            val jobs = (1..40).map { index ->
                pool.submit {
                    ready.await()
                    AppRegistry(file).upsert(app("com.fixture.p$index", 1, index))
                }
            }
            ready.countDown()
            jobs.forEach { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals((1..40).map { "com.fixture.p$it" }.toSet(),
                AppRegistry(file).list().map { it.packageName }.toSet())
        } finally { pool.shutdownNow(); directory.deleteRecursively() }
    }
    @Test fun failedReadsPreserveOriginalAndPreventMutation() {
        val file = File.createTempFile("invalid-registry", ".json")
        try {
            for (content in listOf("{truncated", "{}", "{\"apps\":[null]}")) {
                file.writeText(content)
                val registry = AppRegistry(file)
                org.junit.Assert.assertTrue(runCatching { registry.list() }.isFailure)
                org.junit.Assert.assertTrue(runCatching { registry.upsert(app("com.new", 1, 1)) }.isFailure)
                assertEquals(content, file.readText())
                org.junit.Assert.assertFalse(File(file.parentFile, file.name + ".broken").exists())
            }
        } finally { file.delete() }
    }

    @Test fun ioFailureDoesNotRenameRegistryPath() {
        val directory = java.nio.file.Files.createTempDirectory("registry-io-error").toFile()
        try {
            val registry = AppRegistry(directory)
            org.junit.Assert.assertTrue(runCatching { registry.list() }.isFailure)
            assertTrue(directory.isDirectory)
            org.junit.Assert.assertFalse(File(directory.parentFile, directory.name + ".broken").exists())
        } finally { directory.delete() }
    }
    @Test fun splitNamesSurviveRegistryReloadInPathOrder() {
        val file = File.createTempFile("split-registry", ".json").also { it.delete() }
        try {
            val original = app("com.a", 1, 1).copy(
                splits = listOf("/base/config-en.apk", "/base/config-arm.apk"),
                splitNames = listOf("config.en", "config.arm64_v8a"),
            )
            AppRegistry(file).upsert(original)
            val restored = requireNotNull(AppRegistry(file).find("com.a"))
            assertEquals(original.splits, restored.splits)
            assertEquals(original.splitNames, restored.splitNames)
        } finally { file.delete() }
    }

    private fun tempRegistry(): AppRegistry =
        AppRegistry(File.createTempFile("apps", ".json").also { it.delete() })

    private fun app(pkg: String, instanceId: Int, slot: Int, versionCode: Long = 1) = InstalledApp(
        packageName = pkg,
        label = pkg,
        versionName = "1.0",
        versionCode = versionCode,
        userId = 0,
        virtualUid = 10000 + instanceId,
        slot = slot,
        abi = "arm64-v8a",
        minSdk = 26,
        targetSdk = 28,
        installedAt = 0,
        apkPath = "/tmp/$pkg-$instanceId.apk",
        iconPath = null,
        launchComponent = null,
        signatures = listOf("abc"),
        sizeBytes = 100,
        instanceId = instanceId,
    )

    @Test
    fun `同一包名的多个实例可以共存`() {
        val registry = tempRegistry()
        registry.upsert(app("com.a", 1, slot = 1))
        registry.upsert(app("com.a", 2, slot = 2))

        assertEquals(2, registry.instancesOf("com.a").size)
        assertEquals(2, registry.find("com.a", 2)?.instanceId)
        // find(pkg) 默认取 1 号实例
        assertEquals(1, registry.find("com.a")?.instanceId)
    }

    @Test
    fun `实例号写入后能读回`() {
        val registry = tempRegistry()
        registry.upsert(app("com.a", 3, slot = 5, versionCode = 42))

        val reloaded = AppRegistry(File(registry.javaClass.getDeclaredField("file").let { f ->
            f.isAccessible = true
            (f.get(registry) as File).absolutePath
        }))
        assertEquals(3, reloaded.find("com.a", 3)?.instanceId)
        assertEquals(42L, reloaded.find("com.a", 3)?.versionCode)
    }

    @Test
    fun `删除只影响指定实例`() {
        val registry = tempRegistry()
        registry.upsert(app("com.a", 1, slot = 1))
        registry.upsert(app("com.a", 2, slot = 2))

        registry.remove("com.a", 2)
        assertEquals(1, registry.instancesOf("com.a").size)
        assertNull(registry.find("com.a", 2))
        assertEquals(1, registry.find("com.a", 1)?.instanceId)
    }

    @Test
    fun `分配实例号跳过已用`() {
        val registry = tempRegistry()
        registry.upsert(app("com.a", 1, slot = 1))
        registry.upsert(app("com.a", 3, slot = 3))
        assertEquals(2, registry.allocateInstanceId("com.a"))
    }

    @Test
    fun `多开上限内可用`() {
        val registry = tempRegistry()
        (1..AppRegistry.MAX_INSTANCES).forEach { registry.upsert(app("com.a", it, slot = it)) }
        assertTrue(
            runCatching { registry.allocateInstanceId("com.a") }.isFailure,
        )
    }

    @Test
    fun `instanceKey 与显示名`() {
        val first = app("com.a", 1, slot = 1)
        val second = app("com.a", 2, slot = 2)
        assertEquals("com.a", first.instanceKey)
        assertEquals("com.a#2", second.instanceKey)
        assertEquals("com.a", first.displayLabel)
        assertEquals("com.a (2)", second.displayLabel)
    }
}
