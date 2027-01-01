package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertFailsWith
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.RepositoryContent
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.BrowseFilters

class CatalogPagingTest {
    private val first = Anime(
        id = 1, title = "First", description = "", posterUrl = "", animeUrl = "", year = null,
        rating = null, views = 0, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
    )
    private val second = first.copy(id = 2, title = "Second")
    private val current = AnimePageState(LoadState.Ready(listOf(first)), PagingUiState(nextOffset = 40))

    @Test
    fun networkAndLocalCursorsCannotBeMixedAndRefreshRetriesTheSite() = runBlocking {
        for (context in listOf(ContentContext(), ContentContext(42, 3))) for (query in listOf("", "свет")) {
            val criteria = BrowseCriteria(query)
            val load = checkNotNull(ClientCatalogPage.start(criteria, context, current, reset = true, keepReady = false))
            val target = CatalogPageTarget(context, criteria, load.pending.items)
            val update = checkNotNull(load.resolve({ target }) {
                RepositoryContent(listOf(first), offlineFallback = true, page = AnimePageCursor(1, true))
            })
            assertEquals(CatalogNotice.SavedTitles, update.notice)
            assertEquals(context, update.cache?.context)
            assertTrue(update.page.paging.savedTitles)
            val next = checkNotNull(ClientCatalogPage.start(criteria, context, update.page, reset = false))
            assertTrue(next.request.filters.offlineOnly)
            assertEquals(load.request.query, next.request.query)
            assertEquals(1, next.request.offset)
            val local = checkNotNull(next.resolve({ target.copy(items = update.page.items) }) {
                RepositoryContent(listOf(second), page = AnimePageCursor(2, false))
            })
            assertNull(local.notice)
            assertEquals(listOf(first, second), local.cache?.animes)
            assertTrue(local.page.paging.savedTitles)
            assertFalse(local.page.paging.canLoadMore)
            val refresh = checkNotNull(ClientCatalogPage.start(criteria, context, local.page, reset = true))
            assertFalse(refresh.request.filters.offlineOnly)
            assertEquals(0, refresh.request.offset)
            val restored = checkNotNull(refresh.resolve({ target.copy(items = local.page.items) }) {
                RepositoryContent(listOf(second), page = AnimePageCursor(36, true))
            })
            assertEquals(listOf(second), restored.cache?.animes)
            assertFalse(restored.page.paging.savedTitles)
            assertEquals(36, restored.page.paging.nextOffset)
        }
    }

    @Test
    fun catalogAndSearchUseTheSamePageWindowAndRawServerCursor() = runBlocking {
        val viewer = ContentContext(42, 3)
        for ((text, term) in listOf(" " to null, "  свет  " to "свет")) {
            val load = requireNotNull(ClientCatalogPage.start(BrowseCriteria(text), viewer, current, false, false))
            assertTrue(load.pending.paging.isLoadingMore)
            val result = load.resolve({ CatalogPageTarget(viewer, load.criteria, current.items) }) { request ->
                assertEquals(40, request.offset)
                assertEquals(36, request.limit)
                assertEquals(term, request.query)
                RepositoryContent(listOf(second))
            }
            assertEquals(listOf(first, second), result?.cache?.animes)
        }
    }

