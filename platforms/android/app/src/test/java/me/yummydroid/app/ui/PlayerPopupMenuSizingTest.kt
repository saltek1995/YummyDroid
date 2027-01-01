package me.yummydroid.app.ui

import android.widget.AdapterView
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerPopupMenuSizingTest {
    @Test
    fun castMenuCentersAboveItsButtonEvenWhenThereIsRoomBelow() {
        val bounds = castPopupBounds(
            button = IntRect(76, 300, 124, 348), viewport = IntSize(400, 640),
            content = IntSize(140, 108), minHeight = 60, gap = 6,
        )
        assertEquals(IntRect(30, 186, 170, 294), bounds)
    }

    @Test
    fun longCastMenusFitAboveBothLandscapeEdgeButtons() {
        fun bounds(left: Int) = castPopupBounds(
            button = IntRect(left, 162, left + 48, 210), viewport = IntSize(640, 280),
            content = IntSize(220, 500), minHeight = 60, gap = 6,
        )
        assertEquals(IntRect(6, 6, 226, 156), bounds(0))
        assertEquals(IntRect(414, 6, 634, 156), bounds(592))
    }

    @Test
    fun castMenuKeepsOneUsableRowWithinASmallVisibleFrame() {
        val bounds = castPopupBounds(
            button = IntRect(70, 64, 118, 112), viewport = IntSize(180, 120),
            content = IntSize(320, 500), minHeight = 60, gap = 6,
        )
        assertEquals(IntRect(0, 0, 180, 60), bounds)
    }

    @Test
    fun contentWidthMatchesLongestLabelAndStructuralInsets() {
        assertEquals(
            144,
            playerMenuContentWidthPx(
                longestLabelWidth = 100,
                listHorizontalPadding = 16,
                rowHorizontalPadding = 24,
                scrollbarInset = 4,
            ),
        )
    }

    @Test
    fun measuredPopupLabelsAreBoundedButKeepLongestLabel() {
        val labels = (1..40).map { index -> "Option $index" } + "Longest option label"

        assertEquals(
            listOf("Option 1", "Option 2", "Option 3", "Longest option label"),
            playerPopupMeasuredLabels(labels, limit = 4),
        )
    }

    @Test
    fun popupInitialSelectionFallsBackToFirstItem() {
        assertEquals(2, playerPopupInitialSelectionIndex(itemCount = 5, checkedIndex = 2))
        assertEquals(0, playerPopupInitialSelectionIndex(itemCount = 5, checkedIndex = -1))
        assertEquals(0, playerPopupInitialSelectionIndex(itemCount = 5, checkedIndex = 8))
        assertEquals(AdapterView.INVALID_POSITION, playerPopupInitialSelectionIndex(itemCount = 0, checkedIndex = 0))
    }
}
