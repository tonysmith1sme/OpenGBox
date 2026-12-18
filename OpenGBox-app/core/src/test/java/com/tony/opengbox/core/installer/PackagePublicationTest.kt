package com.tony.opengbox.core.installer

import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.storage.AppRegistry
import com.tony.opengbox.core.storage.ContainerPaths
import java.io.File
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackagePublicationTest {
    @get:Rule val temp = TemporaryFolder()

    private val pkg = "com.fixture.example"
    private fun desired(i: Int = 1) = InstalledApp(
        packageName = pkg, label = pkg, versionName = "1", versionCode = 1, userId = 0,
        virtualUid = 11000 + i, slot = i, abi = "x86_64", minSdk = 26, targetSdk = 35,
        installedAt = 0, apkPath = "", iconPath = null, launchComponent = null,
        signatures = emptyList(), sizeBytes = 10, instanceId = i,
    )
    private fun payload(name: String) = File(temp.root, name).apply { writeText(name) }

    private inner class Fixture(val root: File) {
        val paths = ContainerPaths(root)
        val registry = AppRegistry(paths.registryFile(0))
        // These atomic publication tests use byte markers, not APKs.
        val publication = PackagePublication(paths, registry, 0) { app, _, _ -> app.signatures }
        val apk = paths.apkFile(0, pkg)
        val appDir = paths.appDir(0, pkg)
        val expansionDir = File(paths.dataDir(0, pkg), "external/obb")
        fun capture(destination: File) {
            // Locks are live kernel objects and Windows prevents reading their files.
            for (entry in paths.userDir(0).listFiles().orEmpty()) {
                if (!entry.name.endsWith(".lock")) {
                    entry.copyRecursively(File(destination, entry.relativeTo(root).path))
                }
            }
        }
        fun install() = publication.exclusive {
            publish(desired(), payload("old"), listOf(payload("oldSplit"), payload("oldLang")),
                listOf(payload("old.obb")), icon = { it.writeText("oldIcon") })
        }

        fun verifyOriginal() {
            assertEquals("old", apk.readText())
            assertEquals("oldSplit", File(appDir, "split-0.apk").readText())
            assertEquals("oldLang", File(appDir, "split-1.apk").readText())
            assertEquals("oldIcon", File(appDir, "icon.png").readText())
            assertEquals("old.obb", File(expansionDir, "old.obb").readText())
            assertFalse(File(expansionDir, "new.obb").exists())
            assertFalse(File(paths.userDir(0), ".package-update").exists())
        }
    }

    @Test fun identityFollowsTheDestinationOnlyAcrossUpdates() {
        val f = Fixture(temp.newFolder())
        val original = f.install()
        assertTrue(original.installationId.isNotBlank())
        assertEquals(original.installedAt, original.firstInstalledAt)
        val update = f.install()
        assertTrue(update.installedAt > original.installedAt)
        assertEquals(original.firstInstalledAt, update.firstInstalledAt)
        assertEquals(original.installationId, update.installationId)
        assertEquals(update, AppRegistry(f.paths.registryFile(0)).find(pkg))
        val second = f.publication.exclusive {
            publish(update.copy(instanceId = 2), payload("second"), emptyList())
        }
        assertNotEquals(update.installationId, second.installationId)
        assertEquals(second.installedAt, second.firstInstalledAt)
        f.registry.remove(pkg, 2)
        val fresh = f.publication.exclusive {
            publish(second, payload("fresh"), emptyList())
        }
        assertNotEquals(second.installationId, fresh.installationId)
        assertEquals(update, f.registry.find(pkg))
    }

    @Test fun preMigrationRecordKeepsTheOriginalTimeAndExistingCallbacks() {
        val f = Fixture(temp.newFolder())
        f.registry.upsert(desired().copy(installedAt = 17, firstInstalledAt = 17))
        val file = f.paths.registryFile(0)
        val document = org.json.JSONObject(file.readText())
        val rows = document.getJSONArray("apps")
        rows.getJSONObject(0).remove("installationId")
        rows.getJSONObject(0).remove("firstInstalledAt")
        file.writeText(document.toString())
        val current = f.install()
        assertEquals("", current.installationId)
        assertEquals(17L, current.firstInstalledAt)
        assertTrue(current.installedAt > current.firstInstalledAt)
    }

    @Test fun verificationReadsStagedCopiesBeforeAnyLiveFileChanges() {
        val f = Fixture(temp.newFolder())
        val prior = f.install()
        val input = payload("replacement")
        val publication = PackagePublication(f.paths, f.registry, 0) { _, existing, files ->
            assertEquals(prior, existing)
            assertNotEquals(input.canonicalFile, files.first().canonicalFile)
            assertEquals(listOf("replacement", "changedSplit"), files.map { it.readText() })
            assertEquals("old", f.apk.readText())
            throw ApkSetVerifier.Rejected(-104, "different split signer")
        }
        val error = runCatching {
            publication.exclusive { publish(desired(), input, listOf(payload("changedSplit"))) }
        }.exceptionOrNull()
        assertEquals(-104, (error as ApkSetVerifier.Rejected).status)
        assertEquals(prior, f.registry.find(pkg))
        f.verifyOriginal()
    }

    @Test fun registryFailureRestoresEveryOriginalAndRemovesAdditions() {
        val f = Fixture(temp.newFolder())
        val prior = f.install()
        val note = File(f.expansionDir, "unrelated.dat").apply { writeText("keep") }
        val error = runCatching {
            f.publication.exclusive {
                publish(desired(), payload("new"), listOf(payload("newSplit")),
                    listOf(payload("new.obb")), register = {
                        assertEquals("new", f.apk.readText())
                        assertFalse(File(f.appDir, "split-1.apk").exists())
                        error("registry unavailable")
                    })
            }
        }.exceptionOrNull()
        assertEquals("registry unavailable", error?.message)
        assertEquals(prior, f.registry.find(pkg))
        assertEquals("keep", note.readText())
        f.verifyOriginal()
    }

    @Test fun missingInputPreservesLiveFilesBeforeAnyPublish() {
        val f = Fixture(temp.newFolder())
        f.install()
        assertTrue(runCatching {
            f.publication.exclusive {
                publish(desired(), payload("new"), listOf(File(temp.root, "missing")))
            }
        }.isFailure)
        f.verifyOriginal()
    }

    @Test fun recreateFromDiskImmediatelyBeforeAndAfterRegistryCommit() {
        val f = Fixture(temp.newFolder())
        val old = f.install()
        val before = temp.newFolder()
        val after = temp.newFolder()
        val updated = f.publication.exclusive {
            publish(desired(), payload("updated"), emptyList(), listOf(payload("new.obb")), register = {
                // Capture the actual journal, payloads and backups at the two crash points.
                f.capture(before)
                f.registry.upsert(it)
                f.capture(after)
            })
        }
        val rolledBack = Fixture(before)
        rolledBack.verifyOriginal()
        assertEquals(old.installedAt, rolledBack.registry.find(pkg)?.installedAt)
        val kept = Fixture(after)
        assertEquals(updated.installedAt, kept.registry.find(pkg)?.installedAt)
        assertEquals("updated", kept.apk.readText())
        assertFalse(File(kept.appDir, "split-0.apk").exists())
        assertFalse(File(kept.appDir, "icon.png").exists())
        assertEquals("new.obb", File(kept.expansionDir, "new.obb").readText())
        assertFalse(File(kept.expansionDir, "old.obb").exists())
        assertFalse(File(kept.paths.userDir(0), ".package-update").exists())
    }

    @Test fun concurrentPublishersAllocateDifferentInstancesAndVirtualIds() {
        val f = Fixture(temp.newFolder())
        f.install()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val jobs = (1..4).map { n ->
                pool.submit<InstalledApp> {
                    val registry = AppRegistry(f.paths.registryFile(0))
                    PackagePublication(f.paths, registry, 0) { app, _, _ -> app.signatures }.exclusive {
                        val app = desired(registry.allocateInstanceId(pkg)).copy(
                            virtualUid = registry.nextVirtualUid(), slot = registry.allocateSlot())
                        publish(app, payload("clone-$n"), emptyList())
                    }
                }
            }
            val copies = jobs.map { it.get() }
            assertEquals(4, copies.map { it.virtualUid }.toSet().size)
            assertEquals(4, copies.map { it.slot }.toSet().size)
            assertEquals((2..5).toSet(), copies.map { it.instanceId }.toSet())
            copies.forEachIndexed { index, copy -> assertEquals("clone-${index + 1}", File(copy.apkPath).readText()) }
            f.verifyOriginal()
        } finally { pool.shutdownNow() }
    }

    @Test fun invalidIdentityAndDuplicateExpansionLeaveOtherFilesAlone() {
        val f = Fixture(temp.newFolder())
        f.install()
        for (bad in listOf(desired(0), desired().copy(userId = 1),
            desired().copy(packageName = "."), desired().copy(packageName = ".."))) {
            assertTrue(runCatching {
                f.publication.exclusive { publish(bad, payload("new"), emptyList()) }
            }.isFailure)
        }
        val file = payload("same.obb")
        assertTrue(runCatching {
            f.publication.exclusive { publish(desired(), payload("new"), emptyList(), listOf(file, file)) }
        }.isFailure)
        f.verifyOriginal()
    }

    @Test fun failedFirstInstallLeavesNoArtifactsOrRegistryEntry() {
        val f = Fixture(temp.newFolder())
        assertTrue(runCatching {
            f.publication.exclusive {
                publish(desired(), payload("bad"), listOf(payload("lang")), register = { error("abort") })
            }
        }.isFailure)
        assertFalse(f.apk.exists())
        assertFalse(File(f.appDir, "split-0.apk").exists())
        assertTrue(f.registry.list().isEmpty())
    }
}
