package com.tony.opengbox.core.installer

import org.junit.Assert.*
import org.junit.Test

class ApkSetIdentityTest {
    @Test fun rejectsDependencyCyclesButAcceptsSharedParents() {
        val a = split("a").copy(usesSplitName = "b")
        val b = split("b").copy(usesSplitName = "a")
        assertNotNull(ApkSetIdentity.validate("example.app", 42, listOf(a, b)))
        assertNotNull(ApkSetIdentity.validate("example.app", 42,
            listOf(split("self").copy(usesSplitName = "self"))))
        assertNull(ApkSetIdentity.validate("example.app", 42,
            listOf(a, split("c").copy(usesSplitName = "b"), split("b"))))
    }
    @Test fun requiresSelectedFeatureDependenciesRegardlessOfOrder() {
        val feature = split("feature")
        val config = split("feature.config.en").copy(configForSplit = "feature")
        val child = split("child").copy(usesSplitName = "feature")
        assertNull(ApkSetIdentity.validate("example.app", 42, listOf(config, child, feature)))
        assertNotNull(ApkSetIdentity.validate("example.app", 42, listOf(config)))
        assertNotNull(ApkSetIdentity.validate("example.app", 42, listOf(child)))
    }
    @Test fun requiresActualBaseManifest() {
        assertNull(ApkSetIdentity.validateBase("example.app", 42, split(null)))
        assertNotNull(ApkSetIdentity.validateBase("example.app", 42, split()))
        assertNotNull(ApkSetIdentity.validateBase("example.app", 42, split(null, version = 43)))
        assertNotNull(ApkSetIdentity.validateBase("example.app", 42,
            ManifestLauncher.Result(null, null, "parse failure")))
    }
    private fun split(name: String? = "config.arm64", pkg: String = "example.app", version: Long = 42) =
        ManifestLauncher.Result(null, null, "test", packageName = pkg, versionCode = version, splitName = name)

    @Test fun acceptsConsistentUniqueSplits() {
        assertNull(ApkSetIdentity.validate("example.app", 42, listOf(split(), split("config.en"))))
        assertNull(ApkSetIdentity.validate("example.app", 42, emptyList()))
    }
    @Test fun rejectsMixedOrAmbiguousSets() {
        for (items in listOf(listOf(split(pkg = "other.app")), listOf(split(version = 43)),
            listOf(split(null)), listOf(split(), split()))) {
            assertNotNull(ApkSetIdentity.validate("example.app", 42, items))
        }
    }
}
