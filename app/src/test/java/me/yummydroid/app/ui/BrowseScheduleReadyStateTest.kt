package me.yummydroid.app.ui

import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.watchHistoryAnime

class BrowseScheduleReadyStateTest {
    @Test
    fun scheduleSortIsLazyAndReusedWithinOneTimeZone() {
        var reads = 0
        val source = object : AbstractList<ScheduleAnime>() {
            override val size = 3
            override fun get(index: Int): ScheduleAnime {
                reads++
                return ScheduleAnime(watchHistoryAnime(index.toLong()), 1, 2, 0, 86_410L - 10L * index)
            }
        }
        val days = ScheduleDays(source, ZoneOffset.UTC)
        assertEquals(0, reads)
        assertEquals(listOf(0L, 1L), days.keys)
        assertEquals(listOf(2L, 1L, 0L), days.groups.flatMap { it.items }.map { it.anime.id })
        assertSame(days.groups, days.groups)
        assertSame(days.keys, days.keys)
        assertEquals(3, reads)
        assertEquals(listOf(1L), ScheduleDays(source, ZoneOffset.ofHours(1)).keys)
    }

    @Test
    fun focusedIndexIsKeptInsideVisibleScheduleItems() {
        assertEquals(-1, normalizedScheduleFocusedIndex(itemCount = 0, currentIndex = 3))
        assertEquals(0, normalizedScheduleFocusedIndex(itemCount = 4, currentIndex = -1))
        assertEquals(2, normalizedScheduleFocusedIndex(itemCount = 4, currentIndex = 2))
        assertEquals(3, normalizedScheduleFocusedIndex(itemCount = 4, currentIndex = 7))
    }

    @Test
    fun currentFocusRequestRequiresNewPositiveNonceAndVisibleContent() {
        assertTrue(
            shouldRequestBrowseCurrentFocus(
                contentFocusEnabled = true,
                requestNonce = 2L,
                handledNonce = 1L,
                itemCount = 5,
            ),
        )
        assertFalse(shouldRequestBrowseCurrentFocus(true, 0L, 0L, 5))
        assertFalse(shouldRequestBrowseCurrentFocus(true, 2L, 2L, 5))
        assertFalse(shouldRequestBrowseCurrentFocus(true, 2L, 1L, 0))
        assertFalse(shouldRequestBrowseCurrentFocus(false, 2L, 1L, 5))
    }
}
