package com.tony.opengbox.core.installer

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SessionApkSetTest {
    private val pkg = "example.game"
    private fun apk(file: String, name: String? = null, version: Long = 7, parent: String? = null,
        app: String = pkg) = SessionApkSet.Item(File(file),
        ManifestLauncher.Result(null, null, "", packageName = app, versionCode = version,
            splitName = name, configForSplit = parent))
    private val old = listOf(apk("base"), apk("feature", "maps"),
        apk("lang", "config.en", parent = "maps"), apk("other", "audio"))

    @Test fun incomingFilesCanBeRenamedAndUnchangedModulesArePreserved() {
        val incoming = listOf(apk("new", "camera"), apk("replacement", "maps"))
        val plan = SessionApkSet.plan(pkg, incoming, old, setOf("audio"))
        assertEquals(listOf("base", "replacement", "lang", "new"), plan.map { it.name })
        assertEquals(listOf("base", "other"),
            SessionApkSet.plan(pkg, emptyList(), old, setOf("maps", "config.en")).map { it.name })
    }

    @Test fun fullSessionsRequireOneBaseAndDoNotInheritFiles() {
        assertEquals(listOf(File("base")), SessionApkSet.plan(pkg, old.take(1), null, emptySet()))
        for (invalid in listOf(emptyList(), old.drop(1), listOf(old[0], old[0]), old + old.last())) {
            assertTrue(runCatching { SessionApkSet.plan(pkg, invalid, null, emptySet()) }.isFailure)
        }
        assertTrue(runCatching { SessionApkSet.plan(pkg, old, null, setOf("maps")) }.isFailure)
    }

    @Test fun mixedVersionsAndUnresolvedOrConflictingDependenciesAreRejected() {
        val invalid = listOf(
            listOf(apk("wrong", "camera", version = 99)) to emptySet(),
            listOf(apk("base", version = 99)) to emptySet(),
            listOf(apk("foreign", "camera", app = "other.app")) to emptySet(),
            listOf(apk("new", "maps")) to setOf("maps"),
            emptyList<SessionApkSet.Item>() to setOf("maps"),
            emptyList<SessionApkSet.Item>() to setOf("missing"),
            emptyList<SessionApkSet.Item>() to setOf(""),
            listOf(apk("extra", "../private")) to emptySet(),
        )
        for ((inputs, removed) in invalid) {
            assertTrue(runCatching { SessionApkSet.plan(pkg, inputs, old, removed) }.isFailure)
        }
    }
}
