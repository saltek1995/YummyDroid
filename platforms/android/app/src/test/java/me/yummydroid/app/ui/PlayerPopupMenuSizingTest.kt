package me.yummydroid.app.ui

import android.widget.AdapterView
import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerPopupMenuSizingTest {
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