    @Test
    fun rejectObsoleteResponsesEvenWhenTheTransportIgnoresCancellation() = runBlocking {
        val viewer = ContentContext(42, 3, ContentLanguage.Russian)
        val load = requireNotNull(ClientCatalogPage.start(BrowseCriteria(), viewer, current, true, true))
        assertSame(current.items, load.pending.items)
        assertEquals(0, load.request.offset)
        for (replacement in listOf(
            viewer.copy(profileId = 7), viewer.copy(sessionRevision = 4),
            viewer.copy(language = ContentLanguage.English), viewer.copy(offline = true),
        )) {
            var owner = viewer
            val result = load.resolve({ CatalogPageTarget(owner, load.criteria, current.items) }) {
                owner = replacement
                RepositoryContent(listOf(second))
            }
            assertNull(result)
            assertNull(load.resolve({ CatalogPageTarget(owner, load.criteria, current.items) }) { error("must skip obsolete request") })
        }
        var currentCriteria: BrowseCriteria? = load.criteria
        assertNull(load.resolve({ currentCriteria?.let { CatalogPageTarget(viewer, it, current.items) } }) {
            currentCriteria = BrowseCriteria("изменённый запрос")
            RepositoryContent(listOf(second))
        })
        currentCriteria = load.criteria
        assertNull(load.resolve({ currentCriteria?.let { CatalogPageTarget(viewer, it, current.items) } }) {
            currentCriteria = null
            error("obsolete error")
        })
        assertFailsWith<CancellationException> {
            load.resolve({ CatalogPageTarget(viewer, load.criteria, current.items) }) { throw CancellationException() }
        }
        Unit
    }

    @Test
    fun duplicateAppendAdvancesRawCursorAndRetryReusesIt() {
        val loading = current.start(reset = false)
        assertSame(current.items, loading.items)
        assertTrue(loading.paging.isLoadingMore)
        assertNull(animePageRequest(loading.items, loading.paging, reset = false))

        val duplicate = requireNotNull(loading.complete(
            AnimePageResult.Success(listOf(first), 20, AnimePageCursor(60, true)),
            reset = false, isCurrent = true,
        ))
        assertEquals(current.items, duplicate.items)
        assertEquals(PagingUiState(nextOffset = 60), duplicate.paging)
        val failed = requireNotNull(duplicate.start(reset = false).complete(
            AnimePageResult.Failure("offline"), reset = false, isCurrent = true,
        ))
        assertSame(duplicate.items, failed.items)
        assertEquals("offline", failed.error)
        assertFalse(failed.paging.isLoadingMore)
        assertFalse(failed.paging.retryRefresh)
        val retry = requireNotNull(animePageRequest(failed.items, failed.paging, reset = false))
        assertEquals(60, retry.offset)
        val retrying = failed.loading(retry, reset = false)
        assertNull(retrying.error)
        val page = requireNotNull(retrying.complete(
            AnimePageResult.Success(listOf(first, second), 20), reset = false, isCurrent = true,
        ))
        assertEquals(listOf(first, second), page.items.readyListOrEmpty())
        assertFalse(page.paging.canLoadMore)
    }

    @Test
    fun retainedRefreshPreservesTheServerCursorButBlocksConcurrentAppend() {
        val loading = current.start(reset = true, keepReady = true)
        assertTrue(loading.paging.canLoadMore)
        assertNull(animePageRequest(loading.items, loading.paging, reset = false))
        val failed = requireNotNull(loading.complete(AnimePageResult.Failure("offline"), reset = true, isCurrent = true))
        assertTrue(failed.paging.canLoadMore)
        assertTrue(failed.paging.retryRefresh)
        assertEquals(40, failed.paging.nextOffset)
        assertNull(animePageRequest(failed.items, failed.paging, reset = false))
    }

    @Test
    fun retainedRefreshOfLastPageRetriesFromZeroAndReplacesTheOldTitles() {
        val last = current.copy(paging = current.paging.copy(canLoadMore = false))
        val loading = last.start(reset = true, keepReady = true)
        assertSame(last.items, loading.items)
        assertFalse(loading.paging.retryRefresh)
        assertNull(animePageRequest(loading.items, loading.paging, reset = false))
        val failed = requireNotNull(loading.complete(
            AnimePageResult.Failure("server"), reset = true, isCurrent = true,
        ))
        assertSame(last.items, failed.items)
        assertEquals("server", failed.error)
        assertEquals(40, failed.paging.nextOffset)
        assertFalse(failed.paging.canLoadMore)
        assertTrue(failed.paging.retryRefresh)
        val retry = requireNotNull(animePageRequest(failed.items, failed.paging, reset = failed.paging.retryRefresh))
        assertEquals(0, retry.offset)
        val retrying = failed.loading(retry, reset = true, keepReady = true)
        assertNull(retrying.error)
        val refreshed = requireNotNull(retrying.complete(
            AnimePageResult.Success(listOf(second, second), 2, AnimePageCursor(2, false)),
            reset = true, isCurrent = true,
        ))
        assertEquals(listOf(second), refreshed.items.readyListOrEmpty())
        assertEquals(PagingUiState(canLoadMore = false, nextOffset = 2), refreshed.paging)
    }

