package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.LibraryEntry
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ClientLibraryBoundaryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun singleJsonObjectIsRejectedInsteadOfPreviewingAnEmptyLibrary() {
        val objectOnly = """{"anime_id":17,"status":"completed"}"""
        assertFailsWith<IllegalStateException> { readLibraryFile(objectOnly.byteInputStream()) }
    }

    @Test
    fun malformedRowsCountAsSkippedWithoutMaskingAValidStatusForTheSameId() {
        val file = readLibraryFile("""[
            null,
            {"anime_id":9223372036854775808,"status":"watching"},
            {"anime_id":17,"status":["dropped"]},
            {"anime_id":17,"status":"completed"}
        ]""".byteInputStream())
        val preview = file.preview(listOf(LibraryEntry(8, 17, "Series", null)))

        assertEquals(3, preview.skipped)
        assertEquals(UserAnimeListMark.Watched, preview.additions.single().requested)
    }

    @Test
    fun offlineHistoryCannotBecomeTheRememberedAccountListOrBePopulatedByMarks() {
        val selection = LibrarySelection(LibraryPreferences(reopenLastSection = true), LibrarySection.Watching)
        val history = LibrarySection.OfflineHistory
        assertNull(selection.change(nextSection = history))
        val change = assertNotNull(selection.change(nextSection = history, offline = true))
        assertFalse(change.saveSection)
        assertFalse(history.includes(UserAnimeMark(UserAnimeListMark.Watching, isFavorite = true)))

        val returned = assertNotNull(change.selection.change(nextSection = LibrarySection.Watching))
        assertEquals(selection, returned.selection)
        assertTrue(returned.saveSection)
    }

    @Test
    fun partialFavoritesKeepTheirMissingCardWarningWhenViewOrderChanges() {
        val low = titleFixture(1, "First").copy(views = 12)
        val high = titleFixture(2, "Second").copy(views = 80)
        val favorite = UserAnimeMark(isFavorite = true)
        val titles = LibraryTitles(
            listOf(low, high, titleFixture(3, "Other").copy(views = 100)),
            mapOf(1L to favorite, 2L to favorite, 3L to UserAnimeMark(UserAnimeListMark.Watched), 4L to favorite),
        )
        val selection = LibrarySelection(LibraryPreferences(sort = AnimeSort.Views), LibrarySection.Favorites)
        val page = assertNotNull(titles.page(selection))
        assertEquals(listOf(high, low), page.items.readyDataOrNull())
        assertTrue(page.incomplete)
        assertFalse(page.paging.canLoadMore)

        val reversed = assertNotNull(selection.change(preferences = selection.settings.copy(reverse = true)))
        assertTrue(reversed.resetGrid)
        val other = assertNotNull(titles.page(reversed.selection))
        assertEquals(listOf(low, high), other.items.readyDataOrNull())
        assertTrue(other.incomplete)
    }

    @Test
    fun cacheWriteFailureLeavesTheOnlineResultAvailableForRetry() {
        val path = folder.newFile("library")
        val cache = LibrarySectionCache(path)
        val context = ContentContext(profileId = 7)
        val section = LibrarySection.Watching
        val filters = assertNotNull(section.filters)
        val rows = listOf(titleFixture(9, "Series"))
        val page = LibraryPage(LoadState.Ready(rows), PagingUiState(canLoadMore = false))

        cache.save(context, section, filters, page, emptyMap())
        assertNull(cache.read(context, section))
        assertTrue(path.delete())
        cache.save(context, section, filters, page, emptyMap())
        assertEquals(rows, cache.read(context, section)?.cards)
    }

    @Test
    fun pendingFavoriteWithoutMetadataKeepsTheRecoveredListPartial() {
        val section = LibrarySection.Favorites
        val known = titleFixture(9, "Known")
        val context = ContentContext(profileId = 7, offline = true)
        val saved = LibrarySnapshot(
            7, context.language, section.name, listOf(known), emptyMap(),
            complete = true, sort = AnimeSort.Top, forward = true,
        )
        val recovered = recoverOfflineLibrary(
            context, section, section.filters, saved, CardMarksSnapshot(),
            pending = listOf(OfflineAccountAction.Favorite(10, true)),
            history = emptyList(), progress = emptyList(), metadata = sequenceOf(titleFixture(11, "Unrelated")),
        )
        assertEquals(listOf(known), recovered.items)
        assertEquals(UserAnimeMark(isFavorite = true), recovered.marks[10L])
        assertTrue(recovered.partial)
    }
}
