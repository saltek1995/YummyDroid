package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class PlayerHoldSeekTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val button get() = compose.onNodeWithContentDescription("Seek")
    private val enabled = mutableStateOf(true)
    private var timeout = 0L
    private var steps = 0

    @Before
    fun showButton() {
        compose.setContent {
            timeout = LocalViewConfiguration.current.longPressTimeoutMillis
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                PlaybackIcon(Icons.Default.PlayArrow, "Seek", enabled = enabled.value, repeatOnHold = true) { steps++ }
            }
        }
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        compose.waitForIdle()
    }

    @Test
    fun touchSeeksOnceForTapAndDoesNotSeekAgainOnReleaseAfterHolding() {
        button.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, steps) }
        compose.mainClock.autoAdvance = false
        button.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(timeout / 2)
        assertEquals(1, steps)
        assertRepeatsUntilStopped { button.performTouchInput { up() } }
        val beforeTap = steps
        button.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(100)
        assertEquals(beforeTap + 1, steps)
    }

    @Test
    fun cancellingAHoldLeavesTheAccessibilityClickAvailable() {
        compose.mainClock.autoAdvance = false
        button.performTouchInput { down(center) }
        assertRepeatsUntilStopped { button.performTouchInput { cancel() } }
        val beforeClick = steps
        button.assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(beforeClick + 1, steps)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun mouseReleaseStopsRepeating() {
        compose.mainClock.autoAdvance = false
        button.performMouseInput { moveTo(center); press() }
        assertRepeatsUntilStopped { button.performMouseInput { release() } }
    }

    @Test
    fun focusedRemoteAndKeyboardHoldStopOnKeyUp() {
        button.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        compose.mainClock.autoAdvance = false
        for (key in listOf(Key.DirectionCenter, Key.Enter)) {
            button.assertIsFocused().performKeyInput { keyDown(key) }
            assertRepeatsUntilStopped { button.performKeyInput { keyUp(key) } }
        }
    }

    @Test
    fun disablingTheButtonDuringAHoldStopsRepeats() {
        compose.mainClock.autoAdvance = false
        button.performTouchInput { down(center) }
        assertRepeatsUntilStopped { compose.runOnIdle { enabled.value = false } }
        button.performTouchInput { up() }
    }

    private fun assertRepeatsUntilStopped(stop: () -> Unit) {
        val initial = steps
        compose.mainClock.advanceTimeBy(timeout + 500)
        val held = steps
        assertTrue(held >= initial + 2, "Expected repeated seeks while held, got ${held - initial}")
        stop()
        compose.mainClock.advanceTimeBy(timeout + 500)
        assertEquals(held, steps)
    }
}
