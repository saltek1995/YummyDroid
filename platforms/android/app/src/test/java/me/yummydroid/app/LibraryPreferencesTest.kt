package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.OfflineAccountAction

class LibraryPreferencesTest {
    @Test
    fun lastTabIsOptionalAndGridPositionsBelongToOneViewerAndSort() {
        val prefs = InMemorySharedPreferences()
        val storage = LibraryPreferenceStorage(prefs)
        val section = LibrarySection.Favorites
        val settings = LibraryPreferences(reopenLastSection = true)
        val grid = settings.gridKey(section)
        val position = LibraryGridPosition(first = 33, offset = 12, through = 44, focused = 41)
        storage.save(71, settings)
        storage.saveSection(71, section)
        storage.savePosition(71, grid, position)
        val reopened = LibraryPreferenceStorage(prefs)
        assertEquals(section, reopened.initialSection(71, reopened.load(71)))
        assertEquals(LibrarySection.All, reopened.initialSection(71, LibraryPreferences()))
        assertEquals(LibrarySection.All, reopened.initialSection(72, settings))
        assertEquals(position, reopened.position(71, grid))
        assertEquals(LibraryGridPosition(), reopened.position(72, grid))
        assertEquals(LibraryGridPosition(), reopened.position(null, grid))
        assertEquals(LibraryGridPosition(), reopened.position(71, settings.copy(reverse = true).gridKey(section)))
        assertEquals(LibraryGridPosition(), reopened.position(71, settings.gridKey(LibrarySection.Watching)))
        storage.savePosition(71, grid, position.copy(first = -1))
        assertEquals(position, reopened.position(71, grid))
        prefs.edit().putString("profile_71_section", "obsolete")
            .putString("profile_71_position_$grid", """{"first":0,"through":2147483647}""").apply()
        assertEquals(LibrarySection.All, reopened.initialSection(71, settings))
        assertEquals(LibraryGridPosition(), reopened.position(71, grid))
    }

    @Test
    fun pinnedOrderAndDirectionSurviveReopeningForOnlyThatViewer() {
        val prefs = InMemorySharedPreferences()
        val storage = LibraryPreferenceStorage(prefs)
        val original = LibraryPreferences()
        val favorites = original.move(LibrarySection.Favorites, 0)
        val mine = favorites.move(LibrarySection.Watched, 1).copy(sort = AnimeSort.Year, reverse = true)
        storage.save(1, mine)
        storage.save(2, favorites)
        val reopened = LibraryPreferenceStorage(prefs)
        assertEquals(mine, reopened.load(1))
        assertEquals(listOf(LibrarySection.Favorites, LibrarySection.Watched), mine.order.take(2))
        assertEquals(favorites, reopened.load(2))
        assertEquals(original, reopened.load(null))
        reopened.save(1, original)
        assertEquals(original, storage.load(1))
        assertEquals(favorites, storage.load(2))
    }

    @Test
    fun retiredTabsAreIgnoredWhileTheSavedOrderAndLastValidListSurviveOfflineVisits() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("profile_7_tabs", "History,retired,Planned,ContinueWatching,Planned,Favorites")
            .putString("profile_7_section", "ContinueWatching")
            .putBoolean("profile_7_reopen", true)
            .putString("profile_7_sort", "obsolete").apply()
        val storage = LibraryPreferenceStorage(prefs)
        val settings = storage.load(7)
        assertEquals(listOf(LibrarySection.Planned, LibrarySection.Favorites), settings.order.take(2))
        assertEquals(LibrarySection.lists.size, settings.order.size)
        assertEquals(LibrarySection.lists.toSet(), settings.sections(false).toSet())
        assertEquals(settings.order + LibrarySection.OfflineHistory, settings.sections(true))
        assertEquals(LibrarySection.Planned, storage.initialSection(7, settings))
        storage.saveSection(7, LibrarySection.Favorites)
        storage.saveSection(7, LibrarySection.OfflineHistory)
        assertEquals(LibrarySection.Favorites, storage.initialSection(7, settings))
        assertEquals(AnimeSort.Top, settings.sort)
    }

    @Test
    fun movingATabKeepsItsGridAndServerSortDoesNotChangeHistoryOrder() {
        val initial = LibraryPreferences()
        val section = LibrarySection.Watching
        val moved = initial.move(section, 0)
        assertEquals(initial.gridKey(section), moved.gridKey(section))
        assertEquals(moved, moved.move(section, -1))
        assertEquals(moved, moved.move(section, moved.order.size))
        val sorted = moved.copy(sort = AnimeSort.Year, reverse = true)
        assertNotEquals(initial.gridKey(section), sorted.gridKey(section))
        assertEquals(initial.gridKey(LibrarySection.OfflineHistory), sorted.gridKey(LibrarySection.OfflineHistory))
        assertNull(sorted.filters(LibrarySection.OfflineHistory))
        assertTrue(AnimeSort.Year in librarySorts)
        assertFalse(AnimeSort.Random in librarySorts)
        for (sort in librarySorts) {
            val settings = moved.copy(sort = sort)
            val regular = checkNotNull(settings.filters(section))
            val reversed = checkNotNull(settings.copy(reverse = true).filters(section))
            assertEquals(sort, regular.sort)
            assertEquals(sort.forward, regular.effectiveSortForward)
            assertEquals(!sort.forward, reversed.effectiveSortForward)
            assertEquals(setOf("0"), reversed.userMarks)
        }
    }

    @Test
    fun importRequiresAnEmptyQueueWithCompletedInitialRead() {
        val ready = AccountEditState(loading = false)
        assertFalse(ready.blocksLibraryImport)
        assertTrue(AccountEditState().blocksLibraryImport)
        assertTrue(ready.copy(syncing = true).blocksLibraryImport)
        assertTrue(ready.copy(failed = true).blocksLibraryImport)
        assertTrue(ready.copy(pending = listOf(OfflineAccountAction.Rating(10, 4))).blocksLibraryImport)
    }
}
