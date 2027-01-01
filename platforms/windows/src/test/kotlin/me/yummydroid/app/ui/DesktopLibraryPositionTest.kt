package me.yummydroid.app.ui

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LibraryGridPosition
import me.yummydroid.app.LibraryPreferences
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.UserProfile
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopLibraryPositionTest {
    @get:Rule val temporary = TemporaryFolder()
    private val settings = LibraryPreferences()
    private val key = settings.gridKey(LibrarySection.All)
    private val position = LibraryGridPosition(first = 33, offset = 12, through = 44, focused = 41, focusedId = 42)

    @Test
    fun reopenedShelfSeparatesViewersTabsAndSortsAndRejectsBadPositions() {
        val root = temporary.newFolder()
        val shelf = DesktopShelf(root)
        val keys = listOf(
            key, settings.gridKey(LibrarySection.Favorites),
            settings.copy(sort = AnimeSort.Year).gridKey(LibrarySection.All),
            settings.copy(reverse = true).gridKey(LibrarySection.All),
        )
        val expected = keys.mapIndexed { index, grid -> grid to position.copy(offset = index) }.toMap()
        // A previous session saved several grids. Adding another must preserve the whole snapshot.
        val positions = File(root, "library-positions-42.json")
        positions.writeText(Json.encodeToString(expected - key))
        shelf.saveLibraryPosition(42, key, expected.getValue(key))
        shelf.saveLibraryPosition(42, key, position.copy(first = -1))
        shelf.saveLibraryPosition(0, key, position)
        val reopened = DesktopShelf(root)
        assertEquals(expected, reopened.libraryPositions(42))
        assertTrue(reopened.libraryPositions(0).isEmpty())
        assertTrue(reopened.libraryPositions(7).isEmpty())
        positions.writeText("""{"$key":{"first":1,"through":2147483647}}""")
        assertTrue(reopened.libraryPositions(42).isEmpty())
    }

    @Test
    fun restartLoadsTheEntireViewportAndAnOldGridCannotWriteToANewViewer() = runBlocking {
        val offsets = CopyOnWriteArrayList<Int>()
        var partial = false
        val api = offlineCommunityApi { request ->
            when (request.url.encodedPath) {
                "/video/watch-history" -> "[]"
                "/users/42/lists", "/users/7/lists" -> (1..80).joinToString(prefix = "[", postfix = "]") {
                    """{"anime_id":$it,"user":{"list":{"is_fav":true}}}"""
                }
                "/anime" -> if (request.url.queryParameter("ids") == null) "[]" else {
                    val offset = request.url.queryParameter("offset")?.toInt() ?: 0
                    val limit = checkNotNull(request.url.queryParameter("limit")).toInt()
                    offsets.add(offset)
                    (1..80).drop(offset).take(if (partial) 5 else limit).joinToString(prefix = "[", postfix = "]") {
                        """{"anime_id":$it,"title":"Title $it"}"""
                    }
                }
                else -> throw AssertionError(request.url)
            }
        }
        val root = temporary.newFolder()
        DesktopShelf(root).saveLibraryPosition(42, key, position)
        val shelf = DesktopShelf(root)
        val state = DesktopState(
            this, DesktopCatalog(api), shelf, DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        suspend fun awaitLoad() = withTimeout(5_000) { while (state.loading) delay(2) }
        state.start()
        awaitLoad()
        state.login(UserProfile(42, "First", ""), "first", remember = false)
        state.select(BrowseSection.Catalog, CatalogTarget.Library)
        awaitLoad()
        val first = checkNotNull(state.libraryViewport)
        assertEquals(listOf(0, 36), offsets.toList())
        assertEquals(72, state.items.size)
        assertEquals(position.first, state.grid.firstVisibleItemIndex)
        assertEquals(position.offset, state.grid.firstVisibleItemScrollOffset)
        assertEquals(position.focused, first.focusedIndex)
        partial = true
        state.reload()
        awaitLoad()
        assertTrue(state.error != null)
        assertEquals(72, state.items.size)
        partial = false
        state.retry()
        awaitLoad()
        assertEquals(null, state.error)
        assertEquals(72, state.items.size)
        state.login(UserProfile(7, "Second", ""), "second", remember = false)
        state.select(BrowseSection.Catalog, CatalogTarget.Library)
        awaitLoad()
        state.saveLibraryPosition(first, position.copy(offset = 7))
        assertEquals(36, state.items.size)
        assertEquals(0, state.grid.firstVisibleItemIndex)
        assertEquals(-1, checkNotNull(state.libraryViewport).focusedIndex)
        assertTrue(shelf.libraryPositions(7).isEmpty())
        assertEquals(position, shelf.libraryPositions(42)[key])
    }
}
