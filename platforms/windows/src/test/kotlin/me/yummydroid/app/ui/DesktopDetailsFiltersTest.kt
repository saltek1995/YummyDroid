package me.yummydroid.app.ui

import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.FilterOption
import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopDetailsFiltersTest {
    @Test
    fun selectedGenreUsesItsTitleUntilTheCatalogSuppliesOne() {
        val filters = BrowseFilters(genres = setOf("1"))
        val tags = listOf(FilterOption("Приключения", "1"), FilterOption("Фэнтези", "2"))
        val fallback = FilterCatalog.Empty.withSelections(filters, tags)
        assertEquals(listOf(tags.first()), fallback.genres)
        assertEquals("Приключения", filters.filterGroup("Жанры", fallback).summary)

        val fresh = FilterCatalog(genres = listOf(FilterOption("Приключенческое", "1")))
        assertEquals(fresh, fresh.withSelections(filters, tags))
    }
}
