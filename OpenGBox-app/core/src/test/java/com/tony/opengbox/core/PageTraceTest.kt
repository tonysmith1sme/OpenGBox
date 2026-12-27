package com.tony.opengbox.core

import com.tony.opengbox.core.diagnostics.PageTrace
import com.tony.opengbox.core.diagnostics.PageTrace.Page
import com.tony.opengbox.core.diagnostics.PageTrace.Stage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PageTraceTest {
    @get:Rule val temp = TemporaryFolder()

    private fun begin(page: Page, slot: Int = 1) = requireNotNull(
        PageTrace.begin(temp.root, page, if (page == Page.LOGIN) 252432036 else 85222520, slot, 31),
    )

    @Test fun onlyTheRelevantEntryPagesProduceRecords() {
        assertEquals(Page.LOGIN, Page.identify("com.google.android.gms", "org.microg.gms.auth.login.LoginActivity"))
        assertEquals(Page.STORE, Page.identify("com.android.vending", "com.google.android.finsky.activities.MainActivity"))
        assertNull(Page.identify("com.android.vending", "org.microg.vending.ui.WorkAppsActivity"))
        assertNull(Page.identify("other", "org.microg.gms.auth.login.LoginActivity"))
        assertNull(Page.identify("com.google.android.gms", "org.microg.gms.ui.MainSettingsActivity"))
    }

    @Test fun interruptedLaunchAndCompletedLoginAreKeptSeparately() {
        begin(Page.STORE).mark(Stage.CREATE)
        val login = begin(Page.LOGIN, 2)
        listOf(Stage.CREATED, Stage.WINDOW, Stage.RESUMED, Stage.DRAW, Stage.RESUMED, Stage.BACK, Stage.DESTROY)
            .forEach(login::mark)
        val records = PageTrace.recent(temp.root)
        assertEquals(2, records.size)
        val store = records.single { it.title == Page.STORE.label }
        assertTrue(store.summary.contains("85222520 · API 31 · :g1"))
        assertTrue(store.summary.endsWith(Stage.CREATE.label))
        val page = records.single { it.title == Page.LOGIN.label }
        assertTrue(page.summary.contains("252432036 · API 31 · :g2"))
        assertEquals(1, Regex("onPostResume").findAll(page.summary).count())
        assertTrue(page.summary.endsWith(Stage.DESTROY.label))
    }

    @Test fun closingAnOlderPageAndClearingCannotReviveOldRecords() {
        val old = begin(Page.STORE)
        val current = begin(Page.STORE)
        current.mark(Stage.APP)
        old.mark(Stage.DESTROY)
        assertTrue(PageTrace.recent(temp.root).single().summary.endsWith(Stage.APP.label))
        assertTrue(temp.root.listFiles()!!.single().delete())
        current.mark(Stage.RESUMED)
        assertTrue(PageTrace.recent(temp.root).isEmpty())
    }

    @Test fun incompleteOrForeignRecordsAreIgnored() {
        begin(Page.LOGIN, 2)
        temp.root.listFiles()!!.single().appendText("unknown-private-text\nRESU")
        begin(Page.STORE)
        temp.root.listFiles()!!.single { it.name.startsWith("store-") }.writeText("bad")
        assertTrue(PageTrace.recent(temp.root).single().summary.endsWith(Stage.PROXY.label))
        assertNull(PageTrace.begin(null, Page.STORE, 1, 1, 31))
        assertNull(PageTrace.begin(temp.root, Page.STORE, 1, -1, 31))
    }
}
