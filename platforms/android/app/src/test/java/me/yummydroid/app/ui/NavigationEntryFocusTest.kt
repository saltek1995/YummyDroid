package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class NavigationEntryFocusTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun keyboardEntryWaitsForAnActiveLayerAndRespectsDialogOwnership() {
        val controller = AppNavigationController()
        val dialog = Any()
        val active = mutableStateOf(true)
        val key = mutableStateOf(0)
        val mode = mutableStateOf(InputMode.Touch)
        val manager = object : InputModeManager {
            override val inputMode get() = mode.value
            override fun requestInputMode(inputMode: InputMode) = false
        }
        val previous = FocusRequester()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides controller,
                LocalUiControlEffectsEnabled provides active.value,
                LocalInputModeManager provides manager,
            ) {
                ClientInputProvider {
                    Column {
                        BasicText("Previous", Modifier.focusRequester(previous).focusable())
                        BasicText("Entry", Modifier.navigationEntryFocus(true, key.value).focusable())
                    }
                }
            }
        }
        compose.runOnIdle {
            previous.requestFocus()
            key.value++
        }
        compose.onNodeWithText("Previous").assertIsFocused()
        compose.runOnIdle {
            active.value = false
            mode.value = InputMode.Keyboard
        }
        compose.onNodeWithText("Previous").assertIsFocused()
        compose.runOnIdle {
            controller.enterDialog(dialog)
            active.value = true
        }
        compose.onNodeWithText("Previous").assertIsFocused()
        compose.runOnIdle {
            controller.leaveDialog(dialog)
            key.value++
        }
        compose.onNodeWithText("Entry").assertIsFocused()
    }
}
