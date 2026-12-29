package me.yummydroid.app.ui

import kotlinx.coroutines.runBlocking
import me.yummydroid.app.CardMarksSnapshot
import me.yummydroid.app.ContentContext
import me.yummydroid.app.LibraryPage
import me.yummydroid.app.LibraryPreferences
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.LoadState
import me.yummydroid.app.OfflineLibraryPage
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.OfflineTitle
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopOfflineLibraryTest {
    @get:Rule val folder = TemporaryFolder()
    private val viewer = ContentContext(42, 1, ContentLanguage.Russian)
    private val watching = LibrarySelection(LibraryPreferences(sort = AnimeSort.Id), LibrarySection.Watching)
    private val library get() = DesktopOfflineLibrary(folder.root)

    @Test
    fun restartKeepsOnlyTheSameViewerLanguageAndSection() = runBlocking {
        library.save(viewer, watching, page(7), emptyMap())
        val restored = read(viewer.copy(sessionRevision = 2, offline = true))
        assertEquals(listOf(7L), restored.ids)
        assertNull(restored.items.single().userRating)
        assertFalse(restored.partial)
        assertTrue(read(viewer.copy(profileId = 43)).ids.isEmpty())
        assertTrue(read(viewer.copy(language = ContentLanguage.English)).ids.isEmpty())
        assertTrue(read(selection = watching.copy(section = LibrarySection.Favorites)).ids.isEmpty())
        assertTrue(read(ContentContext(), pending = listOf(
            OfflineAccountAction.ListMark(7, UserAnimeListMark.Watching),
        ), downloads = listOf(download(7))).ids.isEmpty())
    }

    @Test
    fun pendingEditsChangeMembershipAndReuseOnlyKnownTitlesFromDownloadsAndOtherLists() = runBlocking {
        library.save(viewer, watching, page(1, 3), emptyMap())
        library.save(viewer, watching.copy(section = LibrarySection.Planned), page(2, 9), emptyMap())
        val pending = listOf(
            OfflineAccountAction.Favorite(1, true),
            OfflineAccountAction.ListMark(2, UserAnimeListMark.Watching),
            OfflineAccountAction.ListMark(3, null),
            OfflineAccountAction.ListMark(4, UserAnimeListMark.Watching),
            OfflineAccountAction.Rating(8, 5),
        )
        val restored = read(
            selection = watching.copy(settings = watching.settings.copy(reverse = !AnimeSort.Id.forward)),
            pending = pending,
            downloads = listOf(download(4), download(8), download(99)),
        )
        assertEquals(listOf(1L, 2L, 4L), restored.ids)
        assertEquals(UserAnimeMark(UserAnimeListMark.Watching, true), restored.marks[1L])
        assertNull(restored.items.last().userRating)
        assertFalse(restored.partial)
    }

    @Test
    fun confirmedMarksOverrideStaleRowsAndMissingMetadataMakesTheCopyPartial() = runBlocking {
        library.save(viewer, watching, page(1), emptyMap())
        val mark = UserAnimeMark(UserAnimeListMark.Watching)
        val restored = read(
            marks = CardMarksSnapshot(mapOf(2L to mark, 3L to mark), complete = true),
            downloads = listOf(download(1), download(2), download(9)),
        )
        assertEquals(listOf(2L), restored.ids)
        assertTrue(restored.partial)
    }

    @Test
    fun failedAndFallbackResponsesCannotDisplaceAPartialCopyButAnEmptySuccessCan() = runBlocking {
        library.save(viewer, watching, page(2), emptyMap())
        library.save(viewer, watching, page(1).copy(paging = PagingUiState()), emptyMap())
        library.save(viewer, watching, page(90).copy(offlineFallback = true), emptyMap())
        library.save(viewer, watching, page(91).copy(paging = PagingUiState(error = "retry")), emptyMap())
        val partial = read()
        assertEquals(listOf(1L, 2L), partial.ids)
        assertTrue(partial.partial)
        library.save(viewer, watching, page(), emptyMap())
        val cleared = read()
        assertTrue(cleared.ids.isEmpty())
        assertFalse(cleared.partial)
    }

    private suspend fun read(
        context: ContentContext = viewer,
        selection: LibrarySelection = watching,
        marks: CardMarksSnapshot = CardMarksSnapshot(),
        pending: List<OfflineAccountAction> = emptyList(),
        downloads: List<OfflineTitle> = emptyList(),
    ) = library.read(context, selection, emptyList(), marks, pending, downloads)

    private val OfflineLibraryPage.ids get() = items.map(Anime::id)
    private fun page(vararg ids: Long) =
        LibraryPage(LoadState.Ready(ids.map(::anime)), PagingUiState(canLoadMore = false))

    private fun download(id: Long) = OfflineTitle(anime(id), emptyList())
    private fun anime(id: Long) = Anime(
        id = id, title = "Title $id", description = "", posterUrl = "", animeUrl = "", year = null,
        rating = null, userRating = 8, views = 0, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
    )
}
