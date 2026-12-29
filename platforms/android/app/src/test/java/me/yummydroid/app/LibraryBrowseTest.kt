package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.OfflineFilterField
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserAnimeListMark
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryBrowseTest {
    private val favorites = BrowseFilters(userMarks = setOf("4"))

    @Test
    fun sectionsOnlyQueryTheirOwnAccountMarks() {
        assertEquals(BrowseFilters(userMarks = setOf("0", "1", "2", "3", "4", "5")), LibrarySection.All.filters)
        assertEquals(favorites, LibrarySection.Favorites.filters)
        UserAnimeListMark.entries.forEach { mark ->
            val section = LibrarySection.entries.single { it.mark == mark }
            assertEquals(BrowseFilters(userMarks = setOf(mark.id.toString())), section.filters)
        }
        assertEquals(7, LibrarySection.lists.size)
        assertTrue(LibrarySection.lists.all { it.filters?.dependsOnUserMarks == true })
        assertNull(LibrarySection.OfflineHistory.filters)
    }

    @Test
    fun restorationFollowsRawOffsetsUntilTheSavedCardExists() = runBlocking {
        val offsets = mutableListOf<Int>()
        val page = LibraryPage().loadNext(
            filters = favorites,
            loadPage = { filters, offset, limit ->
                assertEquals(favorites, filters)
                assertTrue(limit > 0)
                offsets += offset
                when (offset) {
                    0 -> results(1, 2, next = 30)
                    30 -> results(2, 1, next = 60)
                    60 -> results(2, 3, next = 90)
                    else -> error("Unnecessary request")
                }
            },
            offlineMessage = "offline",
            restoreThrough = 2,
        )
        assertEquals(listOf(0, 30, 60), offsets)
        assertEquals(listOf(1L, 2L, 3L), page.items.readyListOrEmpty().map(Anime::id))
        assertEquals(PagingUiState(nextOffset = 90), page.paging)
    }

    @Test
    fun failedAppendRetainsRowsAndRetriesTheOriginalOffset() = runBlocking {
        val first = LibraryPage().loadNext(favorites, { _, _, _ -> results(7, next = 45) }, "offline")
        val failed = first.loadNext(favorites, { _, _, _ -> error("temporary") }, "offline")
        assertEquals(first.items, failed.items)
        assertEquals("temporary", failed.paging.error)
        val retry = failed.loadNext(favorites, { _, offset, _ ->
            assertEquals(45, offset)
            results(7, 8, next = 47, more = false)
        }, "offline")
        assertEquals(listOf(7L, 8L), retry.items.readyListOrEmpty().map(Anime::id))
        assertFalse(retry.paging.canLoadMore)
        assertNull(retry.paging.error)
    }

    @Test
    fun repeatedPageOrStaleCursorStopsPagination() = runBlocking {
        var calls = 0
        val repeated = LibraryPage().loadNext(favorites, { _, offset, _ ->
            assertTrue(++calls <= 3)
            results(1, next = offset + 10)
        }, "offline", restoreThrough = 500)
        assertFalse(repeated.paging.canLoadMore)
        assertEquals(listOf(1L), repeated.items.readyListOrEmpty().map(Anime::id))

        var reorderedCalls = 0
        val reordered = LibraryPage().loadNext(favorites, { _, offset, _ ->
            assertTrue(++reorderedCalls <= 3)
            if (reorderedCalls % 2 == 1) results(1, 2, next = offset + 2)
            else results(2, 1, next = offset + 2)
        }, "offline", restoreThrough = 500)
        assertTrue(reordered.truncated)
        assertEquals(3, reorderedCalls)

        val stale = LibraryPage().loadNext(favorites, { _, _, _ -> results(1, next = 0) }, "offline")
        assertFalse(stale.paging.canLoadMore)
    }

    @Test
    fun offlineCatalogResultsNeverReplacePersonalLists() = runBlocking {
        val unrelated = results(10, next = 1)
        for (fallback in listOf(
            unrelated.copy(offlineFallback = true),
            unrelated.copy(unsupportedOfflineFilters = setOf(OfflineFilterField.UserMarks)),
        )) {
            val page = LibraryPage().loadNext(favorites, { _, _, _ -> fallback }, "offline")
            assertEquals(LoadState.Error("offline"), page.items)
        }
    }

    @Test
    fun leavingASectionPropagatesCancellation() = runBlocking {
        assertFailsWith<CancellationException> {
            LibraryPage().loadNext(favorites, { _, _, _ -> throw CancellationException() }, "offline")
        }
        Unit
    }

    private fun results(vararg ids: Long, next: Int, more: Boolean = true) =
        RepositoryContent(ids.map(::watchHistoryAnime), page = AnimePageCursor(next, more))
}