    @Test
    fun resetWithoutRetentionOrWithoutTitlesShowsThePageError() {
        val empty = current.copy(items = LoadState.Ready(emptyList()))
        for (loading in listOf(current.start(reset = true), empty.start(reset = true, keepReady = true))) {
            assertEquals(LoadState.Loading, loading.items)
            assertNull(loading.paging.nextOffset)
            val failed = requireNotNull(loading.complete(
                AnimePageResult.Failure("unavailable"), reset = true, isCurrent = true,
            ))
            assertEquals(LoadState.Error("unavailable"), failed.items)
            assertEquals("unavailable", failed.error)
            assertEquals(PagingUiState(), failed.paging)
        }
    }

    @Test
    fun emptyRefreshIsASuccessAndClearsTheRetainedList() {
        val page = requireNotNull(current.start(reset = true, keepReady = true).complete(
            AnimePageResult.Success(emptyList(), 20), reset = true, isCurrent = true,
        ))
        assertEquals(LoadState.Ready(emptyList<Anime>()), page.items)
        assertNull(page.error)
        assertFalse(page.paging.canLoadMore)
    }

    @Test
    fun supersededSuccessAndFailureProduceNoUpdate() {
        for (reset in listOf(false, true)) {
            val loading = current.start(reset, keepReady = true)
            assertNull(loading.complete(AnimePageResult.Success(listOf(second), 20), reset, isCurrent = false))
            assertNull(loading.complete(AnimePageResult.Failure("late"), reset, isCurrent = false))
        }
    }

    private fun AnimePageState.start(reset: Boolean, keepReady: Boolean = false): AnimePageState =
        loading(requireNotNull(animePageRequest(items, paging, reset)), reset, keepReady)

    @Test
    fun onlyTheVisibleCatalogCanAppendAndRefreshingADifferentSectionDoesNotTouchItsCursor() {
        val events = mutableListOf<String>()
        val home = ClientHomeContent(
            catalog = { events += it.name },
            schedule = { events += "schedule:$it" },
            history = { events += "history:$it" },
            downloads = { force, recheck -> events += "downloads:$force:$recheck" },
            offlineHome = { events += "offline" },
        )
        for (section in BrowseSection.entries) {
            home.more(section, atHome = false)
            home.more(section, atHome = true, offline = true)
            home.more(section, atHome = true)
        }
        assertEquals(listOf("More"), events)
        events.clear()
        home.enter(BrowseSection.Catalog)
        home.refresh(BrowseSection.Catalog)
        home.enter(BrowseSection.History)
        home.refresh(BrowseSection.History)
        home.enter(BrowseSection.Schedule)
        home.refresh(BrowseSection.Schedule)
        home.enter(BrowseSection.Downloads)
        home.refresh(BrowseSection.History, offline = true)
        assertEquals(listOf(
            "Enter", "Refresh", "history:false", "history:true", "schedule:false", "schedule:true",
            "downloads:false:true", "offline", "downloads:true:false",
        ), events)
    }

