package com.tony.opengbox.core.installer

import org.junit.Assert.*
import org.junit.Test

class ApkSetIdentityTest {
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
