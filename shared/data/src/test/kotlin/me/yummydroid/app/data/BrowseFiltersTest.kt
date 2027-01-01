package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals

class BrowseFiltersTest {
    @Test
    fun defaultsHaveNoActiveFilters() {
        val filters = BrowseFilters()

        assertEquals(0, filters.activeCount)
        assertEquals(AnimeStatusFilter.All, filters.status)
        assertEquals(AnimeGenreFilter.All, filters.genre)
    }

    @Test
    fun changingSortAlwaysRestoresTheStandardOrder() {
        val transitions = listOf(
            BrowseFilters(sort = AnimeSort.Rating, sortForward = false) to AnimeSort.Id,
            BrowseFilters(sort = AnimeSort.Rating, sortForward = true) to AnimeSort.Id,
            BrowseFilters(sort = AnimeSort.Top, sortForward = true) to AnimeSort.Id,
            BrowseFilters(sort = AnimeSort.Top, sortForward = false) to AnimeSort.Id,
            BrowseFilters(sort = AnimeSort.Id, sortForward = true) to AnimeSort.Top,
        )
        for ((original, selected) in transitions) {
            val filters = original.copy(statuses = setOf("released"), genres = setOf("42"))
            val changed = filters.withCatalogSort(selected)
            assertEquals(filters.copy(sort = selected, sortForward = null), changed)
            assertEquals(selected.forward, changed.effectiveSortForward)
        }
        for (sort in catalogSortOptions) {
            assertEquals(sort.forward.toString(), BrowseFilters(sort = sort).toApiParams().toMap()["sort_forward"])
        }
    }

    @Test
    fun activeCountIncludesEveryFilterKindAndNonDefaultSort() {
        val ranges = BrowseFilters(
            fromYear = 2000, toYear = 2020,
            minRating = 5.0, maxRating = 9.0,
            episodeFrom = 1, episodeTo = 12,
        )
        assertEquals(6, ranges.activeCount)

        val categories = ranges.copy(
            statuses = setOf("released"), seasons = setOf("winter"), types = setOf("tv"),
            genres = setOf("action"), excludedGenres = setOf("horror"),
            studios = setOf("studio"), creators = setOf("creator"),
            translates = setOf("dubbing"), ageRatings = setOf("2"),
        )
        assertEquals(15, categories.activeCount)

        val personal = categories.copy(
            userMarks = setOf("0"), excludedUserMarks = setOf("3"), offlineOnly = true,
        )
        assertEquals(18, personal.activeCount)
        assertEquals(19, personal.copy(sort = AnimeSort.Title).activeCount)
    }

    @Test
    fun animeQueryParamsPreserveFiltersPaginationAndIds() {
        val filters = BrowseFilters(
            sort = AnimeSort.Title,
            genres = setOf("action"),
        )

        assertEquals(
            listOf(
                "sort" to AnimeSort.Title.apiValue,
                "sort_forward" to AnimeSort.Title.forward.toString(),
                "genres" to "action",
                "q" to "query",
                "limit" to "24",
                "offset" to "0",
                "ids" to "7",
                "ids" to "9",
            ),
            filters.toAnimeQueryParams(
                query = "query",
                limit = 24,
                offset = -5,
                ids = linkedSetOf(7L, 9L),
            ),
        )
    }

    @Test
    fun queriesReachTheServerWithoutInventedQuotesOrNormalization() {
        for (input in listOf("Death Note", "  Death\tNote  ", "\"Death Note\"", "Death \"Note\"", "")) {
            val params = BrowseFilters().toAnimeQueryParams(input, 24, 0, emptySet())
            assertEquals(input, params.single { it.first == "q" }.second)
        }
    }

    @Test
    fun featuredAnimeQueryOmitsSearchParameter() {
        val params = BrowseFilters().toAnimeQueryParams(
            query = null,
            limit = 12,
            offset = 5,
            ids = emptySet(),
        )

        assertEquals(false, params.any { it.first == "q" })
        assertEquals("12", params.first { it.first == "limit" }.second)
        assertEquals("5", params.first { it.first == "offset" }.second)
    }
}
