package com.tony.opengbox.core

import android.content.pm.ApplicationInfo
import com.tony.opengbox.core.engine.gms.compat.GmsPackageState
import com.tony.opengbox.core.engine.gms.compat.GmsPackageSynthesizer
import com.tony.opengbox.core.engine.gms.compat.GoogleProviderScope
import com.tony.opengbox.core.engine.model.GmsProfile
import com.tony.opengbox.core.engine.model.InstalledApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GmsResolverTest {
    @Test fun deviceServicesStayAvailableWithoutAGuestServicePackage() {
        val state = GmsPackageState(listOf(app("com.android.vending")), GmsProfile())
        for (name in GoogleProviderScope.authorities) {
            assertFalse(GoogleProviderScope.isGuestOnly(name, state))
            assertFalse(GoogleProviderScope.shadowsDevice(name, state))
        }
    }

    @Test fun guestGmsOwnsAllThreeNamesButNoPrefixOrSuffixMatches() {
        val state = GmsPackageState(listOf(app(GmsPackageState.GMS_PACKAGE)), GmsProfile())
        val reserved = setOf("com.google.android.gsf.gservices", "com.google.android.gms.phenotype",
            "com.google.android.gms.chimera")
        assertEquals(reserved, GoogleProviderScope.authorities)
        for (authority in reserved) {
            assertTrue(GoogleProviderScope.isGuestOnly(authority, state))
            assertTrue(GoogleProviderScope.shadowsDevice("other; $authority", state))
            assertFalse(GoogleProviderScope.isGuestOnly("$authority.suffix", state))
            assertFalse(GoogleProviderScope.isGuestOnly("other.$authority", state))
        }
        assertFalse(GoogleProviderScope.isGuestOnly(null, state))
        assertFalse(GoogleProviderScope.shadowsDevice("settings;media", state))
    }

    @Test fun separateGsfOwnsOnlyGservicesAndOnlyForTheCurrentUser() {
        val caller = app("example.guest")
        val state = GmsPackageState(listOf(caller, app(GmsPackageState.GSF_PACKAGE),
            app(GmsPackageState.GMS_PACKAGE).copy(userId = 1)), GmsProfile())
        val view = state.forCaller(caller)
        assertTrue(GoogleProviderScope.isGuestOnly("com.google.android.gsf.gservices", view))
        assertFalse(GoogleProviderScope.isGuestOnly("com.google.android.gms.phenotype", view))
        assertFalse(GoogleProviderScope.isGuestOnly("com.google.android.gms.chimera", view))
    }

    @Test fun eachProviderAliasMustBelongToTheGuestPackage() {
        for (name in GoogleProviderScope.authorities) {
            assertTrue(GoogleProviderScope.mayDeclare(name, GmsPackageState.GMS_PACKAGE))
            assertFalse(GoogleProviderScope.mayDeclare("example.public; $name", "example.app"))
            assertFalse(GoogleProviderScope.mayDeclare("$name;example.public", null))
        }
        assertTrue(GoogleProviderScope.mayDeclare("com.google.android.gsf.gservices", GmsPackageState.GSF_PACKAGE))
        assertFalse(GoogleProviderScope.mayDeclare("com.google.android.gms.chimera", GmsPackageState.GSF_PACKAGE))
        assertTrue(GoogleProviderScope.mayDeclare("example.a;example.b", "example.app"))
    }

    @Test fun aRunningStoreSeesOtherInstallsUpdatesAndRemovalsWithoutSwitchingClones() {
        val dir = java.nio.file.Files.createTempDirectory("store-view").toFile()
        try {
            val file = java.io.File(dir, "apps.json")
            val writer = com.tony.opengbox.core.storage.AppRegistry(file)
            val reader = com.tony.opengbox.core.storage.AppRegistry(file)
            val original = app("example.store")
            val clone = original.copy(instanceId = 2, virtualUid = 10002)
            val foreign = app("example.foreign").copy(userId = 1)
            val other = app("example.game").copy(virtualUid = 10003)
            listOf(original, clone, foreign).forEach { writer.upsert(it) }
            val state = GmsPackageState(reader.list(), GmsProfile(), registry = reader).forCaller(clone)
            assertEquals(listOf(clone), state.visibleApps)
            writer.upsert(other)
            assertEquals(other, state.installed(other.packageName))
            val newer = other.copy(versionCode = 355)
            writer.upsert(newer)
            assertEquals(newer, state.installed(other.packageName))
            assertEquals(clone, state.installed(clone.packageName))
            val valid = file.readText()
            file.writeText("{")
            assertTrue(runCatching { writer.upsert(app("example.bad")) }.isFailure)
            assertEquals(newer, state.installed(other.packageName))
            file.writeText(valid)
            writer.remove(other.packageName)
            assertEquals(null, state.installed(other.packageName))
            val selfUpdate = clone.copy(installedAt = clone.installedAt + 1, versionCode = 999)
            writer.upsert(selfUpdate)
            assertEquals(listOf(selfUpdate), state.visibleApps)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `running caller replaces stale own record without dropping other instances`() {
        val running = app("com.android.vending").copy(instanceId = 2, apkPath = "/running/base.apk")
        val stale = running.copy(apkPath = "/stale/base.apk")
        val original = running.copy(instanceId = 1)
        val other = app("example.other")
        for (snapshot in listOf(emptyList(), listOf(stale, original, other))) {
            val view = GmsPackageState(snapshot, GmsProfile()).forCaller(running)
            assertEquals(running, view.installed(running.packageName))
            assertEquals(1, view.containerApps.count { it.instanceKey == running.instanceKey })
            if (snapshot.isNotEmpty()) {
                assertTrue(view.containerApps.contains(original))
                assertEquals(other, view.installed(other.packageName))
            }
        }
    }
    @Test fun `missing split cannot silently become a base only installation`() {
        val root = java.nio.file.Files.createTempDirectory("guest-apk-set").toFile()
        try {
            val base = java.io.File(root, "base.apk").apply { writeText("base") }
            val split = java.io.File(root, "config.apk")
            val installed = app("example.app").copy(apkPath = base.path, splits = listOf(split.path))
            try {
                com.tony.opengbox.core.engine.client.GuestApkFiles.requireComplete(installed)
                org.junit.Assert.fail("Missing split must fail")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.contains("config.apk"))
            }
            split.writeText("split")
            assertEquals(listOf(base, split),
                com.tony.opengbox.core.engine.client.GuestApkFiles.requireComplete(installed))
        } finally { root.deleteRecursively() }
    }
    @Test
    fun `package view selects own instance and stable default for other packages`() {
        val original = app("example.app")
        val clone = original.copy(instanceId = 2, apkPath = "/clone/base.apk")
        val gms = app(GmsPackageState.GMS_PACKAGE)
        val gmsClone = gms.copy(instanceId = 2)
        for (apps in listOf(listOf(original, clone, gms, gmsClone), listOf(gmsClone, gms, clone, original))) {
            val state = GmsPackageState(apps, GmsProfile(), "example.app", 2)
            assertEquals(clone, state.installed("example.app"))
            assertEquals(2, state.visibleApps.size)
            assertEquals(clone, state.visibleApps.single { it.packageName == "example.app" })
            assertEquals(gms, state.installed(GmsPackageState.GMS_PACKAGE))
            assertEquals(original, GmsPackageState(apps, GmsProfile()).installed("example.app"))
        }
        assertEquals(clone, GmsPackageState(listOf(clone), GmsProfile()).installed("example.app"))
    }

    private fun app(pkg: String, vc: Long = 123, versionName: String = "1.2.3") = InstalledApp(
        packageName = pkg,
        label = pkg,
        versionName = versionName,
        versionCode = vc,
        userId = 0,
        virtualUid = 10001,
        slot = 1,
        abi = "arm64-v8a",
        minSdk = 26,
        targetSdk = 34,
        installedAt = 0L,
        apkPath = "/data/app/$pkg/base.apk",
        iconPath = null,
        launchComponent = "$pkg/.MainActivity",
        signatures = emptyList(),
        sizeBytes = 1,
    )

    @Test
    fun `gms package info reports profile version and system flag`() {
        val gms = app(GmsPackageState.GMS_PACKAGE, vc = 2313, versionName = "0.3.13")
        val info = GmsPackageSynthesizer.toPackageInfo(
            gms,
            versionCode = 250_952_077L,
            versionName = "25.09.52",
            asSystem = true,
        )

        assertEquals(GmsPackageState.GMS_PACKAGE, info.packageName)
        assertEquals("25.09.52", info.versionName)
        // 单测里 longVersionCode 的 setter 是 stub，这里校验 int 字段与版本名
        assertEquals(250_952_077, info.versionCode)
        assertTrue((info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0)
    }

    @Test
    fun `placeholder reports gsf as system app`() {
        val info = GmsPackageSynthesizer.placeholderPackageInfo(
            packageName = GmsPackageState.GSF_PACKAGE,
            versionCode = 250_952_077L,
            versionName = "25.09.52",
            gmsSourceDir = "/data/app/gms/base.apk",
        )
        assertEquals(GmsPackageState.GSF_PACKAGE, info.packageName)
        assertTrue((info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0)
    }

    @Test
    fun `trio is reported only when microg installed`() {
        val without = GmsPackageState(containerApps = listOf(app("com.example.app")), profile = GmsProfile())
        assertFalse(without.reportTrio)

        val with = GmsPackageState(
            containerApps = listOf(app(GmsPackageState.GMS_PACKAGE)),
            profile = GmsProfile(),
        )
        assertTrue(with.reportTrio)
        assertTrue(with.gmsInstalled)
    }

    @Test
    fun `uid lookup uses virtual uid`() {
        val state = GmsPackageState(listOf(app("com.example.app")), GmsProfile())
        assertEquals(10001, state.installed("com.example.app")?.virtualUid)
    }
}
