package me.yummydroid.app.ui

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.PosterCardSize

class WindowSizeTest {
    @Test
    fun responsiveSizeUsesUnscaledDeviceDensity() {
        val responsiveSize = responsiveWindowSizeDp(
            widthPixels = 1080,
            heightPixels = 2400,
            densityDpi = 420,
        )
        val scaledSize = responsiveWindowSizeDp(
            widthPixels = 1080,
            heightPixels = 2400,
            densityDpi = 210,
        )

        assertEquals(411.42856f, responsiveSize.width.value, absoluteTolerance = 0.0001f)
        assertEquals(914.2857f, responsiveSize.height.value, absoluteTolerance = 0.0001f)
        assertTrue(responsiveSize.width < 720.dp)
        assertTrue(scaledSize.width >= 720.dp)
    }

    @Test
    fun invalidWindowReturnsZeroSize() {
        assertEquals(DpSize.Zero, responsiveWindowSizeDp(0, 2400, 420))
    }

    @Test
    fun catalogSizesStayDistinctAcrossWindowAndInsetBoundaries() {
        for (width in listOf(316, 339, 340, 411, 429, 430, 599, 600, 823, 899, 900, 960, 1199, 1200)) {
            val heights = listOf(PosterCardSize.Compact, PosterCardSize.Standard, PosterCardSize.Large)
                .map { calculateAdaptiveGrid(width.dp, it, 1f).itemHeight }
            assertTrue(heights.zipWithNext().all { (left, right) -> left < right }, "$width dp, $heights")
        }
        assertEquals(1, calculateAdaptiveGrid(0.dp, PosterCardSize.Compact, 1f).columns)
    }
}
