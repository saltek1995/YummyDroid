package me.yummydroid.app.ui

import android.view.MotionEvent
import android.widget.AdapterView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.InputAction

class PlayerPopupMenuSizingTest {
    @Test
    fun checkedItemRefreshKeepsNavigationFocusWhilePopupIsOpen() {
        assertEquals(2, playerPopupRefreshedSelectionIndex(4, checkedIndex = 0, selectedIndex = 2, showing = true))
        assertEquals(0, playerPopupRefreshedSelectionIndex(4, checkedIndex = 0, selectedIndex = 2, showing = false))
        assertEquals(1, playerPopupRefreshedSelectionIndex(2, checkedIndex = 1, selectedIndex = 3, showing = true))
        assertEquals(AdapterView.INVALID_POSITION, playerPopupRefreshedSelectionIndex(0, 0, 0, showing = true))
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
    fun inputActionsMapToPopupActions() {
        assertEquals(PlayerPopupKeyAction.Click, playerPopupInputAction(InputAction.Confirm))
        assertEquals(PlayerPopupKeyAction.Dismiss, playerPopupInputAction(InputAction.Back))
        assertEquals(PlayerPopupKeyAction.Previous, playerPopupInputAction(InputAction.Up))
        assertEquals(PlayerPopupKeyAction.Next, playerPopupInputAction(InputAction.Down))
        assertEquals(PlayerPopupKeyAction.Ignore, playerPopupInputAction(InputAction.Left))
        assertEquals(PlayerPopupKeyAction.Ignore, playerPopupInputAction(InputAction.Right))
        assertEquals(PlayerPopupKeyAction.Ignore, playerPopupInputAction(InputAction.PlayPause))
    }

    @Test
    fun popupInitialSelectionFallsBackToFirstItem() {
        assertEquals(2, playerPopupInitialSelectionIndex(itemCount = 5, checkedIndex = 2))
        assertEquals(0, playerPopupInitialSelectionIndex(itemCount = 5, checkedIndex = -1))
        assertEquals(0, playerPopupInitialSelectionIndex(itemCount = 5, checkedIndex = 8))
        assertEquals(AdapterView.INVALID_POSITION, playerPopupInitialSelectionIndex(itemCount = 0, checkedIndex = 0))
    }

    @Test
    fun popupSelectionMovementClampsInsideItems() {
        assertEquals(1, playerPopupMovedSelectionIndex(itemCount = 3, selectedIndex = 0, delta = 1))
        assertEquals(0, playerPopupMovedSelectionIndex(itemCount = 3, selectedIndex = 0, delta = -1))
        assertEquals(2, playerPopupMovedSelectionIndex(itemCount = 3, selectedIndex = 2, delta = 1))
        assertEquals(0, playerPopupMovedSelectionIndex(itemCount = 3, selectedIndex = AdapterView.INVALID_POSITION, delta = -1))
        assertEquals(AdapterView.INVALID_POSITION, playerPopupMovedSelectionIndex(itemCount = 0, selectedIndex = 0, delta = 1))
    }

    @Test
    fun visiblePopupSelectionDoesNotForceListScroll() {
        assertEquals(false, playerPopupSelectionRequiresScroll(1, firstVisiblePosition = 0, lastVisiblePosition = 5))
        assertEquals(true, playerPopupSelectionRequiresScroll(6, firstVisiblePosition = 0, lastVisiblePosition = 5))
        assertEquals(true, playerPopupSelectionRequiresScroll(0, firstVisiblePosition = 1, lastVisiblePosition = 5))
    }

    @Test
    fun popupTouchPassesInsideEventsAndDismissesOutsideRelease() {
        assertEquals(
            PlayerPopupTouchAction.PassToPopup,
            playerPopupTouchAction(
                actionMasked = MotionEvent.ACTION_DOWN,
                touchPosition = Offset(50f, 60f),
                popupBounds = IntRect(10, 20, 100, 120),
            ),
        )
        assertEquals(
            PlayerPopupTouchAction.ConsumeOutside,
            playerPopupTouchAction(
                actionMasked = MotionEvent.ACTION_DOWN,
                touchPosition = Offset(5f, 60f),
                popupBounds = IntRect(10, 20, 100, 120),
            ),
        )
        assertEquals(
            PlayerPopupTouchAction.Dismiss,
            playerPopupTouchAction(
                actionMasked = MotionEvent.ACTION_UP,
                touchPosition = Offset(5f, 60f),
                popupBounds = IntRect(10, 20, 100, 120),
            ),
        )
    }

    @Test
    fun popupPlacementClampsInsidePlayerWidthAndPrefersAboveAnchor() {
        assertEquals(
            PlayerPopupPlacement(x = 36, y = 200),
            playerPopupPlacement(
                playerSize = IntSize(200, 400),
                anchorBounds = IntRect(180, 300, 220, 348),
                popupSize = IntSize(150, 90),
                margin = 14,
                gap = 10,
            ),
        )
    }

    @Test
    fun popupPlacementFallsBelowAnchorWhenAboveDoesNotFit() {
        assertEquals(
            PlayerPopupPlacement(x = 45, y = 88),
            playerPopupPlacement(
                playerSize = IntSize(240, 400),
                anchorBounds = IntRect(70, 30, 120, 78),
                popupSize = IntSize(100, 90),
                margin = 14,
                gap = 10,
            ),
        )
    }
}
