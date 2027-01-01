package me.yummydroid.app.ui

import android.app.ActivityManager
import android.app.Application
import android.content.res.Configuration
import android.view.InputDevice
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.InputDeviceBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class AndroidInputTest {
    @get:Rule val compose = createComposeRule()

    private fun input(mode: Int, memoryClass: Int, lowRam: Boolean = false): ClientInput {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val memory = shadowOf(checkNotNull(app.getSystemService(ActivityManager::class.java)))
        memory.setMemoryClass(memoryClass)
        memory.setIsLowRamDevice(lowRam)
        val config = Configuration(app.resources.configuration).apply { uiMode = mode }
        lateinit var input: ClientInput
        compose.setContent {
            CompositionLocalProvider(LocalContext provides app, LocalConfiguration provides config) {
                input = rememberClientInput()
            }
        }
        return compose.runOnIdle { input }
    }

    @Test
    fun onlyPhysicalAlphabeticDevicesTriggerKeyboardShortcuts() {
        val input = input(Configuration.UI_MODE_TYPE_NORMAL, memoryClass = 192)
        fun device(id: Int, type: Int) = InputDeviceBuilder.newBuilder()
            .setId(id).setName("Keys $id").setSources(InputDevice.SOURCE_KEYBOARD).setKeyboardType(type).build()
        fun enter(device: InputDevice? = null): KeyEvent {
            val event = AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_ENTER)
            if (device != null) shadowOf(event).setDevice(device)
            return KeyEvent(event)
        }
        assertTrue(input.keyboardEvent(enter(device(51, InputDevice.KEYBOARD_TYPE_ALPHABETIC))))
        assertFalse(input.keyboardEvent(enter(device(52, InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC))))
        assertFalse(input.keyboardEvent(enter(device(-2, InputDevice.KEYBOARD_TYPE_ALPHABETIC))))
        assertFalse(input.keyboardEvent(enter()))
    }

    @Test
    fun windowNeedsBothSystemFocusAndNavigationOwnershipToReceiveInput() {
        val controller = AppNavigationController()
        val focused = mutableStateOf(false)
        val window = object : WindowInfo {
            override val isWindowFocused get() = focused.value
            override val containerSize = IntSize(360, 800)
        }
        var ownsInput = false
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides controller, LocalWindowInfo provides window) {
                ownsInput = rememberClientInput().windowOwnsInput()
            }
        }
        compose.runOnIdle {
            assertFalse(ownsInput)
            focused.value = true
        }
        compose.runOnIdle {
            assertTrue(ownsInput)
            focused.value = false
        }
        compose.runOnIdle {
            controller.enterDialog(Any())
            focused.value = true
        }
        compose.runOnIdle { assertFalse(ownsInput) }
    }

    @Test
    fun returningFromDialogRestoresFocusForTheNewKeyWithoutRepeatingRelocation() {
        val controller = AppNavigationController()
        val dialog = Any()
        controller.enterDialog(dialog)
        val key = mutableStateOf(1)
        val restored = mutableListOf<Int>()
        var relocations = 0
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides controller) {
                val input = rememberClientInput()
                val item = key.value
                input.restoreFocus(item) { restored += item }
                input.relocateFocus { relocations++ }
            }
        }
        compose.runOnIdle {
            assertTrue(restored.isEmpty())
            assertEquals(1, relocations)
            controller.leaveDialog(dialog)
            key.value = 2
        }
        compose.runOnIdle {
            assertEquals(listOf(2), restored)
            assertEquals(1, relocations)
        }
    }

    @Test
    fun televisionLayoutOnPhoneUsesRemoteNavigationAndRetainsAdjacentPages() {
        val input = input(Configuration.UI_MODE_TYPE_TELEVISION, memoryClass = 192)
        assertTrue(input.remote)
        assertFalse(input.touchHold)
        assertTrue(input.keepAdjacentPages)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun televisionHardwareStillUsesRemoteInPhoneLayoutAndHonorsLowRamFlag() {
        val input = input(Configuration.UI_MODE_TYPE_NORMAL, memoryClass = 192, lowRam = true)
        assertTrue(input.remote)
        assertTrue(input.lowMemory)
        assertFalse(input.keepAdjacentPages)
    }

    @Test
    fun phoneAtMemoryLimitKeepsTouchHoldAndDropsAdjacentPages() {
        val input = input(Configuration.UI_MODE_TYPE_NORMAL, memoryClass = 128)
        assertTrue(input.lowMemory)
        assertFalse(input.remote)
        assertTrue(input.touchHold)
        assertFalse(input.keepAdjacentPages)
    }
}
