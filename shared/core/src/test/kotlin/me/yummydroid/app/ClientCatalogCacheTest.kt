package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ContentLanguage

class ClientCatalogCacheTest {
    private val cache = ClientCatalogCache<Any>()
    private val owner = ContentContext(profileId = 42, sessionRevision = 3)
    private val query = BrowseCriteria("North", BrowseFilters(fromYear = 2025))
    private val search = NavigationEntry(AppRoute.Home, BrowseSection.Catalog, query.filters, query.query, null)
    private val page = CatalogRouteCache(emptyList(), PagingUiState(canLoadMore = false, nextOffset = 80), owner)
    private val viewport = Any()

    @Test
    fun emptyPageRetainsItsCursorOnlyForTheOriginalQueryAndSession() {
        cache.save(query, page, viewport)
        val result = requireNotNull(cache.find(query, owner))
        assertSame(viewport, result.viewport)
        assertNull(cache.find(query.copy(query = ""), owner))
        assertNull(cache.find(query.copy(filters = BrowseFilters()), owner))
        val restored = search.restoreBrowse(owner, BrowseCriteria(), false, false, result.page)
        assertFalse(restored.shouldSearchNow)
        assertNull(restored.cachedCatalog)
        assertEquals(80, restored.cachedSearch?.paging?.nextOffset)
        for (next in listOf(
            owner.copy(profileId = null), owner.copy(sessionRevision = 4),
            owner.copy(language = ContentLanguage.English), owner.copy(offline = true),
        )) {
            assertNull(cache.find(query, next))
            val plan = search.restoreBrowse(next, query, false, false, page)
            assertNull(plan.cachedSearch)
            if (next.offline) assertEquals(BrowseSection.Downloads, plan.restoredHomeSection)
            else assertTrue(plan.shouldSearchNow)
        }
        cache.save(query, page.copy(context = ContentContext()), Any())
        assertNull(cache.find(query, owner))
    }

    @Test
    fun marksOnlyInvalidateDependentPagesAndRatingsKeepTheViewport() {
        val marked = BrowseCriteria(filters = BrowseFilters(userMarks = setOf("watched")))
        val excluded = BrowseCriteria(filters = BrowseFilters(excludedUserMarks = setOf("watched")))
        val anime = Anime(
            id = 1, title = "North", description = "", posterUrl = "", animeUrl = "", year = 2025,
            rating = null, views = 0, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
        )
        for (criteria in listOf(query, marked, excluded)) {
            cache.save(criteria, page.copy(animes = listOf(anime)), viewport)
        }
        cache.invalidateMarks()
        assertNull(cache.find(marked, owner))
        assertNull(cache.find(excluded, owner))
        cache.updateRating(1, 8, 8.5)
        val result = requireNotNull(cache.find(query, owner))
        assertSame(viewport, result.viewport)
        assertEquals(8, result.page.animes.single().userRating)
        assertEquals(8.5, result.page.animes.single().rating)
        assertSame(page.paging, result.page.paging)
    }

    @Test
    fun aSearchCannotStandInForTheCatalogButAnEmptyResultIsReusable() {
        val empty = AnimePageState(LoadState.Ready(emptyList()), page.paging)
        val single = ClientCatalogView(owner, query, empty)
        val unfiltered = search.copy(searchQuery = "")
        assertTrue(single.restoreHome(unfiltered, null).shouldLoadCatalog)
        assertSame(page, single.restoreHome(unfiltered, page).pageToRestore)
        assertNull(single.restoreHome(search, null).sectionToLoad)
        val retained = single.copy(search = empty)
        assertTrue(retained.restoreHome(unfiltered, null).canReuseCatalog)
        assertNull(retained.restoreHome(search, null).sectionToLoad)
    }

    @Test
    fun returningToHistoryPreservesInactiveCatalogCriteria() {
        val entry = search.copy(homeSection = BrowseSection.History, searchQuery = "old")
        val plan = entry.restoreBrowse(owner, query, true, true, page)
        assertEquals(query.query, plan.restoredSearchQuery)
        assertNull(plan.cachedSearch)
        assertNull(plan.cachedCatalog)
        assertFalse(plan.shouldSearchNow)
        assertFalse(plan.shouldLoadCatalog)
    }
}