    @Test
    fun duplicateEntryAndScrollEventsShareOneRequestAndAnEmptySearchCanBeRevisited() = runBlocking {
        var visible = current
        val viewer = ContentContext(42, 3)
        val query = BrowseCriteria("свет")
        val offsets = mutableListOf<Int>()
        val loader = ClientCatalogLoader(
            scope = this,
            current = { ClientCatalogView(viewer, query, visible) },
            fetch = {
                offsets += it.offset
                RepositoryContent(emptyList<Anime>())
            },
            pending = { _, page -> visible = page },
            publish = { _, result, _ -> visible = result.page; true },
            viewport = { "search" },
            restore = { search, mounted ->
                assertTrue(search)
                assertEquals("search", mounted.viewport)
                visible = AnimePageState(LoadState.Ready(mounted.page.animes), mounted.page.paging)
            },
        )
        val job = requireNotNull(loader.load(CatalogLoad.More))
        assertNull(loader.load(CatalogLoad.More))
        assertNull(loader.load(CatalogLoad.Enter))
        job.join()
        assertEquals(listOf(40), offsets)
        assertEquals("search", loader.cache.find(query, viewer)?.viewport)
        requireNotNull(loader.load(CatalogLoad.Refresh)).join()
        assertEquals(emptyList(), visible.items.readyListOrEmpty())
        assertNull(loader.load(CatalogLoad.Enter))
        visible = AnimePageState(LoadState.Loading, PagingUiState())
        assertNull(loader.load(CatalogLoad.Enter))
        assertEquals(LoadState.Ready(emptyList()), visible.items)
        assertFalse(visible.paging.canLoadMore)
        assertNull(loader.load(CatalogLoad.More))
        assertEquals(listOf(40, 0), offsets)
    }

    @Test
    fun returningToFailedPagesRequiresExplicitRetryAndRetainsTheOriginalOperation() = runBlocking {
        for (query in listOf("", "query")) for (action in listOf(CatalogLoad.Refresh, CatalogLoad.More)) {
            val viewer = ContentContext(42, 3)
            val criteria = BrowseCriteria(query)
            val offsets = mutableListOf<Int>()
            var visible = current
            val loader = ClientCatalogLoader(
                scope = this,
                current = { ClientCatalogView(viewer, criteria, visible) },
                fetch = {
                    offsets += it.offset
                    if (offsets.size == 1) error("failed")
                    RepositoryContent(listOf(second))
                },
                pending = { _, page -> visible = page },
                publish = { _, update, _ -> visible = update.page; true },
                viewport = { "original" },
                restore = { _, mounted ->
                    assertEquals("original", mounted.viewport)
                    visible = AnimePageState(LoadState.Ready(mounted.page.animes), mounted.page.paging)
                },
            )
            requireNotNull(loader.load(action)).join()
            val failed = visible
            assertEquals("failed", failed.error)
            assertSame(current.items, failed.items)
            visible = AnimePageState(LoadState.Loading, PagingUiState())
            assertNull(loader.load(CatalogLoad.Enter))
            assertEquals(failed, visible)
            assertNull(loader.load(CatalogLoad.More))
            assertNull(loader.load(CatalogLoad.Enter))
            val retry = requireNotNull(loader.retry())
            assertNull(loader.retry())
            retry.join()
            val refresh = action == CatalogLoad.Refresh
            assertEquals(if (refresh) listOf(0, 0) else listOf(40, 40), offsets)
            assertEquals(if (refresh) listOf(second) else listOf(first, second), visible.items.readyListOrEmpty())
            assertNull(visible.error)
            assertNull(loader.retry())
        }
    }

