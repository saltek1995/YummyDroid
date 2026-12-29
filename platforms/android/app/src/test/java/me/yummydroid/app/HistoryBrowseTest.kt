package me.yummydroid.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HistoryBrowseTest {
    @Test
    fun unfinishedFilterUsesHistoryOrderAndTheSameFinaleRuleAsTheResumeCard() {
        val titles = (1L..7L).map { watchHistoryAnime(it).copy(status = "released", episodeCount = 12) }
        val state = YummyDroidUiState(
            historyAnime = LoadState.Ready(titles),
            historyProgress = mapOf(
                1L to watchHistoryProgress(1, 1, positionMs = 0, updatedAtMs = 7),
                2L to watchHistoryProgress(2, 2, positionMs = 2000, updatedAtMs = 6),
                3L to watchHistoryProgress(3, 3, episode = "12", positionMs = 1999, updatedAtMs = 5),
                4L to watchHistoryProgress(4, 4, episode = "11", positionMs = 1999, updatedAtMs = 4),
                5L to watchHistoryProgress(5, 5, updatedAtMs = 3),
                6L to watchHistoryProgress(6, 6, durationMs = 0, updatedAtMs = 2),
            ),
            cardAnimeMarks = mapOf(5L to UserAnimeMark(UserAnimeListMark.Watched)),
        )
        assertSame(state.historyAnime, state.visibleHistoryAnime)
        assertEquals(listOf(4L, 6L), state.unfinishedIds())
        val failure = LoadState.Error("unavailable")
        val failed = state.copy(historyAnime = failure, historyFilters = BrowseFilters(unfinishedOnly = true))
        assertSame(failure, failed.visibleHistoryAnime)
    }

    @Test
    fun localPlaybackChangesUnfinishedResultsImmediatelyWithoutRefreshingHistory() {
        val saved = watchHistoryProgress(1, 10, updatedAtMs = 1)
        val other = watchHistoryProgress(2, 20, updatedAtMs = 2)
        val state = YummyDroidUiState(
            route = AppRoute.Details(2),
            playbackProgress = other,
            playbackHistory = listOf(other),
            historyAnime = LoadState.Ready(listOf(watchHistoryAnime(2))),
            historyProgress = mapOf(2L to other),
        )
        val started = state.withLocalPlaybackProgress(saved, watchHistoryAnime(1))
        assertEquals(saved, started.historyProgress[1L])
        assertEquals(listOf(1L, 2L), started.unfinishedIds())
        val finished = started.withLocalPlaybackProgress(saved.copy(positionMs = saved.durationMs), null)
        assertEquals(listOf(2L), finished.unfinishedIds())
        assertEquals(listOf(1L, 2L), finished.historyAnime.readyListOrEmpty().map(Anime::id))

        assertEquals(state, finished.withoutLocalPlaybackProgress(1))
        val cleared = started.withoutLocalPlaybackProgress(2)
        assertEquals(listOf(1L), cleared.unfinishedIds())
        assertEquals(mapOf(1L to saved), cleared.historyProgress)
        assertNull(cleared.playbackProgress)
        assertTrue(cleared.playbackHistory.isEmpty())
    }

    private fun YummyDroidUiState.unfinishedIds() =
        copy(historyFilters = BrowseFilters(unfinishedOnly = true)).visibleHistoryAnime.readyIds()

    @Test
    fun unfinishedFilterUsesCurrentProgressAndMarksWithoutRequestingMetadataAgain() = runBlocking {
        val titles = listOf(watchHistoryAnime(1), watchHistoryAnime(2))
        val first = watchHistoryProgress(1, 1, updatedAtMs = 2)
        val second = watchHistoryProgress(2, 2, updatedAtMs = 1)
        val state = MutableStateFlow(YummyDroidUiState(
            historyAnime = LoadState.Ready(titles),
            historyProgress = mapOf(1L to first, 2L to second),
            historyFilters = BrowseFilters(unfinishedOnly = true),
        ))
        var calls = 0
        val observer = observe(state) { _, _, filters ->
            assertEquals(BrowseFilters(), filters)
            calls++
            titles
        }
        yield()
        assertEquals(0, calls)
        assertEquals(1, state.value.historyFilters.activeCount)
        assertEquals(listOf(1L, 2L), state.value.visibleHistoryAnime.readyIds())
        state.update { it.copy(historySearchQuery = "anime") }
        awaitHistoryResult(state)
        state.update { it.copy(cardAnimeMarks = mapOf(1L to UserAnimeMark(UserAnimeListMark.Watched))) }
        assertEquals(listOf(2L), state.value.visibleHistoryAnime.readyIds())
        state.update { it.copy(historyProgress = mapOf(2L to second.copy(positionMs = second.durationMs))) }
        assertEquals(emptyList(), state.value.visibleHistoryAnime.readyIds())
        state.update { it.copy(historyFilters = BrowseFilters()) }
        assertEquals(listOf(1L, 2L), state.value.visibleHistoryAnime.readyIds())
        yield()
        assertEquals(0, calls)
        observer.cancelAndJoin()
    }

    @Test
    fun refreshKeepsFilteredCardsButNeverDeletedTitlesOrAnotherAccountsHistory() {
        val ready = LoadState.Ready(listOf(watchHistoryAnime(1), watchHistoryAnime(2)))
        val state = YummyDroidUiState(historyAnime = ready, historySearchQuery = "anime")
        val refreshing = state.copy(
            historyBrowseResult = HistoryBrowseResult(state.historyBrowseRequest(), ready),
            historyBrowseRevision = 1L,
        )
        assertEquals(listOf(1L, 2L), refreshing.visibleHistoryAnime.readyIds())
        val changed = refreshing.copy(historyAnime = LoadState.Ready(listOf(watchHistoryAnime(2))))
        assertEquals(listOf(2L), changed.visibleHistoryAnime.readyIds())
        assertIs<LoadState.Loading>(changed.copy(historySearchQuery = "other").visibleHistoryAnime)
        assertIs<LoadState.Loading>(changed.copy(auth = AuthUiState(profile = UserProfile(2L, "B", ""))).visibleHistoryAnime)
    }

    @Test
    fun filteringAndSearchingPreserveHistoryOrderUntilSortIsExplicit() = runBlocking {
        for (filters in listOf(BrowseFilters(), BrowseFilters(fromYear = 2020))) {
            val history = listOf(watchHistoryAnime(3), watchHistoryAnime(1), watchHistoryAnime(2))
            val state = MutableStateFlow(YummyDroidUiState(
                historyAnime = LoadState.Ready(history), historySearchQuery = "query", historyFilters = filters,
            ))
            val observer = observe(state) { _, _, _ -> listOf(history[2], history[0]) }
            awaitHistoryResult(state)
            assertEquals(listOf(3L, 2L), state.value.visibleHistoryAnime.readyIds())
            observer.cancelAndJoin()
        }
    }

    @Test
    fun explicitSortIncludingTopKeepsRequestedOrderAndResetRestoresChronology() = runBlocking {
        for (filters in listOf(BrowseFilters(sort = AnimeSort.Rating), BrowseFilters(sortExplicitlySelected = true))) {
            val history = listOf(watchHistoryAnime(3), watchHistoryAnime(1), watchHistoryAnime(2))
            val state = MutableStateFlow(YummyDroidUiState(historyAnime = LoadState.Ready(history), historyFilters = filters))
            val observer = observe(state) { _, _, _ -> listOf(history[2], history[0], history[1]) }
            awaitHistoryResult(state)
            assertEquals(listOf(2L, 3L, 1L), state.value.visibleHistoryAnime.readyIds())
            state.update { it.copy(historyFilters = BrowseFilters()) }
            assertEquals(listOf(3L, 1L, 2L), state.value.visibleHistoryAnime.readyIds())
            observer.cancelAndJoin()
        }
    }

    @Test
    fun defaultHistoryPreservesOrderWithoutStartingFilter() = runBlocking {
        val history = listOf(watchHistoryAnime(3), watchHistoryAnime(1), watchHistoryAnime(2))
        val state = MutableStateFlow(
            YummyDroidUiState(
                historyAnime = LoadState.Ready(history),
                searchQuery = "catalog query",
                filters = BrowseFilters(fromYear = 2020),
            ),
        )
        var calls = 0
        val observer = observe(state) { _, _, _ -> calls++; emptyList() }

        yield()

        assertEquals(listOf(3L, 1L, 2L), state.value.visibleHistoryAnime.readyIds())
        assertEquals(0, calls)
        observer.cancelAndJoin()
    }

    @Test
    fun queryAndFiltersUseOnlyHistoryInputsAndLeaveCatalogStateUntouched() = runBlocking {
        val history = listOf(watchHistoryAnime(3), watchHistoryAnime(1), watchHistoryAnime(2))
        val catalogFilters = BrowseFilters(fromYear = 2020)
        val historyFilters = BrowseFilters(fromYear = 2025)
        val catalogResults = LoadState.Ready(listOf(watchHistoryAnime(99)))
        val state = MutableStateFlow(
            YummyDroidUiState(
                historyAnime = LoadState.Ready(history),
                searchQuery = "catalog query",
                filters = catalogFilters,
                searchResults = catalogResults,
            ),
        )
        var request: Triple<Set<Long>, String, BrowseFilters>? = null
        val observer = observe(state) { ids, query, filters ->
            request = Triple(ids, query, filters)
            listOf(watchHistoryAnime(2))
        }

        state.update { it.copy(historySearchQuery = "history query", historyFilters = historyFilters) }
        awaitHistoryResult(state)

        assertEquals(Triple(setOf(3L, 1L, 2L), "history query", historyFilters), request)
        assertEquals("catalog query", state.value.searchQuery)
        assertEquals(catalogFilters, state.value.filters)
        assertEquals(catalogResults, state.value.searchResults)
        assertEquals(listOf(2L), state.value.visibleHistoryAnime.readyIds())
        observer.cancelAndJoin()
    }

    @Test
    fun staleDelayedResponseCannotPublishAfterResetAndResetReturnsOriginalHistory() = runBlocking {
        val history = listOf(watchHistoryAnime(3), watchHistoryAnime(1))
        val state = MutableStateFlow(YummyDroidUiState(historyAnime = LoadState.Ready(history)))
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<List<me.yummydroid.app.data.Anime>>()
        val observer = observe(state) { _, _, _ ->
            started.complete(Unit)
            withContext(NonCancellable) { response.await() }
        }

        state.update { it.copy(historySearchQuery = "old") }
        started.await()
        assertIs<LoadState.Loading>(state.value.visibleHistoryAnime)
        state.update { it.copy(historySearchQuery = "") }
        response.complete(listOf(watchHistoryAnime(9)))
        yield()

        assertNull(state.value.historyBrowseResult)
        assertEquals(listOf(3L, 1L), state.value.visibleHistoryAnime.readyIds())
        observer.cancelAndJoin()
    }

    @Test
    fun accountContextChangeCannotShowOldFilteredResult() = runBlocking {
        val state = MutableStateFlow(
            YummyDroidUiState(
                historyAnime = LoadState.Ready(listOf(watchHistoryAnime(1))),
                auth = AuthUiState(profile = UserProfile(1L, "First", "")),
            ),
        )
        val started = CompletableDeferred<Unit>()
        val firstResponse = CompletableDeferred<List<me.yummydroid.app.data.Anime>>()
        val secondResponse = CompletableDeferred<List<me.yummydroid.app.data.Anime>>()
        var calls = 0
        val observer = observe(state) { _, _, _ ->
            if (++calls == 1) {
                started.complete(Unit)
                withContext(NonCancellable) { firstResponse.await() }
            } else {
                secondResponse.await()
            }
        }

        state.update { it.copy(historySearchQuery = "query") }
        started.await()
        state.update { it.copy(auth = AuthUiState(profile = UserProfile(2L, "Second", ""))) }
        firstResponse.complete(listOf(watchHistoryAnime(9)))
        yield()

        assertNull(state.value.historyBrowseResult)
        assertIs<LoadState.Loading>(state.value.visibleHistoryAnime)
        observer.cancelAndJoin()
    }

    private fun CoroutineScope.observe(
        state: MutableStateFlow<YummyDroidUiState>,
        filter: suspend (Set<Long>, String, BrowseFilters) -> List<me.yummydroid.app.data.Anime>,
    ) = launch {
        observeHistoryBrowse(state, { transform -> state.update(transform) }, filter)
    }

    private suspend fun awaitHistoryResult(state: MutableStateFlow<YummyDroidUiState>) {
        withTimeout(2_000) { state.first { it.historyBrowseResult != null } }
    }

    private fun LoadState<List<me.yummydroid.app.data.Anime>>.readyIds(): List<Long> {
        return (this as LoadState.Ready).data.map { it.id }
    }
}
