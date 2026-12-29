package me.yummydroid.app.ui

import java.io.File
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.ApiHttpException
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserProfile
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopLibraryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val shelf by lazy { DesktopShelf(temporary.newFolder()) }
    private val account = UserProfile(42, "Viewer", "")
    private val requests = CopyOnWriteArrayList<Request>()

    @Test
    fun disconnectedRestartOpensSavedCardsLocallyAndRetriesFromTheSameGrid() = runBlocking<Unit> {
        var online = true
        var id = 7L
        val response: (Request) -> String = { request ->
            when (request.url.encodedPath) {
                "/users/42/lists" -> {
                    if (!online) throw UnknownHostException("test transport")
                    """[{"anime_id":$id,"user":{"list":{"is_fav":true}}}]"""
                }
                "/anime" -> """[{"anime_id":$id,"title":"Title $id"}]"""
                else -> throw AssertionError(request.url)
            }
        }
        runActions(response) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            assertEquals(7L, items.single().id)
        }
        online = false
        runActions(response) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            val original = grid
            assertEquals(7L, items.single().id)
            assertTrue(cachedLibraryMarks?.get(7L)?.isFavorite == true)
            assertFalse(offlineLibraryPartial)
            assertFalse(hasMore)
            assertTrue(error != null)
            openGridTitle(99)
            assertTrue(selected == null)
            openGridTitle(7)
            assertEquals("Title 7", details?.info?.title)
            assertTrue(details?.offlineMode == true)
            assertTrue(details?.videos?.isEmpty() == true)
            assertTrue(requests.none { it.url.encodedPath == "/anime/7" })
            back()
            assertSame(original, grid)
            assertTrue(error != null)
            online = true
            id = 8L
            retry()
            awaitLoad()
            assertEquals(8L, items.single().id)
            assertSame(original, grid)
            assertTrue(cachedLibraryMarks == null)
            assertTrue(error == null)
        }
    }

    @Test
    fun lateQueuedRemovalReprojectsTheOfflineGridWithoutFetchingAnotherPage() = runBlocking<Unit> {
        var online = true
        runActions(response = { request ->
            when (request.url.encodedPath) {
                "/users/42/lists" -> {
                    if (!online) throw UnknownHostException()
                    """[{"anime_id":7,"user":{"list":{"is_fav":true}}}]"""
                }
                "/anime" -> """[{"anime_id":7,"title":"Title 7"}]"""
                else -> throw AssertionError(request.url)
            }
        }) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            online = false
            reload()
            awaitLoad()
            val saved = checkNotNull(cachedLibraryMarks).getValue(7L)
            val edits = checkNotNull(accountEdits)
            val before = requests.size
            edits.defer(7L, saved, offline = true) { id, _ -> OfflineAccountAction.Favorite(id, false) }
            edits.awaitWrites()
            refreshPendingLibrary()
            assertTrue(items.isEmpty())
            assertEquals(before, requests.size)
            assertTrue(error != null)
        }
    }

    @Test
    fun rejectedSessionDoesNotFallBackToTheSavedPersonalList() = runBlocking<Unit> {
        var rejected = false
        val response: (Request) -> String = { request ->
            when (request.url.encodedPath) {
                "/users/42/lists" -> {
                    if (rejected) throw ApiHttpException(401, "credentials")
                    """[{"anime_id":9,"user":{"list":{"is_fav":true}}}]"""
                }
                "/anime" -> """[{"anime_id":9,"title":"Title 9"}]"""
                else -> throw AssertionError(request.url)
            }
        }
        runActions(response) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            assertEquals(9L, items.single().id)
        }
        rejected = true
        runActions(response) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            assertTrue(items.isEmpty())
            assertTrue(cachedLibraryMarks == null)
            assertTrue(error != null && error?.contains("credentials") == false)
        }
    }

    @Test
    fun signedInLibraryDeduplicatesMarkedTitlesAndKeepsFavoriteAndListMarksIndependent() = runBlocking {
        runActions(response = { request ->
            when (request.url.encodedPath) {
                "/users/42/lists" -> """[
                    {"anime_id":1,"user":{"list":{"list":{"id":0},"is_fav":true}}},
                    {"anime_id":2,"user":{"list":{"is_fav":true}}},
                    {"anime_id":3,"user":{"list":{"list":{"id":2}}}},
                    {"anime_id":1,"user":{"list":{"list":{"id":0},"is_fav":true}}}
                ]"""
                "/anime" -> """[
                    {"anime_id":1,"title":"Alpha"},{"anime_id":2,"title":"Bravo"},
                    {"anime_id":3,"title":"Charlie"}
                ]"""
                else -> throw AssertionError(request.url)
            }
        }) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            assertEquals(listOf(1L, 2L, 3L), items.map(Anime::id))
            assertEquals(UserAnimeListMark.Watching, libraryTitles.marks.getValue(1).list)
            assertTrue(libraryTitles.marks.getValue(1).isFavorite)
            assertTrue(libraryTitles.marks.getValue(2).isFavorite)

            selectLibrarySection(LibrarySection.Favorites)
            assertEquals(listOf(1L, 2L), items.map(Anime::id))
            selectLibrarySection(LibrarySection.Watching)
            assertEquals(listOf(1L), items.map(Anime::id))
            selectLibrarySection(LibrarySection.Watched)
            assertEquals(listOf(3L), items.map(Anime::id))
        }
        assertEquals(1, requests.count { it.url.encodedPath == "/users/42/lists" })
    }

    @Test
    fun largeLibraryLoadsOnePageAtATimeAndResumesFromTheServerCursor() = runBlocking {
        val offsets = mutableListOf<Int>()
        runActions(response = { request ->
            when (request.url.encodedPath) {
                "/users/42/lists" -> (1..80).joinToString(prefix = "[", postfix = "]") {
                    """{"anime_id":$it,"user":{"list":{"is_fav":true}}}"""
                }
                "/anime" -> {
                    val offset = request.url.queryParameter("offset")?.toInt() ?: 0
                    val limit = checkNotNull(request.url.queryParameter("limit")).toInt()
                    offsets.add(offset)
                    (1..80).drop(offset).take(limit).joinToString(prefix = "[", postfix = "]") {
                        """{"anime_id":$it,"title":"Title $it"}"""
                    }
                }
                else -> throw AssertionError(request.url)
            }
        }) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            assertEquals(36, items.size)
            assertTrue(hasMore)
            load()
            awaitLoad()
            load()
            awaitLoad()
            assertEquals((1L..80L).toList(), items.map(Anime::id))
            assertEquals(listOf(0, 36, 72), offsets)
            assertTrue(!hasMore)
        }
        Unit
    }

    @Test
    fun switchingSectionsRestoresTheLibraryGridWithoutAnotherRequest() = runBlocking {
        val state = runActions(response = { request ->
            when (request.url.encodedPath) {
                "/users/42/lists" -> """[{"anime_id":1,"user":{"list":{"list":{"id":0}}}}]"""
                "/anime" -> """[{"anime_id":1,"title":"One"}]"""
                else -> throw AssertionError(request.url)
            }
        }) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            val originalGrid = grid
            requests.clear()
            selectLibrarySection(LibrarySection.Watching)
            selectLibrarySection(LibrarySection.All)
            assertSame(originalGrid, grid)
            assertTrue(requests.isEmpty())
        }
        assertEquals(LibrarySection.All, state.library.section)
    }

    @Test
    fun selectedSectionUsesItsSortAndReverseOrder() = runBlocking {
        runActions(response = { request ->
            when (request.url.encodedPath) {
                "/users/42/lists" -> """[
                    {"anime_id":1,"user":{"list":{"list":{"id":1}}}},
                    {"anime_id":2,"user":{"list":{"list":{"id":1}}}},
                    {"anime_id":3,"user":{"list":{"list":{"id":0}}}}
                ]"""
                "/anime" -> """[
                    {"anime_id":1,"title":"Zulu","rating":9.0,"year":2020,"views":1},
                    {"anime_id":2,"title":"Alpha","rating":7.0,"year":2024,"views":3},
                    {"anime_id":3,"title":"Middle","rating":10.0,"year":2022,"views":2}
                ]"""
                else -> throw AssertionError(request.url)
            }
        }) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            selectLibrarySection(LibrarySection.Planned)
            configureLibrary(library.settings.copy(sort = AnimeSort.Title, reverse = false))
            assertEquals(listOf(1L, 2L), items.map(Anime::id))
            configureLibrary(library.settings.copy(sort = AnimeSort.Title, reverse = true))
            assertEquals(listOf(2L, 1L), items.map(Anime::id))
            selectLibrarySection(LibrarySection.All)
            configureLibrary(library.settings.copy(sort = AnimeSort.Rating, reverse = false))
            assertEquals(listOf(3L, 1L, 2L), items.map(Anime::id))
        }
        Unit
    }

    @Test
    fun reloadReplacesMarksAndChangingViewerOrGuestClearsThePreviousLibrary() = runBlocking {
        val other = UserProfile(7, "Other", "")
        var viewer42Load = 0
        val state = runActions(response = { request ->
            when (request.url.encodedPath) {
                "/users/42/lists" -> {
                    viewer42Load++
                    if (viewer42Load == 1) """[{"anime_id":1,"user":{"list":{"list":{"id":0}}}}]"""
                    else """[{"anime_id":2,"user":{"list":{"is_fav":true}}}]"""
                }
                "/users/7/lists" -> """[{"anime_id":3,"user":{"list":{"list":{"id":2}}}}]"""
                "/anime" -> """[{"anime_id":${request.url.queryParameter("ids")},"title":"Title"}]"""
                else -> throw AssertionError(request.url)
            }
        }) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            reload()
            awaitLoad()
            assertEquals(setOf(2L), libraryTitles.marks.keys)
            assertEquals(listOf(2L), items.map(Anime::id))

            login(other, "other-session", remember = false)
            assertTrue(libraryTitles.marks.isEmpty())
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            assertEquals(setOf(3L), libraryTitles.marks.keys)
            logout()
            assertTrue(libraryTitles.marks.isEmpty())
            assertFalse(items.any { it.id == 3L })
        }
        assertEquals(2, viewer42Load)
    }

    @Test
    fun partialCatalogDoesNotMakeAMissingListLookEmptyAndRetryKeepsSelection() = runBlocking {
        var complete = false
        runActions(response = { request ->
            when (request.url.encodedPath) {
                "/users/42/lists" -> """[
                    {"anime_id":1,"user":{"list":{"list":{"id":0}}}},
                    {"anime_id":2,"user":{"list":{"list":{"id":1}}}}
                ]"""
                "/anime" -> if (complete) """[{"anime_id":1,"title":"One"},{"anime_id":2,"title":"Two"}]"""
                    else """[{"anime_id":1,"title":"One"}]"""
                else -> throw AssertionError(request.url)
            }
        }) {
            login(account, "session", remember = false)
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitLoad()
            assertEquals(1L, items.single().id)
            selectLibrarySection(LibrarySection.Planned)
            assertTrue(items.isEmpty() && error != null)
            complete = true
            retry()
            awaitLoad()
            assertEquals(2L, items.single().id)
            assertTrue(error == null)
        }
        Unit
    }

    @Test
    fun nestedMenuRoundTripKeepsTheLibrarySectionAndPosition() = runBlocking {
        runActions(response = { request ->
            when (request.url.encodedPath) {
                "/users/42/lists" -> """[{"anime_id":1,"user":{"list":{"list":{"id":0}}}}]"""
                "/anime" -> if (request.url.queryParameter("ids") != null)
                    """[{"anime_id":1,"title":"One"}]""" else "[]"
                else -> throw AssertionError(request.url)
            }
        }) {
            login(account, "session", remember = false)
            panel = DesktopPanel.Profile
            val profileMenu = checkNotNull(accountNavigation)
            openSiteList(profileMenu, CatalogTarget.Library)
            awaitLoad()
            selectLibrarySection(LibrarySection.Watching)
            val retainedGrid = grid
            panel = DesktopPanel.Shortcuts
            openSiteList(checkNotNull(accountNavigation), CatalogTarget.Top)
            awaitLoad()
            back()
            assertEquals(CatalogTarget.Library, list)
            assertEquals(LibrarySection.Watching, library.section)
            assertSame(retainedGrid, grid)
        }
        Unit
    }

    private suspend fun DesktopState.awaitLoad() = withTimeout(5_000) { while (loading) delay(2) }

    private suspend fun runActions(
        response: (Request) -> String,
        actions: suspend DesktopState.() -> Unit,
    ): DesktopState = coroutineScope {
        val api = offlineCommunityApi { request ->
            requests += request
            when {
                request.url.encodedPath == "/video/watch-history" -> "[]"
                request.url.encodedPath == "/anime" && request.url.queryParameter("ids") == null -> "[]"
                else -> response(request)
            }
        }
        val state = DesktopState(
            this, DesktopCatalog(api), shelf, DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoad()
        requests.clear()
        state.actions()
        state
    }
}
