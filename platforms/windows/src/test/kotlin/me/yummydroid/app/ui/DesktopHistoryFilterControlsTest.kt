package me.yummydroid.app.ui

import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.catalogSortOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopHistoryFilterControlsTest {
    private fun BrowseFilters.sortGroup(history: Boolean = true) =
        filterGroup("Сортировка", FilterCatalog.Empty, history)

    @Test
    fun historyAcceptsOneLetterAndBlankInputClearsOnlyItsQuery() {
        assertEquals("Я", desktopSearchQuery(" Я ", history = true))
        assertEquals("", desktopSearchQuery("  ", history = true))
        assertNull(desktopSearchQuery(" Я "))
        assertNull(desktopSearchQuery("  "))
    }

    @Test
    fun choosingAnyCatalogSortCountsOnceAndReturningToHistoryOrderPreservesFilters() {
        val filters = BrowseFilters(unfinishedOnly = true, genres = setOf("drama"), fromYear = 2020)
        val group = filters.sortGroup()
        val date = group.options.first()
        assertEquals("По дате просмотра", date.title)
        assertEquals(date.title, group.summary)
        assertFalse(group.active)
        assertEquals(catalogSortOptions.map { it.apiValue }, group.options.drop(1).map { it.value })
        assertEquals(group.options.drop(1), filters.sortGroup(history = false).options)

        for (sort in catalogSortOptions) {
            val option = group.options.single { it.value == sort.apiValue }
            val applied = group.toggle(option).normalizedForFiltersDialog(isHistory = true)
            assertEquals(filters.copy(sort = sort, sortExplicitlySelected = true), applied)
            assertEquals(filters.activeCount + 1, applied.activeCount)
            val reopened = applied.sortGroup()
            assertTrue(reopened.active)
            assertEquals(option.title, reopened.summary)
            assertEquals(filters, reopened.toggle(date).normalizedForFiltersDialog(isHistory = true))
        }
    }

    @Test
    fun historyKeepsUnfinishedThroughNormalizationWithoutChangingCatalogDefaults() {
        val filters = BrowseFilters(unfinishedOnly = true, genres = setOf("a", "b"), excludedGenres = setOf("b"))
        val normalized = filters.normalizedForFiltersDialog(isHistory = true)
        assertEquals(filters.copy(genres = setOf("a")), normalized)
        assertEquals(normalized.copy(unfinishedOnly = false), filters.normalizedForFiltersDialog(isHistory = false))
        val catalog = BrowseFilters().sortGroup(history = false)
        assertFalse(catalog.active)
        assertEquals("ТОП", catalog.summary)
        assertEquals(BrowseFilters(), catalog.toggle(catalog.options.single { it.value == AnimeSort.Top.apiValue }))
    }
}
