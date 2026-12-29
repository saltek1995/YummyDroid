package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.RatingDetails

class DetailsFilterNavigationTest {
    @Test
    fun detailsFilterPushesCurrentDetailsRoute() {
        val state = YummyDroidUiState(
            route = AppRoute.Details(42L),
            homeSection = BrowseSection.History,
            filters = BrowseFilters(fromYear = 2024, toYear = 2024),
            searchQuery = "old",
            selectedVideoGroup = "AniLibria",
        )

        val transition = requireNotNull(state.navigationEntry().enterTitleCatalog(42, BrowseFilters(), state.contentContext()))
        val catalog = state.withCatalogFilters(transition, state.settings)
        val stack = catalog.navigationBackStack

        assertEquals(1, stack.size)
        assertEquals(AppRoute.Details(42L), stack.last().route)
        assertEquals(BrowseSection.History, stack.last().homeSection)
        assertEquals(state.filters, stack.last().filters)
        assertEquals("old", stack.last().searchQuery)
        assertEquals("AniLibria", stack.last().selectedVideoGroup)

        val back = backNavigationTransition(catalog, { null }, { null })
        assertEquals(state.navigationEntry(), back.state.navigationEntry())
        assertEquals(listOf(NavigationEffect.LoadAnimeDetails(42)), back.effects)
    }

    @Test
    fun explicitSourceRetainsItsParentsWhenTheHomeLayerIsAlreadyActive() {
        val home = YummyDroidUiState().navigationEntry()
        val state = YummyDroidUiState(
            route = AppRoute.Home,
            navigationBackStack = listOf(home),
            details = LoadState.Ready(minimalDetails(77L)),
            selectedVideoGroup = "AniLibria",
        )
        val link = requireNotNull(state.navigationEntry().enterTitleCatalog(42, BrowseFilters(), state.contentContext()))
        val catalog = state.withCatalogFilters(link, state.settings)
        assertEquals(listOf(AppRoute.Home, AppRoute.Details(42L)), catalog.navigationBackStack.map { it.route })
        assertEquals("AniLibria", catalog.navigationBackStack.last().selectedVideoGroup)
    }

    @Test
    fun changingCriteriaPreservesTitleButSelectingAPrimaryTabEndsTheVisit() {
        val title = YummyDroidUiState(route = AppRoute.Details(9))
        val link = checkNotNull(title.navigationEntry().enterTitleCatalog(9, BrowseFilters(), title.contentContext()))
        val catalog = title.withCatalogFilters(link, title.settings)
        assertEquals(listOf(title.navigationEntry()), catalog.withBrowseSection(BrowseSection.Catalog).navigationBackStack)
        val history = catalog.selectBrowseDestination(BrowseSection.History)
        assertEquals(BrowseSection.History, history.homeSection)
        assertEquals(emptyList(), history.navigationBackStack)
    }

    @Test
    fun staleOrOfflineClickCannotOpenTheCatalog() {
        val entry = YummyDroidUiState(route = AppRoute.Details(42)).navigationEntry()
        assertNull(entry.enterTitleCatalog(77, BrowseFilters(), ContentContext()))
        assertNull(entry.enterTitleCatalog(42, BrowseFilters(), ContentContext(offline = true)))
    }

    private fun minimalDetails(id: Long) = AnimeDetails(
        id = id,
        title = "Anime $id",
        otherTitles = emptyList(),
        description = "",
        posterUrl = "",
        backdropUrl = null,
        year = null,
        rating = null,
        views = 0L,
        status = "",
        type = "",
        minAge = "",
        genreTags = emptyList(),
        genres = emptyList(),
        episodeSummary = "",
        episodeAired = 0,
        episodeCount = 0,
        nextEpisodeText = "",
        durationSeconds = 0,
        ratingDetails = RatingDetails(),
        studios = emptyList(),
        creators = emptyList(),
        original = "",
        commentsCount = 0L,
        listsCount = 0L,
        translations = emptyList(),
        relatedAnime = emptyList(),
        screenshots = emptyList(),
        blockedIn = emptyList(),
    )
}
