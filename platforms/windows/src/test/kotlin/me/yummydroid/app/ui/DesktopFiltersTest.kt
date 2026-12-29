package me.yummydroid.app.ui

import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.catalogSortOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun BrowseFilters.filterGroup(title: String, catalog: FilterCatalog, history: Boolean = false): CatalogFilterGroup {
    fun label(id: Int) = desktopText(me.yummydroid.app.data.ContentLanguage.Russian, id)
    val sorts = catalogSortChoices(history, label(R.string.filter_history_order)) { label(it.catalogSortLabel()) }
    return catalogFilterSections(catalog, history, sorts).filterIsInstance<CatalogFilterGroup>().single { label(it.title) == title }
}

class DesktopFiltersTest {
    private val catalog = FilterCatalog(
        genres = listOf(FilterOption("Драма", "drama"), FilterOption("Комедия", "comedy")),
        types = listOf(FilterOption("Сериал", "tv"), FilterOption("Фильм", "movie")),
        studios = listOf(FilterOption("Студия А", "12")),
        creators = listOf(FilterOption("Автор Б", "45")),
    )

    private fun BrowseFilters.toggle(title: String, value: String): BrowseFilters {
        val group = filterGroup(title, catalog)
        return group.toggle(group.options.single { it.value == value })
    }

    @Test
    fun searchDistinguishesClearingFromInvalidInput() {
        assertEquals("", desktopSearchQuery(""))
        assertNull(desktopSearchQuery("  "))
        assertNull(desktopSearchQuery(" А "))
        assertEquals("А & Б+", desktopSearchQuery("  А & Б+ "))
    }

    @Test
    fun eachCatalogSortRestoresItsDefaultDirectionAndKeepsOtherFilters() {
        val filters = BrowseFilters(fromYear = 2022, sortForward = true)
        val group = filters.filterGroup("Сортировка", catalog)
        assertEquals(catalogSortOptions.map { it.apiValue }, group.options.map { it.value })
        assertFalse(group.options.any { it.value == AnimeSort.Year.apiValue })
        for (sort in catalogSortOptions) {
            val result = filters.toggle("Сортировка", sort.apiValue)
            assertEquals(BrowseFilters(fromYear = 2022, sort = sort), result)
            assertEquals(sort.forward, result.effectiveSortForward)
        }
    }

    @Test
    fun singleChoicesReplaceOrClearButVoicesCanBeCombined() {
        val filters = BrowseFilters()
            .toggle("Статус", "released").toggle("Статус", "ongoing")
            .toggle("Тип", "tv").toggle("Тип", "movie")
            .toggle("Сезон", "spring").toggle("Сезон", "fall")
            .toggle("Возраст", "1").toggle("Возраст", "3")
            .toggle("Озвучка", "subtitles").toggle("Озвучка", "dubbing")
        assertEquals(setOf("ongoing"), filters.statuses)
        assertEquals(setOf("movie"), filters.types)
        assertEquals(setOf("fall"), filters.seasons)
        assertEquals(setOf("3"), filters.ageRatings)
        assertEquals(setOf("subtitles", "dubbing"), filters.translates)
        assertEquals(6, filters.activeCount)
        assertTrue(filters.toggle("Статус", "ongoing").statuses.isEmpty())
    }

    @Test
    fun includingAndExcludingAGenreAreMutuallyExclusive() {
        val filters = BrowseFilters().toggle("Жанры", "drama").toggle("Жанры", "comedy")
            .toggle("Исключить жанры", "drama")
        assertEquals(setOf("comedy"), filters.genres)
        assertEquals(setOf("drama"), filters.excludedGenres)
        val included = filters.toggle("Жанры", "drama")
        assertEquals(setOf("drama", "comedy"), included.genres)
        assertTrue(included.excludedGenres.isEmpty())
    }

    @Test
    fun selectionsRemainRemovableWithoutACatalogAndNewLabelsWinOnRetry() {
        val filters = BrowseFilters(genres = setOf("drama"), excludedGenres = setOf("comedy"), types = setOf("tv"))
            .toggle("Студия", "12").toggle("Режиссёр", "45")
        val fallback = FilterCatalog.Empty.withSelections(filters)
        assertEquals(catalog.studios, fallback.studios)
        assertEquals(catalog.creators, fallback.creators)
        assertEquals(setOf("drama", "comedy"), fallback.genres.map { it.value }.toSet())
        assertEquals("tv", fallback.types.single().value)
        assertEquals(catalog, catalog.withSelections(filters.copy(studioTitles = mapOf("12" to "Старое название"))))
        val removed = filters.filterGroup("Студия", fallback).toggle(fallback.studios.single())
        assertTrue(removed.studios.isEmpty())
        assertTrue(removed.studioTitles.isEmpty())
        assertEquals(mapOf("45" to "Автор Б"), removed.creatorTitles)
    }

    @Test
    fun rangesPreservePartialInputAndRejectInvalidBounds() {
        val years = CatalogFilterRanges(BrowseFilters(fromYear = 1900, toYear = 2100)).years
        assertTrue(years.valid)
        assertFalse(years.copy(from = "20").valid)
        assertFalse(years.copy(to = "2101").valid)
        assertFalse(years.copy(from = "2024", to = "2023").valid)
        assertTrue(years.copy(from = "", to = "2023").valid)
        val rating = CatalogFilterRanges(BrowseFilters()).ratings.copy(from = "7,5", to = "10.0")
        assertTrue(rating.valid)
        assertEquals(7.5, rating.start!!, 0.0)
        assertFalse(rating.copy(to = "10,1").valid)
        assertFalse(rating.copy(from = "1e0").valid)
        val episodes = CatalogFilterRanges(BrowseFilters(episodeFrom = 0, episodeTo = 10000)).episodes
        assertTrue(episodes.valid)
        assertFalse(episodes.copy(from = "1.5").valid)
        assertFalse(episodes.copy(to = "10001").valid)
    }
}
