package com.tony.opengbox.core

import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.storage.GuestLocaleStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GuestLocaleStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val app = InstalledApp(
        "example.language", "Example", "1", 1L, 0, 10001, 0, "x86", 26, 35, 0L,
        "base.apk", null, null, emptyList(), 0L,
    )

    @Test fun preservesScriptRegionOrderAndDeduplicates() {
        assertEquals("zh-Hant-TW,fr-CA,en-US", GuestLocaleStore.normalize("zh_hant_tw, fr-ca, EN-us,fr-CA"))
        assertEquals("", GuestLocaleStore.normalize("  "))
        for (bad in listOf("zh--TW", "en,", ",de", "123", "-fr", "en US", "und", "x-private")) {
            assertThrows(IllegalArgumentException::class.java) { GuestLocaleStore.normalize(bad) }
        }
    }

    @Test fun saveReplaceAndClearAffectOnlyOneOwner() {
        val store = GuestLocaleStore(temp.root)
        val copy = app.copy(instanceId = 2)
        val user = app.copy(userId = 10)
        val other = app.copy(packageName = "example.other")
        store.set(app, "de")
        store.set(copy, "fr-FR")
        store.set(user, "ja")
        store.set(copy, "zh-Hans-CN,fr")
        val reopened = GuestLocaleStore(temp.root)
        assertEquals("zh-Hans-CN,fr", reopened.get(copy))
        assertThrows(IllegalArgumentException::class.java) { reopened.set(copy, "bad!") }
        assertEquals("zh-Hans-CN,fr", store.get(copy))
        reopened.set(copy, "")
        assertEquals("", store.get(copy))
        assertEquals("de", store.get(app))
        assertEquals("ja", store.get(user))
        assertEquals("", store.get(other))
        assertThrows(IllegalArgumentException::class.java) { store.set(app.copy(packageName = "../outside"), "fr") }
    }
}
