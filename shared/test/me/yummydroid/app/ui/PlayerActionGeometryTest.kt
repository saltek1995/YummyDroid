package me.yummydroid.app.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlayerActionGeometryTest {
    @Test
    fun portraitRevealsActionsAsSoonAsAnotherSlotFits() {
        for ((width, inline) in listOf(304 to 0, 343 to 0, 344 to 1, 380 to 1, 392 to 2, 440 to 3, 464 to 3)) {
            val layout = playerBarLayout(width.dp, 9)
            assertEquals(inline, layout.inline)
            assertTrue(layout.overflow && layout.stepIcons)
            assertEquals((width - 48 * (6 + inline) - 8).dp, layout.transportStart)
        }
        assertEquals(2, playerBarLayout(344.dp, 2).inline)
        assertEquals(52.dp, playerBarLayout(344.dp, 0).transportStart)
        assertEquals(9, playerBarLayout(1280.dp, 9).inline)
        assertEquals(1, playerBarLayout(320.dp, 1).inline)
    }

    @Test
    fun movesOnlyFarEnoughToRevealTheLastAction() {
        val wide = playerBarLayout(1200.dp, 8)
        assertEquals(480.dp, wide.transportStart)
        val fitted = playerBarLayout(680.dp, 8)
        assertEquals(8, fitted.inline)
        assertEquals(48.dp, fitted.transportStart)
        val exact = playerBarLayout(632.dp, 8)
        assertEquals(8, exact.inline)
        assertEquals(0.dp, exact.transportStart)
        val overflow = playerBarLayout(631.dp, 8)
        assertEquals(6, overflow.inline)
        assertTrue(overflow.overflow)
    }

    @Test
    fun actionsNeverOverlapAndUseAllAvailableSlotsAcrossWindowSizes() {
        for (width in 180..1800) {
            for (count in 0..12) assertActionLayout(width, count)
        }
    }

    private fun assertActionLayout(width: Int, count: Int) {
        val layout = playerBarLayout(width.dp, count)
        val group = if (layout.stepIcons) 5 else 3
        val right = layout.inline + if (layout.overflow) 1 else 0
        val end = layout.transportStart + layout.slot * group
        val available = width.dp - layout.slot * right
        val center = (width.dp - layout.slot * group) / 2
        assertTrue(layout.transportStart >= 0.dp && layout.transportStart <= center)
        assertTrue(end <= available, "$width $count $layout")
        assertEquals(layout.inline < count, layout.overflow)
        if (count == 0 || center + layout.slot * group + 8.dp <= available) {
            assertEquals(center, layout.transportStart)
        } else {
            assertEquals((available - 8.dp).value, end.value, 0.001f, "width=$width")
        }
        if (layout.overflow) {
            assertTrue(layout.slot * (group + right + 1) + 8.dp > width.dp)
        }
    }
}
