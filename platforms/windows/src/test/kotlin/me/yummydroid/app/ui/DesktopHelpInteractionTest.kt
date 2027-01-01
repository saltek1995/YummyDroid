package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopHelpInteractionTest {
    @Test
    fun guideArrowsMoveOneShortcutAndPageKeysUseTheDialogViewport() = runBlocking(Dispatchers.Swing) {
        val scroll = LazyListState()
        val input = ClientInput(mouse = true)
        var dismissed = false
        val scene = ImageComposeScene(440, 320, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                CompositionLocalProvider(LocalClientInput provides input) {
                    WithDialogScroll(scroll) {
                        ShelfDialog(
                            maxPanelWidth = 820.dp,
                            paneTitle = "О приложении", onDismissRequest = { dismissed = true }, confirmButton = null,
                            text = {
                                ClientKeyboardGuide(scroll, 30, overview = { Spacer(Modifier.height(96.dp)) }, footer = {})
                            },
                        )
                    }
                }
            }
        }
        try {
            val dialog = DesktopDialogFrames(scene, frames = 16, intervalNanos = 50_000_000L)
            dialog.settle()
            assertTrue(scroll.canScrollForward)
            assertFalse(scroll.canScrollBackward)
            dialog.press(Key.DirectionDown)
            assertEquals(36, scroll.firstVisibleItemScrollOffset)
            dialog.press(Key.K)
            assertEquals(0, scroll.firstVisibleItemIndex)
            assertEquals(36, scroll.firstVisibleItemScrollOffset)
            assertFalse(dismissed)
            for (type in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) {
                scene.sendKeyEvent(KeyEvent(Key.DirectionDown, type, isCtrlPressed = true))
            }
            dialog.settle()
            assertEquals(36, scroll.firstVisibleItemScrollOffset)
            dialog.press(Key.DirectionUp)
            assertFalse(scroll.canScrollBackward)
            dialog.press(Key.PageDown)
            assertTrue(scroll.firstVisibleItemIndex > 0)
            dialog.press(Key.PageUp)
            assertFalse(scroll.canScrollBackward)
            assertFalse(dismissed)
            dialog.press(Key.Escape)
            assertTrue(dismissed)
        } finally {
            scene.close()
        }
    }

    @Test
    fun helpTopicsAreExclusiveAndDiagnosticsReturnToTheOpenTopic() = runBlocking(Dispatchers.Swing) {
        val recording = mutableStateOf(false)
        var copied = ""
        var dismissed = false
        val scene = ImageComposeScene(900, 920, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                ClientHelpDialog(
                    build = ClientBuildInfo("test", "Windows"),
                    recording = SettingsToggle(recording.value) { recording.value = it },
                    diagnostics = {
                        ClientDiagnostics(listOf("first", "last"), false, { error("Unexpected save") },
                            { copied = it }, { error("Unexpected clear") })
                    },
                    onDismiss = { dismissed = true },
                )
            }
        }
        try {
            val dialog = DesktopDialogFrames(scene, frames = 12, intervalNanos = 50_000_000L)
            fun shown(id: Int) = scene.testNodes().any { it.hasTestLabel(russianText(id)) && !it.boundsInRoot.isEmpty }
            suspend fun activate(id: Int) {
                val control = scene.testNodes().single {
                    it.hasTestLabel(russianText(id)) && SemanticsActions.OnClick in it.config && !it.boundsInRoot.isEmpty
                }
                assertTrue(checkNotNull(control.config[SemanticsActions.OnClick].action).invoke())
                dialog.settle()
            }
            dialog.settle()
            activate(R.string.help_profile)
            assertTrue(shown(R.string.help_profile_steps))
            activate(R.string.help_offline)
            assertFalse(shown(R.string.help_profile_steps))
            assertTrue(shown(R.string.help_offline_steps))
            activate(R.string.help_diagnostics)
            assertFalse(shown(R.string.help_copy))
            activate(R.string.help_record)
            assertTrue(recording.value)
            activate(R.string.help_copy)
            assertEquals("${russianText(R.string.app_name)} test  ·  Windows\nfirst\nlast", copied)
            assertTrue(shown(R.string.help_copied))
            dialog.press(Key.Escape)
            assertFalse(dismissed)
            assertTrue(shown(R.string.help_offline_steps))
            dialog.press(Key.Escape)
            assertTrue(dismissed)
        } finally {
            scene.close()
        }
    }
}
