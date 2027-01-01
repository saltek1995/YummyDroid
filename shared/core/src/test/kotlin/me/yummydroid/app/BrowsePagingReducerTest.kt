package me.yummydroid.app

import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.RepositoryContent
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.BrowseFilters
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BrowsePagingReducerTest {
    @Test
    fun withoutACursorOnlyAFullPageThatAddsTitlesCanContinue() {
        val existing = listOf(anime(1), anime(2))
        val duplicate = mergeAnimePage(existing, existing.reversed(), reset = false, pageSize = 2)
        assertEquals(existing, duplicate.items)
        assertFalse(duplicate.paging.canLoadMore)

        val overlap = mergeAnimePage(existing, listOf(anime(2), anime(3)), reset = false, pageSize = 2)
        assertEquals(listOf(1L, 2L, 3L), overlap.items.map { it.id })
        assertTrue(overlap.paging.canLoadMore)
        assertNull(overlap.paging.nextOffset)

        val reset = mergeAnimePage(overlap.items, listOf(anime(2)), reset = true, pageSize = 2)
        assertEquals(listOf(anime(2)), reset.items)
        assertFalse(reset.paging.canLoadMore)
    }

    @Test
    fun rawCursorSurvivesDuplicatePageAndAppendFailure() {
        val first = mergeAnimePage(emptyList(), listOf(anime(1)), true, 20,
            me.yummydroid.app.data.AnimePageCursor(40, true))
        val duplicate = mergeAnimePage(first.items, listOf(anime(1)), false, 20,
            me.yummydroid.app.data.AnimePageCursor(60, true))
        assertEquals(true, duplicate.paging.canLoadMore)
        val request = animePageRequest(LoadState.Ready(duplicate.items), duplicate.paging, false)!!
        assertEquals(60, request.offset)
        val failed = animePageFailureState(request.loadingPaging, false, "offline")
        assertEquals(60, animePageRequest(LoadState.Ready(duplicate.items), failed, false)!!.offset)
        assertEquals(0, animePageRequest(LoadState.Ready(duplicate.items), failed, true)!!.offset)
    }

    @Test
    fun pageRequestUsesOneOffsetAndLoadingPolicy() {
        val items = LoadState.Ready(listOf(anime(1), anime(2)))

        assertEquals(
            AnimePageRequest(
                offset = 0,
                loadingPaging = PagingUiState(canLoadMore = false),
            ),
            animePageRequest(
                items = items,
                paging = PagingUiState(canLoadMore = true),
                reset = true,
                canLoadMoreOnReset = false,
            ),
        )
        assertEquals(
            AnimePageRequest(
                offset = 2,
                loadingPaging = PagingUiState(isLoadingMore = true, canLoadMore = true),
            ),
            animePageRequest(
                items = items,
                paging = PagingUiState(canLoadMore = true),
                reset = false,
            ),
        )
        assertNull(
            animePageRequest(
                items = items,
                paging = PagingUiState(canLoadMore = false),
                reset = false,
            ),
        )
    }

    private val viewer = ContentContext(42, 2)
    private val filters = BrowseFilters(fromYear = 2026)
    private val current = AnimePageState(LoadState.Ready(listOf(anime(1))), PagingUiState(nextOffset = 20))

    private fun request(query: String = "", reset: Boolean = false) = requireNotNull(
        ClientCatalogPage.start(BrowseCriteria(query, filters), viewer, current, reset),
    )

    @Test
    fun catalogSuccessProducesStateAndMatchingRouteCacheTogether() = runBlocking {
        val load = request()
        val target = CatalogPageTarget(viewer, load.criteria, current.items)
        val result = requireNotNull(load.resolve({ target }) { RepositoryContent(listOf(anime(2))) })
        val cache = requireNotNull(result.cache)
        assertEquals(listOf(1L, 2L), result.page.items.readyListOrEmpty().map(Anime::id))
        assertEquals(result.page.items.readyListOrEmpty(), cache.animes)
        assertEquals(result.page.paging, cache.paging)
        assertEquals(viewer, cache.context)
    }

    @Test
    fun coveredCatalogRetainsCursorAndInterveningRatingUpdate() = runBlocking {
        val load = request()
        val changed = anime(1).copy(userRating = 8)
        var target = CatalogPageTarget(viewer, load.criteria, current.items)
        val update = requireNotNull(load.resolve({ target }) {
            target = target.copy(items = LoadState.Ready(listOf(changed)), visible = false)
            RepositoryContent(listOf(anime(2)), page = AnimePageCursor(40, true))
        })
        assertEquals(listOf(changed, anime(2)), update.cache?.animes)
        assertFalse(update.page.paging.isLoadingMore)
        assertEquals(40, update.page.paging.nextOffset)
    }

    @Test
    fun failedSiteRefreshAndAppendKeepTheVisibleOrCoveredListAndRetryCursor() = runBlocking {
        val load = request(reset = true)
        val target = CatalogPageTarget(viewer, load.criteria, current.items, visible = false)
        val failed = requireNotNull(load.resolve({ target }) { error("server") })
        assertEquals("server", failed.page.error)
        assertFalse(failed.page.paging.isLoadingMore)
        assertTrue(failed.page.paging.retryRefresh)
        for (visible in listOf(true, false)) {
            val page = target.copy(visible = visible)
            for (attempt in listOf(load, request())) {
                assertRetainedPage(attempt, page, fallback = false)
                assertRetainedPage(attempt, page, fallback = true)
            }
        }
    }

    private suspend fun assertRetainedPage(attempt: ClientCatalogPage, target: CatalogPageTarget, fallback: Boolean) {
        val covered = requireNotNull(attempt.resolve({ target }) {
            if (!fallback) error("offline")
            RepositoryContent(listOf(anime(2)), offlineFallback = true)
        })
        assertNull(covered.notice)
        assertNull(covered.cache)
        assertEquals(current.items, covered.page.items)
        assertFalse(covered.page.paging.savedTitles)
        assertFalse(covered.page.paging.isLoadingMore)
        val retry = requireNotNull(ClientCatalogPage.start(attempt.criteria, viewer, covered.page, reset = false))
        assertEquals(attempt.request.offset, retry.request.offset)
    }

    @Test
    fun catalogResultIsIgnoredWhenRequestFiltersChange() = runBlocking {
        val load = request()
        var target = CatalogPageTarget(viewer, load.criteria, current.items)
        assertNull(load.resolve({ target }) {
            target = target.copy(criteria = BrowseCriteria(filters = BrowseFilters(fromYear = 2025)))
            RepositoryContent(listOf(anime(2)))
        })
    }

    @Test
    fun failedFirstRequestWithoutLocalMatchesIsRetryableAndExplicitLocalSearchMayBeEmpty() = runBlocking {
        for (query in listOf("", "query")) for (explicit in listOf(true, false)) {
            val criteria = BrowseCriteria(query, filters.copy(offlineOnly = explicit))
            val load = requireNotNull(ClientCatalogPage.start(criteria, viewer, current, reset = true, keepReady = false))
            val target = CatalogPageTarget(viewer, criteria, load.pending.items)
            val result = requireNotNull(load.resolve({ target }) {
                RepositoryContent(emptyList(), offlineFallback = true, page = AnimePageCursor(0, false))
            })
            assertNull(result.notice)
            if (explicit) {
                assertEquals(LoadState.Ready(emptyList()), result.page.items)
                assertTrue(result.page.paging.savedTitles)
                assertFalse(result.page.paging.canLoadMore)
            } else {
                assertTrue(result.page.items is LoadState.Error)
                assertNull(result.cache)
            }
        }
    }

    @Test
    fun obsoleteSearchCannotOverwriteAnotherQueryOrPublishAnError() = runBlocking {
        for (fail in listOf(false, true)) {
            val load = request("old")
            var target = CatalogPageTarget(viewer, load.criteria, current.items)
            assertNull(load.resolve({ target }) {
                target = target.copy(criteria = BrowseCriteria("current", filters))
                if (fail) error("stale")
                RepositoryContent(listOf(anime(2)))
            })
        }
    }

    @Test
    fun failedManualRefreshRetainsResultsAndRetryUsesPageZeroForBothLists() = runBlocking {
        for (query in listOf("", "query")) {
            val load = request(query, reset = true)
            val target = CatalogPageTarget(viewer, load.criteria, current.items)
            val failed = requireNotNull(load.resolve({ target }) { error("server") })
            assertEquals(current.items, failed.page.items)
            assertTrue(failed.page.paging.retryRefresh)
            assertNull(failed.cache)
            val retry = requireNotNull(ClientCatalogPage.start(load.criteria, viewer, failed.page, reset = false))
            assertEquals(0, retry.request.offset)
            assertTrue(retry.reset)
            val updated = requireNotNull(retry.resolve({ target }) { RepositoryContent(listOf(anime(2))) })
            assertEquals(listOf(anime(2)), updated.cache?.animes)
        }
    }

    private fun anime(id: Long) = titleFixture(id, title = "Anime $id", year = 2026)
}
