package me.yummydroid.app.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.CatalogLoad
import me.yummydroid.app.ContentContext
import me.yummydroid.app.LibraryGridPosition
import me.yummydroid.app.LibraryPage
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.LoadState
import me.yummydroid.app.OfflineLibraryPage
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.readyListOrEmpty
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryVisitTest {
    private val viewer = ContentContext(42, 3)
    private val first = LibraryPage(LoadState.Ready(listOf(anime(1))), PagingUiState(nextOffset = 45))
    private val offsets = mutableListOf<Int>()
    private val writes = mutableListOf<LibraryPage>()

    @Test
    fun offlineRefreshUsesOnlyTheSavedIndexEvenAfterATransportReconnects() = runBlocking {
        val visit = LibraryVisit(
            viewer.copy(offline = true), LibrarySelection(), LibraryGridViewport(LibraryGridPosition()),
            LibraryTabPages(), emptyList(), first,
        )
        val saved = OfflineLibraryPage(listOf(anime(7)), emptyMap())
        visit.request(CatalogLoad.Refresh, offline = { saved }) { error("must wait for site verification") }
        assertSame(saved, visit.saved)
        assertEquals(saved.items, visit.page.items.readyListOrEmpty())
        assertFalse(visit.busy)
        assertTrue(offsets.isEmpty())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun savingPublishesTheResultAndBlocksPrefetchEvenWhenCancelled() = runBlocking {
        val visit = visit()
        val writing = CompletableDeferred<Unit>()
        val load = launch {
            visit.request(CatalogLoad.Enter, save = {
                writing.complete(Unit)
                CompletableDeferred<Unit>().await()
            }) { RepositoryContent(listOf(anime(1)), page = AnimePageCursor(45, true)) }
        }
        writing.await()
        assertEquals(first, visit.page)
        assertTrue(visit.saving)
        assertFalse(visit.paging().isLoadingMore)
        assertFalse(visit.paging().canLoadMore)
        visit.request(CatalogLoad.More) { error("queued a duplicate prefetch") }
        load.cancelAndJoin()
        assertFalse(visit.busy)
        visit.request(CatalogLoad.More) { RepositoryContent(listOf(anime(2))) }
        assertEquals(listOf(0, 45), offsets)
        assertEquals(listOf(1L, 2L), visit.page.items.readyListOrEmpty().map(Anime::id))
    }

    @Test
    fun failedRefreshKeepsMountedRowsAndRetriesFromZeroIncludingAnEmptySuccess() = runBlocking {
        val visit = visit(first)
        visit.request(CatalogLoad.Refresh) { error("failed") }
        assertSame(first, visit.page)
        assertEquals("failed", visit.error)
        assertFalse(visit.retryAppend)
        assertFalse(visit.paging().canLoadMore)
        assertTrue(writes.isEmpty())
        visit.request(CatalogLoad.Refresh, save = {
            assertTrue(visit.page.items is LoadState.Ready)
            assertTrue(visit.page.items.readyListOrEmpty().isEmpty())
            assertFalse(visit.paging().isLoadingMore)
        }) { RepositoryContent(emptyList()) }
        assertNull(visit.error)
        assertEquals(listOf(0, 0), offsets)
    }

    @Test
    fun failedAppendRetainsTheServerOffsetForRetry() = runBlocking {
        val visit = visit(first)
        visit.request(CatalogLoad.More) { error("append failed") }
        assertTrue(visit.retryAppend)
        assertEquals("append failed", visit.paging().error)
        assertTrue(writes.isEmpty())
        visit.request(CatalogLoad.More) { RepositoryContent(listOf(anime(1), anime(2))) }
        assertEquals(listOf(45, 45), offsets)
        assertEquals(listOf(1L, 2L), writes.single().items.readyListOrEmpty().map(Anime::id))
    }

    @Test
    fun lateResponseCannotPublishAnIndexOrPopulateACacheAfterChangingTabs() = runBlocking {
        val pages = LibraryTabPages(context = viewer) { _, _ -> { error("stale index") } }
        val visit = visit(pages = pages)
        var current = true
        visit.request(CatalogLoad.Enter, isCurrent = { current }) {
            current = false
            RepositoryContent(listOf(anime(1)), libraryMarks = mapOf(1L to UserAnimeMark(isFavorite = true)))
        }
        assertNull(pages[LibrarySection.All])
        assertEquals(LibraryPage(), visit.page)
        assertFalse(visit.busy)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun lateOfflineReadCannotReplaceANewerServerResultOnTheSameGrid() = runBlocking {
        val visit = visit()
        val local = OfflineLibraryPage(listOf(anime(8)), emptyMap())
        visit.project { local }
        val release = CompletableDeferred<Unit>()
        val projection = launch(start = CoroutineStart.UNDISPATCHED) {
            assertFalse(visit.project { release.await(); local })
        }
        visit.request(CatalogLoad.Refresh) { RepositoryContent(listOf(anime(2))) }
        release.complete(Unit)
        projection.join()
        assertNull(visit.saved)
        assertEquals(listOf(anime(2)), visit.page.items.readyListOrEmpty())
        assertEquals(visit.page, visit.pages[LibrarySection.All])
    }

    @Test
    fun fallbackClearsOnlineCursorAndOnlyMembershipEditsRequestReprojectionOrRefresh() = runBlocking {
        val visit = visit(first)
        visit.pages.store(LibrarySection.All, first)
        val local = OfflineLibraryPage(listOf(anime(8)), emptyMap())
        visit.request(CatalogLoad.More, offline = { local }) {
            RepositoryContent(listOf(anime(99)), offlineFallback = true)
        }
        assertSame(local, visit.saved)
        assertTrue(visit.page.offlineFallback)
        assertFalse(visit.paging().canLoadMore)
        assertNull(visit.pages[LibrarySection.All])
        assertTrue(writes.isEmpty())
        val rating = OfflineAccountAction.Rating(8, 5)
        assertEquals(LibraryVisit.EditChange.None, visit.editsChanged(listOf(rating)))
        val mark = OfflineAccountAction.Favorite(8, false)
        assertEquals(LibraryVisit.EditChange.Project, visit.editsChanged(listOf(mark, rating)))
        assertEquals(LibraryVisit.EditChange.None, visit.editsChanged(listOf(mark)))
        assertEquals(LibraryVisit.EditChange.Refresh, visit.editsChanged(listOf(rating)))
        assertEquals(LibraryVisit.EditChange.None, visit.editsChanged(emptyList()))
        visit.request(CatalogLoad.Refresh) { RepositoryContent(listOf(anime(2))) }
        assertNull(visit.saved)
        assertEquals(listOf(45, 0), offsets)
        assertEquals(listOf(anime(2)), writes.single().items.readyListOrEmpty())
    }

    private fun visit(initial: LibraryPage = LibraryPage(), pages: LibraryTabPages = LibraryTabPages()) =
        LibraryVisit(viewer, LibrarySelection(), LibraryGridViewport(LibraryGridPosition()), pages, emptyList(), initial)

    private suspend fun LibraryVisit.request(
        action: CatalogLoad,
        save: suspend (LibraryPage) -> Unit = { writes.add(it) },
        isCurrent: () -> Boolean = { true },
        offline: suspend () -> OfflineLibraryPage = { error("unexpected offline read") },
        response: () -> RepositoryContent<List<Anime>>,
    ) = load(
        action, { _, offset, _ -> offsets.add(offset); response() }, "offline", "incomplete",
        offline, { page, _ -> save(page) }, isCurrent,
    )

    private fun anime(id: Long) = Anime(
        id = id, title = "Title $id", description = "", posterUrl = "", animeUrl = "", year = null,
        rating = null, userRating = null, views = 0, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
    )
}
