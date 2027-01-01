package me.yummydroid.app

import androidx.core.graphics.Insets
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhoneSystemBarsTest {
    private val phone = PhoneLayout(390, television = false)
    private val sides = Insets.of(28, 72, 28, 48)

    @Test
    fun onlySideGesturesWithoutNavigationButtonsKeepTheHandle() {
        assertTrue(keepPhoneGestureBar(phone, false, sides, Insets.of(0, 72, 0, 0)))
        assertTrue(keepPhoneGestureBar(phone, false, Insets.of(0, 72, 28, 48), Insets.NONE))
        assertFalse(keepPhoneGestureBar(phone, false, sides, Insets.of(0, 72, 0, 96)))
        assertFalse(keepPhoneGestureBar(phone, false, Insets.of(0, 72, 96, 0), Insets.of(0, 72, 96, 0)))
        assertFalse(keepPhoneGestureBar(phone, false, Insets.NONE, Insets.NONE))
    }

    @Test
    fun playerTvAndLargerDisplaysRemainImmersive() {
        assertFalse(keepPhoneGestureBar(phone, true, sides, Insets.NONE))
        assertFalse(keepPhoneGestureBar(PhoneLayout(390, television = true), false, sides, Insets.NONE))
        assertFalse(keepPhoneGestureBar(PhoneLayout(600, television = false), false, sides, Insets.NONE))
        assertFalse(keepPhoneGestureBar(PhoneLayout(0, television = false), false, sides, Insets.NONE))
    }
}
