package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import kotlin.test.assertEquals
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w960dp-h540dp-land-television-mdpi")
class VoicePickerTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun movingFocusKeepsTheCurrentVoiceUntilASelectionClosesThePicker() {
        val north = VideoVariant(
            id = 1, animeId = 12, player = "CVH", dubbing = "North", episode = "1",
            url = "https://example.test/1", index = 1, durationSeconds = null, views = 0,
        )
        val south = north.copy(id = 2, dubbing = "South", episode = "1107")
        val voices = EpisodeCatalog(listOf(
            north, south, north.copy(id = 3, player = "Kodik", episode = "1.0"),
            north.copy(id = 4, player = "Kodik", episode = "2"),
            south.copy(id = 5, player = "Kodik", episode = "1108"),
            south.copy(id = 6, player = "Kodik", episode = "1110"),
        )).voices
        val events = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalViewerId provides 7L,
            ) {
                YummyDroidTheme {
                    VoicePickerDialog(
                        voices, north.downloadPlanVoiceKey,
                        onSelected = { events += it },
                        onDismiss = { events += "dismiss" },
                    )
                }
            }
        }

        // The picker owns a separate window. Give it the focus and input mode of a remote user.
        compose.runOnIdle {
            val decor = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        compose.onNodeWithText("2 episodes").assertExists()
        compose.onNodeWithText("3 episodes · 1107-1108, 1110").assertExists()
        compose.onNodeWithText("Kodik", substring = true).assertDoesNotExist()
        compose.onNodeWithText("CVH", substring = true).assertDoesNotExist()
        val row = compose.onNodeWithText("North")
        row.performSemanticsAction(SemanticsActions.RequestFocus)
        row.assertIsFocused().performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
        compose.onNodeWithText("South").assertIsFocused()
        row.assertIsSelected()
        compose.runOnIdle { assertEquals(emptyList(), events) }
        compose.onNodeWithText("South").performClick()
        compose.runOnIdle { assertEquals(listOf(south.downloadPlanVoiceKey, "dismiss"), events) }
    }
}
