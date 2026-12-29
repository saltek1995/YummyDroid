package me.yummydroid.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DesktopReadingTest {
    @Test
    fun longTextPagesOverlapAndStopAtEachEdgeBeforeFocusMovesOn() {
        fun page(offset: Int, down: Boolean) = desktopReadingTarget(offset, 500, 240, 1_470, down)
        assertEquals(640, page(240, down = true))
        assertEquals(1_040, page(640, down = true))
        assertEquals(1_210, page(1_040, down = true))
        assertNull(page(1_210, down = true))
        assertEquals(810, page(1_210, down = false))
        assertEquals(410, page(810, down = false))
        assertEquals(240, page(410, down = false))
        assertNull(page(240, down = false))
    }

    @Test
    fun firstDownKeepsTheBeginningVisibleWhenOnlyOneLineWasInView() {
        assertEquals(400, desktopReadingTarget(0, 500, 480, 1_200, down = true))
        assertNull(desktopReadingTarget(0, 500, 480, 1_200, down = false))
    }

    @Test
    fun partiallyClippedShortTextScrollsOnlyEnoughToRevealTheRest() {
        assertEquals(80, desktopReadingTarget(0, 500, 180, 400, down = true))
        assertEquals(180, desktopReadingTarget(220, 500, 180, 400, down = false))
        for (down in listOf(false, true)) {
            assertNull(desktopReadingTarget(80, 500, 180, 400, down))
            assertNull(desktopReadingTarget(0, 0, 180, 400, down))
        }
    }
}
