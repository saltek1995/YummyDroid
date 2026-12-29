package me.yummydroid.app.ui

import androidx.compose.runtime.MonotonicFrameClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.BrowseSection

class ClientBrowseFocusTest {
    @Test
    fun returningFromTitleUsesItsPosterBeforeResumeAndStopsOnSuccess() {
        val attempts = mutableListOf<String>()
        assertTrue(requestBrowseFocus(
            section = BrowseSection.Catalog,
            savedCard = "opened",
            resume = "resume",
            firstCard = "first",
            request = { attempts += it; it == "opened" },
            content = { error("The opened poster already owns focus") },
        ))
        assertEquals(listOf("opened"), attempts)
    }

    @Test
    fun returningFromResumeDoesNotRestoreAPreviouslyFocusedPoster() {
        val attempts = mutableListOf<String>()
        assertTrue(requestBrowseFocus(
            section = BrowseSection.Catalog,
            savedCard = "old",
            fromResume = true,
            resume = "resume",
            firstCard = "first",
            request = { attempts += it; true },
            content = { false },
        ))
        assertEquals(listOf("resume"), attempts)
    }

    @Test
    fun detachedTargetsFallThroughToBannerThenFirstVisibleCard() {
        val attempts = mutableListOf<String>()
        assertTrue(requestBrowseFocus(
            section = BrowseSection.Catalog,
            savedCard = "opened",
            resume = "resume",
            firstCard = "first",
            request = { attempts += it; it == "first" },
            content = { error("A visible card already owns focus") },
        ))
        assertEquals(listOf("opened", "resume", "first"), attempts)
    }

    @Test
    fun toolbarEntryUsesOnlyTheActiveHeaderAndFallsBackToItsContent() {
        for ((section, expected) in mapOf(
            BrowseSection.Catalog to "edit",
            BrowseSection.History to "edit",
            BrowseSection.Schedule to "calendar",
            BrowseSection.Downloads to "refresh",
        )) {
            val attempts = mutableListOf<String>()
            assertTrue(requestBrowseFocus(
                section = section,
                editQuery = "edit",
                schedule = "calendar",
                downloadsRefresh = "refresh",
                resume = "resume".takeUnless { section == BrowseSection.Catalog },
                request = { attempts += it; false },
                content = { attempts += "content"; true },
            ))
            assertEquals(listOf(expected, "content"), attempts)
        }
    }

    @Test
    fun staleSelectionCannotAddressRemovedOrEmptyRows() {
        assertEquals(3, preferredBrowseGridRestoreIndex(3, 5, 6))
        assertEquals(1, preferredBrowseGridRestoreIndex(3, 1, 2))
        assertNull(preferredBrowseGridRestoreIndex(-1, 2, 2))
        assertNull(preferredBrowseGridRestoreIndex(0, 0, 0))
    }

    @Test
    fun restorationWaitsForLayoutAndStopsWhenAttachedOrOutOfAttempts() {
        var frames = 0L
        val clock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(++frames)
        }
        runBlocking(clock) {
            assertTrue(restoreBrowseFocusAfterLayout(attempts = 4) { frames == 2L })
            assertEquals(2L, frames)
            assertFalse(restoreBrowseFocusAfterLayout(attempts = 4) { false })
            assertEquals(6L, frames)
        }
    }
}
