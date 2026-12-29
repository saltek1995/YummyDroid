package me.yummydroid.app.ui

import androidx.compose.runtime.MonotonicFrameClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.BrowseSection

class GridTabFocusTest {
    @Test
    fun onlyARealFocusAcknowledgementCanFinishTheCurrentTransfer() {
        val tabs = GridTabFocus()
        tabs.step(0, 1, 150) { true }
        val request = checkNotNull(tabs.entry(1))
        assertFalse(tabs.acknowledge(request, 5) { false })
        assertSame(request, tabs.entry(1))
        assertTrue(tabs.acknowledge(request, 5) {
            tabs.step(1, -1, 130) { true }
            true
        })
        val reverse = checkNotNull(tabs.entry(0))
        assertFalse(tabs.acknowledge(request, 5) { error("Late acknowledgement") })
        assertTrue(tabs.acknowledge(reverse, 2) { it == 2 })
        assertFalse(tabs.hasPending)
    }

    @Test
    fun lateralStepsUseTheCurrentOrderAndNeverWrapAtAnEdge() {
        val sections = listOf(BrowseSection.Schedule, BrowseSection.Downloads, BrowseSection.History)
        assertEquals(BrowseSection.Downloads, adjacentBrowseSection(sections, 2, -1))
        assertEquals(BrowseSection.History, adjacentBrowseSection(sections, 1, 1))
        assertNull(adjacentBrowseSection(sections, -1, 1))
        assertNull(adjacentBrowseSection(sections, 0, -1))
        assertNull(adjacentBrowseSection(sections, 2, 1))
    }

    private val scrolled = listOf(
        GridTabCell(12, -48, 160), GridTabCell(13, -48, 160), GridTabCell(14, -48, 160),
        GridTabCell(15, 128, 160), GridTabCell(16, 128, 160), GridTabCell(17, 128, 160),
        GridTabCell(18, 304, 160), GridTabCell(19, 304, 160),
    )

    @Test
    fun incomingEdgeUsesTheNearestVisibleRowAndClampsToTheLastPoster() {
        assertEquals(15, GridTabEntry(1, 1, 190).target(scrolled))
        assertEquals(17, GridTabEntry(0, -1, 190).target(scrolled))
        assertEquals(18, GridTabEntry(1, 1, 700).target(scrolled))
        assertEquals(19, GridTabEntry(0, -1, 700).target(scrolled))
        assertEquals(14, GridTabEntry(0, -1, 30).target(scrolled))
    }

    @Test
    fun onlyTheDestinationClaimsTheMoveAfterItsCardsArrive() {
        val tabs = GridTabFocus()
        assertTrue(tabs.step(2, -1, 190) { it == -1 })
        assertNull(tabs.entry(2))
        val entry = checkNotNull(tabs.entry(1))
        assertNull(entry.target(emptyList()))
        assertSame(entry, tabs.entry(1))
        assertEquals(17, entry.target(scrolled))
        tabs.cancel()
        assertFalse(tabs.hasPending)
        assertFalse(tabs.step(0, -1, 190) { false })
        assertFalse(tabs.hasPending)
    }

    @Test
    fun aNewMoveCancelsRestorationBeforeTheNextLayout() {
        val tabs = GridTabFocus()
        tabs.step(0, 1, 190) { true }
        val old = checkNotNull(tabs.entry(1))
        val clock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                tabs.step(1, -1, 25) { true }
                return onFrame(1L)
            }
        }
        runBlocking(clock) {
            assertFalse(restoreBrowseFocusAfterLayout(8, { tabs.entry(1) === old }) {
                error("An outgoing grid must not take focus")
            })
        }
        assertEquals(14, tabs.entry(0)?.target(scrolled))
    }
}
