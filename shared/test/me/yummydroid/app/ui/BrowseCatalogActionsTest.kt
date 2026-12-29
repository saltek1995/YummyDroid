package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.BrowseControls
import me.yummydroid.app.BrowseCriteria
import me.yummydroid.app.data.BrowseFilters
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.BrowseSection

class BrowseCatalogActionsTest {
    @Test
    fun browseCatalogActionsAreEnabledForOnlineCatalogAndHistory() {
        assertTrue(browseCatalogActionsEnabledForSection(BrowseSection.Catalog, forcedOfflineMode = false))
        assertFalse(browseCatalogActionsEnabledForSection(BrowseSection.Schedule, forcedOfflineMode = false))
        assertTrue(browseCatalogActionsEnabledForSection(BrowseSection.History, forcedOfflineMode = false))
        assertFalse(browseCatalogActionsEnabledForSection(BrowseSection.History, forcedOfflineMode = true))
        assertFalse(browseCatalogActionsEnabledForSection(BrowseSection.Downloads, forcedOfflineMode = false))
        assertFalse(browseCatalogActionsEnabledForSection(BrowseSection.Catalog, forcedOfflineMode = true))
    }

    @Test fun queryAndFilterBadgeBelongToTheirOwnTab() {
        val controls = BrowseControls(BrowseCriteria("Море", BrowseFilters(fromYear = 2020)), emptyList(), history = true)
        val page = ClientShelfPage(BrowseSection.History, controls)
        assertEquals("Море", page.query)
        assertEquals(1, page.filters)
        assertTrue(page.refreshHistory)
        val catalog = ClientShelfPage(BrowseSection.Catalog, controls)
        assertTrue(catalog.searchable)
        assertEquals("", catalog.query)
        assertEquals(0, catalog.filters)
        val next = ClientShelfPage(BrowseSection.Catalog, controls.copy(history = false))
        assertEquals("Море", next.query)
        assertFalse(next.refreshHistory)
    }

    @Test fun backgroundHiddenOfflineAndIndependentPagesHaveNoSearchOrSync() {
        val controls = BrowseControls(BrowseCriteria("Лето", BrowseFilters(toYear = 2025)), emptyList(), history = true)
        for (page in listOf(
            ClientShelfPage(null, controls), ClientShelfPage(BrowseSection.Schedule, controls),
            ClientShelfPage(BrowseSection.Downloads, controls), ClientShelfPage(BrowseSection.History, controls, offline = true),
            ClientShelfPage(BrowseSection.History, controls, visible = false),
        )) {
            assertFalse(page.searchable)
            assertFalse(page.refreshHistory)
            assertEquals("", page.query)
            assertEquals(0, page.filters)
        }
    }
}
