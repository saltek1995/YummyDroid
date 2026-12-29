package me.yummydroid.app

import androidx.core.graphics.Insets
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhoneSystemBarsTest {
    private val sides = Insets.of(28, 72, 28, 48)

    @Test
    fun onlySideGesturesWithoutNavigationButtonsKeepTheHandle() {
        assertTrue(keepPhoneGestureBar(390, false, false, sides, Insets.of(0, 72, 0, 0)))
        assertTrue(keepPhoneGestureBar(390, false, false, Insets.of(0, 72, 28, 48), Insets.NONE))
        assertFalse(keepPhoneGestureBar(390, false, false, sides, Insets.of(0, 72, 0, 96)))
        assertFalse(keepPhoneGestureBar(390, false, false, Insets.of(0, 72, 96, 0), Insets.of(0, 72, 96, 0)))
        assertFalse(keepPhoneGestureBar(390, false, false, Insets.NONE, Insets.NONE))
    }

    @Test
    fun playerTvAndLargerDisplaysRemainImmersive() {
        assertFalse(keepPhoneGestureBar(390, false, true, sides, Insets.NONE))
        assertFalse(keepPhoneGestureBar(390, true, false, sides, Insets.NONE))
        assertFalse(keepPhoneGestureBar(600, false, false, sides, Insets.NONE))
        assertFalse(keepPhoneGestureBar(0, false, false, sides, Insets.NONE))
    }
}
