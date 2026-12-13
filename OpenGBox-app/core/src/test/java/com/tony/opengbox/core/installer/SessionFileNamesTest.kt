package com.tony.opengbox.core.installer

import org.junit.Assert.*
import org.junit.Test

class SessionFileNamesTest {
    @Test fun protectsMetadataAndAtomicBackups() {
        for (name in listOf("session.json", "session.json.bak", "session.json.new", "../base.apk", ".", "..")) {
            try { SessionFileNames.requirePayload(name); fail(name) }
            catch (expected: IllegalArgumentException) { }
        }
        for (name in listOf("base.apk", "config.arm64", "app.metadata")) SessionFileNames.requirePayload(name)
        assertTrue(SessionFileNames.isInternal("session.json.bak"))
        assertFalse(SessionFileNames.isInternal("base.apk"))
    }
}
