package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.Anime

class LibraryGridPositionTest {
    private val items = (1L..8L).map { id ->
        Anime(
            id = id, title = "Title $id", description = "", posterUrl = "", animeUrl = "", year = null,
            rating = null, views = 0, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
        )
    }

    @Test
    fun incompletePageCannotReplaceTheSavedViewportEvenWhenItsFirstRowFits() {
        val saved = LibraryGridPosition(first = 33, offset = 12, through = 44, focused = 41)
        assertEquals(44, saved.restoreThrough(currentFirst = 0, currentFocus = -1))
        assertEquals(54, saved.restoreThrough(currentFirst = 48, currentFocus = 54))
        assertFalse(saved.canRestore(count = 0, partial = false))
        assertFalse(saved.canRestore(count = 36, partial = true))
        assertFalse(saved.canRestore(count = 44, partial = true))
        assertTrue(saved.canRestore(count = 45, partial = true))
        assertTrue(saved.canRestore(count = 12, partial = false))
    }

    @Test
    fun captureSkipsFootersOffscreenFocusAndUnchangedSnapshots() {
        val saved = LibraryGridPosition(first = 3, offset = 4, through = 7, focused = 5, focusedId = 6)
        assertNull(saved.capture(items, 3, 4, 8, 5))
        assertNull(saved.capture(items, 8, 4, 8, 5))
        assertNull(saved.capture(items, 3, -1, 7, 5))
        assertEquals(LibraryGridPosition(6, 8, 7), saved.capture(items, 6, 8, 8, 5))
        assertEquals(saved.copy(offset = 7), saved.capture(items, 3, 7, 7, 5))
    }

    @Test
    fun focusFollowsTheSavedTitleAndOlderPositionsStillRestoreByIndex() {
        val legacy = LibraryGridPosition(0, 0, 7, 5)
        val saved = legacy.copy(focusedId = 6)
        assertEquals(5, legacy.focusIndex(items))
        assertEquals(2, saved.focusIndex(items.reversed()))
        assertEquals(-1, saved.focusIndex(items.filterNot { it.id == 6L }))
        assertEquals(-1, legacy.focusIndex(items.take(5)))
        assertFalse(saved.copy(first = -1).valid)
        assertFalse(saved.copy(through = Int.MAX_VALUE).valid)
        assertFalse(saved.copy(focused = -1).valid)
        assertFalse(saved.copy(focusedId = 0).valid)
    }
}
