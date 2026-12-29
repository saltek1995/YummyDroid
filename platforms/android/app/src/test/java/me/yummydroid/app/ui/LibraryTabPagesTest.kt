package me.yummydroid.app.ui

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.ContentContext
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.LibraryPage
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.watchHistoryAnime
import org.junit.Test

class LibraryTabPagesTest {
    @Test
    fun onlyVisitedAndStillCachedGridsAreRetained() {
        val pages = LibraryTabPages(maxCards = 4)
        val tabs = LibrarySection.entries.take(5)
        tabs.take(4).forEachIndexed { index, section -> pages.store(section, page(index.toLong() + 1)) }
        val recent = tabs.take(4).reversed()
        val selected = tabs.last()
        fun visible() = retainedLibrarySections(selected, recent, pages.cachedSections)
        assertEquals(listOf(selected) + recent.take(3), visible())
        pages.touch(tabs.first())
        pages.store(selected, page(5))
        assertEquals(tabs.toSet() - tabs[1], pages.cachedSections)
        assertEquals(listOf(selected, tabs[3], tabs[2], tabs[0]), visible())
        pages.remove(tabs[2])
        assertEquals(listOf(selected, tabs[3], tabs[0]), visible())
        pages.clear()
        assertEquals(listOf(selected), visible())
    }

    @Test
    fun keepsTheOriginalCursorAndEvictsWholeLeastRecentlyVisitedLists() {
        val pages = LibraryTabPages(maxCards = 3)
        val first = page(1, 2).copy(paging = PagingUiState(nextOffset = 45))
        val empty = page()
        pages.store(LibrarySection.All, first)
        pages.store(LibrarySection.Watching, page(3))
        pages.store(LibrarySection.Planned, empty)
        assertSame(first, pages[LibrarySection.All])
        pages.store(LibrarySection.Favorites, page(4))
        assertNull(pages[LibrarySection.Watching])
        assertSame(first, pages[LibrarySection.All])
        assertSame(empty, pages[LibrarySection.Planned])

        pages.store(LibrarySection.Favorites, page(4, 5, 6, 7))
        assertNull(pages[LibrarySection.Favorites])
        assertSame(first, pages[LibrarySection.All])
    }

    @Test
    fun fallbackAndErrorsCannotBecomeRevisitResults() {
        val pages = LibraryTabPages()
        for (result in listOf(
            LibraryPage(LoadState.Error("retry")),
            page(1).copy(offlineFallback = true),
            page(1).copy(paging = PagingUiState(error = "retry")),
        )) {
            pages.store(LibrarySection.All, page(1))
            pages.store(LibrarySection.All, result)
            assertNull(pages[LibrarySection.All])
        }
    }

    @Test
    fun onlyACompleteOnlineIndexIsForwardedAndItIncludesOffscreenTitles() = runBlocking {
        val marks = mapOf(1L to UserAnimeMark(isFavorite = true), 2L to UserAnimeMark(isFavorite = true))
        val received = mutableListOf<Triple<Long, Long, Map<Long, UserAnimeMark>>>()
        suspend fun load(context: ContentContext, index: Map<Long, UserAnimeMark>?, fallback: Boolean = false) {
            val pages = LibraryTabPages(context = context) { profile, revision ->
                { full -> received.add(Triple(profile, revision, full)) }
            }
            pages.load(LibrarySelection(), LibraryPage(), false, { _, _, _ ->
                RepositoryContent(
                    listOf(watchHistoryAnime(1)), offlineFallback = fallback, page = AnimePageCursor(1, true),
                    libraryMarks = index,
                )
            }, "Offline", 0)
            pages.cached(LibrarySelection())
        }
        val account = ContentContext(42, 5)
        load(account, marks)
        load(account, null)
        load(account, marks, fallback = true)
        load(account.copy(offline = true), marks)
        load(ContentContext(), marks)
        assertEquals(listOf(Triple(42L, 5L, marks)), received)
    }

    private fun page(vararg ids: Long) = LibraryPage(LoadState.Ready(ids.map(::watchHistoryAnime)))
}
