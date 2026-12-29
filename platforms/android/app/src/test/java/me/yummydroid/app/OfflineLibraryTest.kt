package me.yummydroid.app

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.OfflineFilterField
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfflineLibraryTest {
    private val viewer = YummyDroidUiState(
        auth = AuthUiState(profile = UserProfile(71, "Viewer", "")),
        forcedOfflineMode = true,
    )
    private val online = viewer.contentContext().copy(offline = false)
    private val section = LibrarySection.Watching
    private val filters = checkNotNull(section.filters)

    @Test
    fun onlySuccessfulVisitsAreCachedPerViewerLanguageAndSection() = withCache { cache ->
        val first = LibraryPage(LoadState.Ready(listOf(watchHistoryAnime(1).copy(userRating = 7))))
        cache.save(online, section, filters, first, emptyMap())
        val saved = checkNotNull(cache.read(viewer.contentContext(), section))
        assertEquals(listOf(watchHistoryAnime(1)), saved.cards)
        assertFalse(saved.complete)
        assertNull(cache.read(online.copy(profileId = 72), section))
        assertNull(cache.read(online.copy(profileId = null), section))
        val otherLanguage = ContentLanguage.entries.first { it != online.language }
        assertNull(cache.read(online.copy(language = otherLanguage), section))
        assertNull(cache.read(online, LibrarySection.Favorites))

        val other = LibraryPage(LoadState.Ready(listOf(watchHistoryAnime(9))))
        cache.save(online, section, filters.copy(offlineOnly = true), other, emptyMap())
        cache.save(online, section, checkNotNull(LibrarySection.All.filters), other, emptyMap())
        cache.save(viewer.contentContext(), section, filters, other, emptyMap())
        cache.save(online, section, filters, other.copy(paging = PagingUiState(error = "offline")), emptyMap())
        assertEquals(saved, cache.read(online, section))

        cache.save(online, section, filters, other, emptyMap())
        val refreshed = checkNotNull(cache.read(online, section))
        assertEquals(listOf(9L, 1L), refreshed.cards.map(Anime::id))
        assertFalse(refreshed.complete)

        val cleared = LibraryPage(LoadState.Ready(emptyList()), PagingUiState(canLoadMore = false))
        cache.save(online, section, filters, cleared, emptyMap())
        assertTrue(checkNotNull(cache.read(online, section)).complete)
        assertTrue(checkNotNull(cache.read(online, section)).cards.isEmpty())
    }

    @Test
    fun dnsLossWithoutDownloadsUsesSavedRowsButServerErrorsRemainRetryable() = withCache { cache ->
        val first = LibraryPage(LoadState.Ready(listOf(watchHistoryAnime(8))))
        cache.save(online, section, filters, first, emptyMap())
        val failure = runBlocking {
            LibraryPage().loadNext(filters, { _, _, _ ->
                throw java.io.IOException("network", java.net.UnknownHostException("offline"))
            }, "offline")
        }
        assertTrue(failure.offlineFallback)
        cache.save(online, section, filters, failure, emptyMap())
        val saved = cache.read(online, section)
        assertEquals(listOf(8L), viewer.offlineLibrary(section, filters, saved, emptyList()).ids)
        val server = runBlocking {
            LibraryPage().loadNext(filters, { _, _, _ -> throw java.io.IOException("server") }, "offline")
        }
        assertFalse(server.offlineFallback)
        assertTrue(server.items is LoadState.Error)
    }

    @Test
    fun queuedMembershipChangesRespectTheSelectedOrderEvenWhenTheSavedSortMatches() {
        val byId = filters.copy(sort = AnimeSort.Id, sortForward = true)
        val saved = snapshot(1, 3).copy(sort = AnimeSort.Id, forward = true)
        val state = viewer.copy(
            accountEdits = AccountEditState(listOf(OfflineAccountAction.ListMark(2, UserAnimeListMark.Watching))),
            featured = LoadState.Ready(listOf(watchHistoryAnime(2))),
        )
        assertEquals(listOf(1L, 2L, 3L), state.offlineLibrary(section, byId, saved, emptyList()).ids)
        assertEquals(listOf(3L, 2L, 1L), state.offlineLibrary(
            section, byId.copy(sortForward = false), saved, emptyList(),
        ).ids)
    }

    @Test
    fun rejectedCatalogFallbackOnAppendKeepsTheLastConfirmedPage() = withCache { cache ->
        val first = LibraryPage(LoadState.Ready(listOf(watchHistoryAnime(2))))
        cache.save(online, section, filters, first, emptyMap())
        val response = RepositoryContent(listOf(watchHistoryAnime(99)))
        for (fallback in listOf(
            response.copy(offlineFallback = true),
            response.copy(unsupportedOfflineFilters = setOf(OfflineFilterField.UserMarks)),
        )) {
            val page = runBlocking { first.loadNext(filters, { _, _, _ -> fallback }, "offline") }
            assertTrue(page.offlineFallback)
            cache.save(online, section, filters, page, emptyMap())
            val saved = cache.read(online, section)
            assertEquals(listOf(2L), viewer.offlineLibrary(section, filters, saved, emptyList()).ids)
        }
    }

    @Test
    fun stalledServerCursorCannotTurnAPartialListIntoACompleteSnapshot() = withCache { cache ->
        val stalled = runBlocking {
            LibraryPage().loadNext(filters, { _, _, _ ->
                RepositoryContent(listOf(watchHistoryAnime(4)), page = AnimePageCursor(0, true))
            }, "offline")
        }
        assertFalse(stalled.paging.canLoadMore)
        cache.save(online, section, filters, stalled, emptyMap())
        assertFalse(checkNotNull(cache.read(online, section)).complete)
    }

    @Test
    fun completeMarksRemoveOldEntriesAndDownloadsSupplyOnlyConfirmedMetadata() {
        val downloads = LoadState.Ready(listOf(download(1), download(2), download(99)))
        val state = viewer.copy(offlineEntries = downloads, cardAnimeMarksComplete = true)
        assertTrue(state.offlineLibrary(section, filters, snapshot(1), emptyList()).items.isEmpty())
        val saved = state.copy(cardAnimeMarks = mapOf(
            2L to UserAnimeMark(UserAnimeListMark.Watching),
            3L to UserAnimeMark(UserAnimeListMark.Watching),
        )).offlineLibrary(section, filters, snapshot(1), emptyList()) { missing ->
            assertEquals(setOf(3L), missing)
            mapOf(99L to watchHistoryAnime(99))
        }
        assertEquals(listOf(2L), saved.ids)
        assertNull(saved.items.single().userRating)
        assertTrue(saved.partial)
        assertTrue(viewer.copy(offlineEntries = downloads).offlineLibrary(
            LibrarySection.All, LibrarySection.All.filters, null, emptyList(),
        ).items.isEmpty())
    }

    @Test
    fun pendingEditsChangeMembershipWithoutLosingAnUneditedDimension() {
        val pending = listOf(
            OfflineAccountAction.Favorite(1, true),
            OfflineAccountAction.ListMark(2, UserAnimeListMark.Planned),
            OfflineAccountAction.ListMark(3, null),
            OfflineAccountAction.Rating(4, 9),
        )
        val state = viewer.copy(
            accountEdits = AccountEditState(pending, loading = false),
            // Same shape as the UI's already overlaid marks when a bulk snapshot is unavailable.
            cardAnimeMarks = mapOf(1L to UserAnimeMark(isFavorite = true), 2L to UserAnimeMark(UserAnimeListMark.Planned)),
            featured = LoadState.Ready((1L..4L).map(::watchHistoryAnime)),
        )
        val watching = state.offlineLibrary(section, filters, snapshot(1, 2, 3), emptyList())
        assertEquals(listOf(1L), watching.ids)
        assertEquals(UserAnimeMark(UserAnimeListMark.Watching, true), watching.marks[1L])
        val planned = LibrarySection.Planned
        assertEquals(listOf(2L), state.offlineLibrary(planned, planned.filters, null, emptyList()).ids)
        val favorites = LibrarySection.Favorites
        assertEquals(listOf(1L), state.offlineLibrary(favorites, favorites.filters, null, emptyList()).ids)
        val all = LibrarySection.All
        assertEquals(listOf(1L, 2L), state.offlineLibrary(all, all.filters, null, emptyList()).ids)
    }

    @Test
    fun offlineHistoryUsesProfileProgressAndUnfinishedFilterHonorsQueuedCompletion() {
        val recent = watchHistoryProgress(2, 22, updatedAtMs = 100)
        val state = viewer.copy(
            historyAnime = LoadState.Ready(listOf(watchHistoryAnime(2))),
            historyProgress = mapOf(2L to recent),
            accountEdits = AccountEditState(listOf(OfflineAccountAction.ListMark(2, UserAnimeListMark.Watched))),
            offlineEntries = LoadState.Ready(listOf(download(99))),
        )
        val stored = listOf(watchHistoryProgress(1, 11, updatedAtMs = 20), recent.copy(updatedAtMs = 5))
        val history = state.offlineLibrary(LibrarySection.OfflineHistory, null, null, stored)
        assertEquals(listOf(2L, 1L), history.ids)
        assertEquals(recent, history.progress[2L])
        val unfinished = history.items.unfinishedHistory(history.progress, history.marks, state.settings.watchedPolicy)
        assertEquals(listOf(1L), unfinished.map(Anime::id))
        val reset = state.offlineLibrary(LibrarySection.OfflineHistory, null, null, stored.take(1), resetIds = setOf(2L))
        assertEquals(listOf(1L), reset.ids)
        assertNull(reset.progress[2L])
    }

    @Test
    fun staleIdentityIsRejectedAndOfflineSortingDoesNotDiscardRows() {
        val saved = snapshot(1, 3, 2)
        val foreign = saved.copy(profileId = 72)
        assertTrue(viewer.offlineLibrary(section, filters, foreign, emptyList()).items.isEmpty())
        val reversed = filters.copy(sortForward = !filters.effectiveSortForward)
        assertEquals(listOf(2L, 3L, 1L), viewer.offlineLibrary(section, reversed, saved, emptyList()).ids)
        val byTitle = filters.copy(sort = AnimeSort.Title, sortForward = true)
        assertEquals(listOf(1L, 2L, 3L), viewer.offlineLibrary(section, byTitle, saved, emptyList()).ids)
    }

    private val OfflineLibraryPage.ids get() = items.map(Anime::id)

    private fun snapshot(vararg ids: Long) = LibrarySnapshot(
        profileId = 71, language = online.language, section = section.name,
        cards = ids.map(::watchHistoryAnime), marks = emptyMap(), complete = true,
        sort = filters.sort, forward = filters.effectiveSortForward,
    )

    private fun withCache(test: (LibrarySectionCache) -> Unit) {
        val directory = Files.createTempDirectory("library-test").toFile()
        try {
            test(LibrarySectionCache(directory))
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun download(id: Long): OfflineAnimeEntry {
        val details = AnimeDetails(
            id = id, title = "Anime $id", otherTitles = emptyList(), description = "", posterUrl = "",
            backdropUrl = null, year = null, rating = null, views = 0, status = "", type = "", minAge = "",
            genreTags = emptyList(), genres = emptyList(), episodeSummary = "", episodeAired = 0, episodeCount = 0,
            nextEpisodeText = "", durationSeconds = 0, ratingDetails = RatingDetails(), studios = emptyList(),
            creators = emptyList(), original = "", commentsCount = 0, listsCount = 0, translations = emptyList(),
            relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = emptyList(),
        )
        return OfflineAnimeEntry(watchHistoryAnime(id).copy(userRating = 8), details, emptyList(), 1)
    }
}
