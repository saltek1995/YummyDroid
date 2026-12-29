package me.yummydroid.app.ui.components

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FocusBorderGeometryTest {
    @Test
    fun geometryUsesWidestStrokeAsInsetAndBoundsCornerRadius() {
        val geometry = focusBorderGeometry(
            widthPx = 100f,
            heightPx = 40f,
            strokeWidthPx = 4f,
            highlightStrokeWidthPx = 6f,
            cornerRadiusPx = 50f,
        )

        assertEquals(Offset(3f, 3f), geometry.origin)
        assertEquals(Size(94f, 34f), geometry.frame)
        assertEquals(CornerRadius(17f), geometry.radius)
    }

    @Test
    fun fractionalStrokesStayInsideThePosterWithoutRounding() {
        val geometry = focusBorderGeometry(140f, 210f, 2.5f, 2f, 14f)

        assertEquals(Offset(1.25f, 1.25f), geometry.origin)
        assertEquals(Size(137.5f, 207.5f), geometry.frame)
        assertEquals(CornerRadius(14f), geometry.radius)
    }

    @Test
    fun canvasSmallerThanTheStrokeHasNoArea() {
        for (height in listOf(-10f, 0f, 2f, 3f)) {
            val geometry = focusBorderGeometry(100f, height, 2f, 3f, 8f)
            assertTrue(geometry.frame.isEmpty())
            assertEquals(CornerRadius.Zero, geometry.radius)
        }
    }

    @Test
    fun sweepUsesTheFrameClockAcrossWholeTurnsWhileOnlyOpacityDependsOnElapsedTime() {
        val turn = 4_200_000_000L
        val later = turn * 1_000_000
        assertEquals(0f, focusBorderDegrees(later))
        assertEquals(90f, focusBorderDegrees(later + turn / 4), 0.0001f)
        assertEquals(270f, focusBorderDegrees(later + 3 * turn / 4), 0.0001f)
        assertEquals(0f, focusBorderDegrees(later + turn))
        assertEquals(0f, focusBorderOpacity(-1L))
        assertEquals(0.5f, focusBorderOpacity(40_000_000L))
        assertEquals(1f, focusBorderOpacity(80_000_000L))
        assertEquals(1f, focusBorderOpacity(turn))
    }
}
