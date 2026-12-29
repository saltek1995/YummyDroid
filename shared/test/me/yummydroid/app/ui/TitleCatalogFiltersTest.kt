package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterOption

class TitleCatalogFiltersTest {
    @Test
    fun eachFactStartsAnIndependentCatalogSelection() {
        val opened = mutableListOf<BrowseFilters>()
        val links = titleCatalogFilters { opened += it }

        links.onYear(2025)
        links.onGenre(FilterOption("Драма", "drama"))
        links.onStudio(FilterOption("Студия А", "12"))
        links.onCreator(FilterOption("Режиссёр Б", "45"))

        assertEquals(
            listOf(
                BrowseFilters(fromYear = 2025, toYear = 2025),
                BrowseFilters(genres = setOf("drama")),
                BrowseFilters(studios = setOf("12"), studioTitles = mapOf("12" to "Студия А")),
                BrowseFilters(creators = setOf("45"), creatorTitles = mapOf("45" to "Режиссёр Б")),
            ),
            opened,
        )
    }
}
