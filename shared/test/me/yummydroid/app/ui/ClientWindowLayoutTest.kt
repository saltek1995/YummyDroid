package me.yummydroid.app.ui

import androidx.compose.ui.input.InputMode
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.InterfaceMode

class ClientWindowLayoutTest {
    private val phone = WindowHints(DpSize(360.dp, 800.dp), hardwareKeyboard = false, touchscreen = true)
    private val tablet = phone.copy(size = DpSize(600.dp, 1000.dp))
    private val tv = WindowHints(DpSize(960.dp, 540.dp), hardwareKeyboard = false, television = true)

    @Test
    fun rotationAndAttachingAKeyboardKeepTheTouchDevicesArrangement() {
        val rotated = phone.copy(size = DpSize(800.dp, 360.dp), hardwareKeyboard = true)
        assertTrue(ClientWindowLayout(phone, InterfaceMode.Automatic, InputMode.Touch).phone)
        val landscape = ClientWindowLayout(rotated, InterfaceMode.Automatic, InputMode.Keyboard)
        assertTrue(landscape.phone)
        assertTrue(landscape.hardwareKeyboard)
        assertTrue(landscape.touchTargets)
        assertFalse(landscape.television)
    }

    @Test
    fun tabletUsesTouchTargetsWithoutChangingItsArrangement() {
        val touch = ClientWindowLayout(tablet, InterfaceMode.Automatic, InputMode.Touch)
        val keys = ClientWindowLayout(tablet, InterfaceMode.Automatic, InputMode.Keyboard)
        assertFalse(touch.phone)
        assertFalse(touch.television)
        assertTrue(touch.touchTargets)
        assertFalse(keys.phone)
        assertFalse(keys.television)
        assertFalse(keys.touchTargets)
        assertFalse(keys.hardwareKeyboard)
    }

    @Test
    fun pointerWindowsFollowWidthAndRetainKeyboardEditingWhenNarrow() {
        val window = WindowHints(DpSize(360.dp, 260.dp), hardwareKeyboard = true)
        val small = ClientWindowLayout(window, InterfaceMode.Automatic, InputMode.Keyboard)
        assertTrue(small.phone)
        assertTrue(small.hardwareKeyboard)
        assertFalse(small.television)
        val wider = window.copy(size = DpSize(600.dp, 260.dp))
        val large = ClientWindowLayout(wider, InterfaceMode.Automatic, InputMode.Keyboard)
        assertFalse(large.phone)
        assertFalse(large.television)
        assertFalse(large.touchTargets)
    }

    @Test
    fun realTelevisionsStayDirectionalAtAnySizeAndManualModesTakePrecedence() {
        for (size in listOf(tv.size, phone.size, tablet.size)) {
            val layout = ClientWindowLayout(tv.copy(size = size), InterfaceMode.Automatic, InputMode.Keyboard)
            assertTrue(layout.television)
            assertFalse(layout.phone)
            assertFalse(layout.touchTargets)
        }
        val forcedPhone = ClientWindowLayout(tv, InterfaceMode.Phone, InputMode.Keyboard)
        assertTrue(forcedPhone.phone)
        assertFalse(forcedPhone.television)
        assertTrue(forcedPhone.touchTargets)
        val forcedTv = ClientWindowLayout(phone, InterfaceMode.Television, InputMode.Touch)
        assertFalse(forcedTv.phone)
        assertTrue(forcedTv.television)
        assertFalse(forcedTv.touchTargets)
    }
}
