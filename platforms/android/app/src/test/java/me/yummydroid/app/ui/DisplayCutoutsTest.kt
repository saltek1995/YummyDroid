package me.yummydroid.app.ui

import androidx.compose.ui.unit.IntRect
import androidx.core.graphics.Insets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DisplayCutoutsTest {
    private val inner = IntRect(0, 0, 840, 720)
    private val camera = IntRect(610, 4, 650, 44)

    @Test
    fun activeDisplayReplacesStaleCoverCoordinatesAndIsCroppedToEachWindow() {
        val stale = IntRect(180, 0, 220, 40)
        fun read(window: IntRect, display: List<IntRect>) =
            resolveWindowCutouts(window, display, listOf(stale), Insets.of(0, 40, 0, 0)).bounds
        assertEquals(listOf(camera), read(inner, listOf(camera)))
        assertEquals(listOf(stale), read(inner, emptyList()))
        assertEquals(listOf(IntRect(0, 0, 30, 34)), read(IntRect(620, 10, 840, 720), listOf(camera)))
        assertTrue(read(IntRect(0, 0, 410, 720), listOf(camera)).isEmpty())
    }

    @Test
    fun missingCoordinatesNeverCreateAFullWidthCamera() {
        fun read(safe: Insets, window: List<IntRect> = emptyList()) =
            resolveWindowCutouts(inner, emptyList(), window, safe)
        assertTrue(read(Insets.NONE).bounds.isEmpty())
        val top = Insets.of(0, 44, 0, 0)
        assertTrue(read(top).bounds.isEmpty())
        assertEquals(top, read(top).safe)
        val safe = Insets.of(35, 44, 37, 12)
        assertEquals(3, read(safe).bounds.size)
        assertEquals(listOf(camera), read(safe, listOf(camera)).bounds)
    }
}
