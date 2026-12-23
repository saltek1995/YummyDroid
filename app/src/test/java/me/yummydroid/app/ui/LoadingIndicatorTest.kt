package me.yummydroid.app.ui

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LoadingIndicatorTest {
    @Test
    fun resizingUsesTheShortEdgeAndPreservesSizeAcrossRotation() {
        val phone = loadingIndicatorDiameter(DpSize(360.dp, 820.dp))
        val unfolded = loadingIndicatorDiameter(DpSize(710.dp, 760.dp))
        assertEquals(phone, loadingIndicatorDiameter(DpSize(820.dp, 360.dp)))
        assertEquals(phone, loadingIndicatorDiameter(DpSize(360.dp, 1024.dp)))
        assertTrue(phone < loadingIndicatorDiameter(DpSize(960.dp, 540.dp)))
        assertTrue(phone < unfolded)
    }

    @Test
    fun smallWindowsStayReadableAndLargeWindowsFitTheSmallestAction() {
        assertEquals(22.dp, loadingIndicatorDiameter(DpSize.Zero))
        assertEquals(22.dp, loadingIndicatorDiameter(DpSize(240.dp, 320.dp)))
        assertEquals(40.dp, loadingIndicatorDiameter(DpSize(1920.dp, 1080.dp)))
    }
}
