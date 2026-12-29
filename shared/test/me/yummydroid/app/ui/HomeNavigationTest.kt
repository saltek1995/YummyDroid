package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.HomeBackAction
import me.yummydroid.app.defaultHomeSections
import me.yummydroid.app.homeBackAction
import me.yummydroid.app.normalizeSectionOrder
import me.yummydroid.app.restoreSectionOrder

class HomeNavigationTest {
    @Test
    fun storedOrderMustContainEveryHomeSectionExactlyOnce() {
        val names = listOf("Catalog", "History", "Schedule", "Downloads")
        assertEquals(names, defaultHomeSections.map { it.name })
        assertEquals(BrowseSection.entries.toSet(), defaultHomeSections.toSet())
        assertEquals(defaultHomeSections.reversed(), restoreSectionOrder(names.reversed(), defaultHomeSections))
        for (invalid in listOf(
            null, emptyList(), names.drop(1), names + "OldPage",
            names.drop(1) + "History", names.dropLast(1) + "OldPage",
        )) {
            assertEquals(defaultHomeSections, restoreSectionOrder(invalid, defaultHomeSections))
        }
    }

    @Test
    fun savingOrderTakesACopyAndRejectsDuplicateSections() {
        val editor = defaultHomeSections.reversed().toMutableList()
        val saved = normalizeSectionOrder(editor, defaultHomeSections)
        editor[0] = editor[1]
        assertEquals(defaultHomeSections.reversed(), saved)
        assertEquals(defaultHomeSections, normalizeSectionOrder(editor, defaultHomeSections))
    }

    @Test
    fun backClearsOnlyTheActiveSearchIncludingWhitespace() {
        for (query in listOf("title", "   ")) {
            val history = homeBackAction(BrowseSection.History, "catalog", query)
            assertEquals(HomeBackAction.ClearHistorySearch, history)
            assertTrue(history.clearsSearch)
            val catalog = homeBackAction(BrowseSection.Catalog, query, "history")
            assertEquals(HomeBackAction.ClearCatalogSearch, catalog)
            assertTrue(catalog.clearsSearch)
        }
    }

    @Test
    fun secondarySectionsReturnToCatalogWithoutClearingItsSearch() {
        for (section in listOf(BrowseSection.History, BrowseSection.Schedule, BrowseSection.Downloads)) {
            val historyQuery = if (section == BrowseSection.History) "" else "history"
            val action = homeBackAction(section, "catalog", historyQuery)
            assertEquals(HomeBackAction.ReturnToCatalog, action)
            assertFalse(action.clearsSearch)
        }
    }

    @Test
    fun catalogAndForcedOfflineDownloadsLeaveExitToTheHost() {
        assertEquals(HomeBackAction.None, homeBackAction(BrowseSection.Catalog, "", "history"))
        assertEquals(HomeBackAction.None, homeBackAction(
            BrowseSection.Downloads, "catalog", "history", forcedOfflineMode = true,
        ))
        assertFalse(HomeBackAction.None.clearsSearch)
    }
}
