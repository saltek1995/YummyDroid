package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import kotlin.test.assertEquals
import kotlin.test.assertSame
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class SubtitleToolsDialogTest {
    @get:Rule val compose = createComposeRule()

    private val delay = mutableIntStateOf(0)
    private var selected: SubtitleRow? = null
    private var onlineSearchRequests = 0

    @Test
    fun noTracksShowsOnlyOffAndSubtitleSources() {
        show(emptyList())
        compose.onNodeWithText("Subtitles").assertExists()
        compose.onNodeWithText("Off").assertIsSelected()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithContentDescription("Subtitle delay").assertDoesNotExist()
        compose.onNodeWithText("Open subtitle file").assertExists()
        compose.onNodeWithText("Search OpenSubtitles").assertExists()
    }

    @Test
    fun offHidesTimingAndFilteringSelectsTheOriginalTrackWithoutSearchingOnline() {
        val options = listOf(SubtitleRow("English commentary", "en", false) {}, SubtitleRow("Track 2", "es", false) {})
        show(options)
        compose.onNodeWithText("Subtitles").assertExists()
        compose.onNodeWithText("Off").assertIsSelected()
        compose.onNodeWithText("Subtitle delay").assertDoesNotExist()
        compose.onNodeWithText("Earlier").assertDoesNotExist()
        compose.onNodeWithText("0 ms").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("Spanish")
        compose.onNodeWithText("English commentary").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, onlineSearchRequests) }
        compose.onNodeWithText("Search OpenSubtitles").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, onlineSearchRequests) }
        compose.onNodeWithText("Track 2").performScrollTo().performClick()
        compose.runOnIdle { assertSame(options[1], selected) }
    }

    @Test
    fun activeTrackSupportsSignedDelayStepsResetAndArrowKeys() {
        show(listOf(SubtitleRow("English", "en", true) {}))
        compose.onNodeWithText("Subtitle delay").assertExists()
        compose.onNodeWithText("Earlier").performScrollTo().performClick()
        compose.onNodeWithText("-100 ms").assertExists()
        compose.onNodeWithText("Reset").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(0, delay.intValue) }
        compose.onNodeWithText("Later").performScrollTo().performClick()
        compose.onNodeWithText("+100 ms").assertExists()
        val slider = compose.onNodeWithContentDescription("Subtitle delay")
        slider.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionLeft) }
        compose.runOnIdle { assertEquals(0, delay.intValue) }
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(10_000f) }
        compose.onNodeWithText("+10000 ms").assertExists()
        compose.onNodeWithText("Later").assertIsNotEnabled()
    }

    @Test
    fun selectedFileHasTimingOfflineEvenWhenEmbeddedTracksAreOff() {
        show(emptyList(), fileSelected = true, offline = true)
        compose.onNodeWithText("Saved.srt").assertIsSelected()
        compose.onNodeWithText("0 ms").assertExists()
        compose.onNodeWithText("Open subtitle file").assertExists()
        compose.onNodeWithText("Search OpenSubtitles").assertDoesNotExist()
    }

    private fun show(options: List<SubtitleRow>, fileSelected: Boolean = false, offline: Boolean = false) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    SubtitleToolsDialog(
                        options = options,
                        off = options.none { it.selected },
                        fileName = if (fileSelected) "Saved.srt" else null,
                        fileSelected = fileSelected,
                        delayMs = delay.intValue,
                        onDelay = { delay.intValue = it },
                        loading = false,
                        importing = false,
                        failure = null,
                        onSelect = { selected = it },
                        onSelectFile = { error("Unexpected file selection") },
                        onOpenDocument = { error("Unexpected file picker") },
                        onOpenSearch = if (offline) null else ({ onlineSearchRequests++ }),
                        retry = null,
                        onDismiss = {},
                    )
                }
            }
        }
    }
}