    @Test
    fun markWritesCancelOldReadsImmediatelyAndReplayRefreshesOnlyTheActiveSlotOnce() = runBlocking {
        for (query in listOf("", "query")) {
            val viewer = ContentContext(42, 3)
            val criteria = BrowseCriteria(query, BrowseFilters(excludedUserMarks = setOf("2")))
            val release = CompletableDeferred<Unit>()
            val offsets = mutableListOf<Int>()
            val savedSearch = current.copy(paging = current.paging.copy(savedTitles = true))
            var view = ClientCatalogView(viewer, criteria, current, savedSearch)
            fun display(search: Boolean, page: AnimePageState) {
                view = if (search) view.copy(search = page) else view.copy(catalog = page)
            }
            val loader = ClientCatalogLoader(
                scope = this,
                current = { view },
                fetch = {
                    offsets += it.offset
                    if (it.offset != 0) {
                        withContext(NonCancellable) { release.await() }
                        RepositoryContent(listOf(first))
                    } else RepositoryContent(listOf(second))
                },
                pending = ::display,
                publish = { search, update, _ -> display(search, update.page); true },
                viewport = { Unit },
                restore = { _, _ -> error("The invalidated list must not be restored") },
                resetPages = { catalog, search -> view = view.copy(catalog = catalog, search = search) },
            )
            val stale = requireNotNull(loader.load(CatalogLoad.More))
            yield()
            try {
                view = view.copy(replaying = true)
                repeat(2) {
                    assertNull(loader.invalidateMarks())
                    assertNull(loader.invalidateAccountContent())
                    assertNull(loader.load(CatalogLoad.Enter))
                    assertNull(loader.load(CatalogLoad.More))
                }
                assertTrue(stale.isCancelled)
                assertSame(current.items, view.page.items)
                assertFalse(view.page.paging.canLoadMore)
                assertEquals(view.searching, view.page.paging.savedTitles)
                assertEquals(LoadState.Loading, (if (view.searching) view.catalog else view.search)?.items)
                view = view.copy(replaying = false)
                withTimeout(3_000) { requireNotNull(loader.finishAccountReplay()).join() }
                assertNull(loader.finishAccountReplay())
            } finally {
                release.complete(Unit)
            }
            stale.join()
            assertEquals(listOf(40, 0), offsets)
            assertEquals(listOf(second), view.page.items.readyListOrEmpty())
            assertEquals(listOf(second), loader.cache.find(criteria, viewer)?.page?.animes)
        }
    }

    @Test
    fun marksLeaveUnfilteredReadsAloneAndReplayCannotRefreshADifferentViewer() = runBlocking {
        val viewer = ContentContext(42, 3)
        val criteria = BrowseCriteria()
        var view = ClientCatalogView(viewer, criteria, current)
        var calls = 0
        val loader = ClientCatalogLoader(
            scope = this,
            current = { view },
            fetch = { calls++; RepositoryContent(listOf(second)) },
            pending = { _, page -> view = view.copy(catalog = page) },
            publish = { _, result, _ -> view = view.copy(catalog = result.page); true },
            viewport = { Unit },
            restore = { _, _ -> error("Unexpected restore") },
            resetPages = { catalog, _ -> view = view.copy(catalog = catalog) },
        )
        val active = requireNotNull(loader.load(CatalogLoad.More))
        assertNull(loader.invalidateMarks())
        active.join()
        assertEquals(listOf(first, second), loader.cache.find(criteria, viewer)?.page?.animes)
        view = view.copy(replaying = true)
        assertNull(loader.invalidateAccountContent())
        assertNull(loader.cache.find(criteria, viewer))
        view = view.copy(context = viewer.copy(sessionRevision = 4), replaying = false)
        assertNull(loader.finishAccountReplay())
        assertEquals(1, calls)
    }

    @Test
    fun replacementDoesNotWaitForStaleTransportAndOnlyLatestVisitCanPublish() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var count = 0
        val published = mutableListOf<Anime>()
        val viewer = ContentContext(42, 3)
        val criteria = BrowseCriteria()
        val loader = ClientCatalogLoader(
            scope = this,
            current = { ClientCatalogView(viewer, criteria, current) },
            fetch = {
                val stalled = ++count == 1
                if (stalled) withContext(NonCancellable) { release.await() }
                RepositoryContent(listOf(if (stalled) first else second))
            },
            pending = { _, _ -> },
            publish = { _, result, _ -> published += result.page.items.readyListOrEmpty(); true },
            viewport = { Unit },
            restore = { _, _ -> error("A refresh must not restore a saved page") },
        )
        val stale = requireNotNull(loader.load(CatalogLoad.Enter))
        yield()
        try {
            withTimeout(3000) { requireNotNull(loader.load(CatalogLoad.Refresh)).join() }
        } finally {
            release.complete(Unit)
        }
        stale.join()
        assertEquals(listOf(second), published)
        assertEquals(published, loader.cache.find(criteria, viewer)?.page?.animes)
        loader.clear()
        assertNull(loader.cache.find(criteria, viewer))
    }
}
