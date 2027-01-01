package me.yummydroid.app.ui

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.window.Dialog
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

class ShelfDialogTest : RobolectricComposeFixture() {
    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun losingWindowFocusCancelsTheHeldRemoteBackUntilANewPress() {
        val controller = AppNavigationController()
        var dismissals = 0
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides controller) {
                Dialog(onDismissRequest = { error("Unexpected system dismissal") }) {
                    DialogBackdrop { error("Android handles outside taps") }
                    val mode = LocalInputModeManager.current
                    LaunchedEffect(mode) { mode.requestInputMode(InputMode.Keyboard) }
                    Button(onClick = {}, modifier = Modifier.bindDialogInput { dismissals++ }) { Text("Stay") }
                }
            }
        }
        fun windowFocus(focused: Boolean) = compose.runOnIdle {
            val decor = checkNotNull(frontDialog().window).decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(focused)
        }
        windowFocus(true)
        val button = compose.onNodeWithText("Stay")
        button.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        button.performKeyInput { keyDown(Key.Back) }
        windowFocus(false)
        windowFocus(true)
        button.performKeyInput { keyUp(Key.Back) }
        compose.runOnIdle { assertEquals(0, dismissals) }
        button.performKeyInput { pressKey(Key.Back) }
        compose.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    fun dialogOwnsFocusUntilEscapeAndLeavesConfirmToTheFocusedControl() {
        val controller = AppNavigationController()
        val visible = mutableStateOf(true)
        var confirms = 0
        var dismissals = 0
        lateinit var host: android.view.View
        lateinit var panel: android.view.View
        compose.setContent {
            host = LocalView.current
            CompositionLocalProvider(LocalAppNavigationController provides controller) {
                if (visible.value) Dialog(onDismissRequest = { error("Unexpected system dismissal") }) {
                    panel = LocalView.current
                    val mode = LocalInputModeManager.current
                    LaunchedEffect(mode) { mode.requestInputMode(InputMode.Keyboard) }
                    Button(
                        onClick = { confirms++ },
                        modifier = Modifier.bindDialogInput {
                            dismissals++
                            visible.value = false
                        },
                    ) { Text("Confirm") }
                }
            }
        }
        val confirm = compose.onNodeWithText("Confirm")
        confirm.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        confirm.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals(1, confirms)
            assertEquals(0, dismissals)
            assertTrue(controller.ownsFocus(panel))
            assertFalse(controller.ownsFocus(host))
        }
        confirm.performKeyInput { pressKey(Key.Escape) }
        confirm.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, dismissals)
            assertTrue(controller.ownsFocus(host))
        }
    }
}
