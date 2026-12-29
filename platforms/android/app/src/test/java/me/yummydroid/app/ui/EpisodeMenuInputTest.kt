package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.playbackSourceVideo
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.watchHistoryProgress
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class EpisodeMenuInputTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun longClickAndRemoteMenuDoNotStartPlaybackOrNeedAnExtraButton() {
        val video = playbackSourceVideo(5, "CVH", 5, "")
        val actions = mutableListOf<String>()
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    EpisodeCard(video, 0, onClick = { actions += "play" }, onMore = { actions += "menu" })
                }
            }
        }
        val card = compose.onNodeWithText("Episode 5")
        compose.onNodeWithContentDescription("Actions for episode 5").assertDoesNotExist()
        assertEquals("Actions for episode 5", card.fetchSemanticsNode().config[SemanticsActions.OnLongClick].label)
        card.performSemanticsAction(SemanticsActions.RequestFocus)
        for (key in listOf(Key.F10, Key.Menu, Key.ButtonY)) {
            card.assertIsFocused().performKeyInput {
                keyDown(key)
                advanceEventTime(800)
                keyUp(key)
            }
        }
        compose.runOnIdle { assertEquals(listOf("menu", "menu", "menu"), actions) }
        card.performSemanticsAction(SemanticsActions.OnLongClick)
        card.performClick()
        compose.runOnIdle { assertEquals(listOf("menu", "menu", "menu", "menu", "play"), actions) }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    fun phonePrioritizesJumpAndPlaybackOverResumeAcrossVoiceChangesAndRestoration() {
        val videos = (1..1181).flatMap { number ->
            val base = playbackSourceVideo(2L * number, "CVH", number, "")
                .copy(episode = number.toString(), dubbing = "North")
            listOf(base, base.copy(id = base.id + 1, dubbing = "South"))
        }
        val catalog = EpisodeCatalog(videos)
        val group = mutableStateOf(videos.first().groupKey)
        val played = mutableListOf<VideoVariant>()
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ClientEpisodePicker(
                            catalog, group.value, initialEpisode = videos.last(),
                            onSelectGroup = { group.value = it },
                            onPlayVideo = { played += it },
                            onPlayVideoWithResumeChoice = { _, _ -> error("No history") },
                            forcedOfflineMode = false,
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("Episode 1181").assertIsSelected()
        compose.onNodeWithText("All (1181)").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("Go to episode").performScrollTo().performClick()
        val input = compose.onNode(hasSetTextAction())
        val missing = compose.onNodeWithText("Episode not found")
        missing.assertDoesNotExist()
        input.performTextReplacement("1182")
        missing.assertIsDisplayed()
        input.performImeAction()
        missing.assertIsDisplayed()
        input.performTextReplacement("")
        missing.assertDoesNotExist()
        input.performTextReplacement("777")
        missing.assertDoesNotExist()
        input.performImeAction()
        compose.onNodeWithText("Episode 777").assertIsSelected()
        compose.onNodeWithText("North", substring = true).assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        compose.onNodeWithText("South").performClick()
        compose.onNodeWithText("Episode 777").assertIsSelected()
        compose.onNodeWithText("Episode 778").assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Episode 778").assertIsSelected()
        compose.runOnIdle {
            assertEquals(listOf(videos.single { it.episode == "778" && it.dubbing == "South" }), played)
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun remoteCanReachFilterAndUnwatchedListCanRecoverWhenItBecomesEmpty() {
        val first = playbackSourceVideo(5, "CVH", 5, "")
        val second = first.copy(id = 6, episode = "6", index = 6)
        val catalog = EpisodeCatalog(listOf(first, second))
        val watched = watchHistoryProgress(
            first.animeId, 5, "5", positionMs = 1_000, durationMs = 1_000, updatedAtMs = 1,
        ).copy(groupKey = first.groupKey)
        val history = mutableStateOf(listOf(watched))
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalWatchedPolicy provides WatchedPolicy.Percent(100),
            ) {
                YummyDroidTheme {
                    ClientEpisodePicker(
                        catalog, first.groupKey, playbackHistory = history.value, onSelectGroup = {},
                        onPlayVideo = { error("Unexpected playback") },
                        onPlayVideoWithResumeChoice = { _, _ -> error("Unexpected playback") },
                        forcedOfflineMode = false,
                    )
                }
            }
        }
        val last = compose.onNodeWithText("Episode 6")
        last.performSemanticsAction(SemanticsActions.RequestFocus)
        last.assertIsFocused().performKeyInput { keyDown(Key.DirectionUp); keyUp(Key.DirectionUp) }
        compose.onNodeWithText("All (2) · 5-6").assertIsFocused().performClick()
        compose.onNodeWithText("Watched (1) · 5").assertIsDisplayed()
        compose.onNodeWithText("Unwatched (1) · 6").performClick()
        compose.onNodeWithText("Episode 5").assertDoesNotExist()
        last.assertIsDisplayed()
        compose.runOnIdle { history.value = listOf(watched, watched.copy(videoId = 6, episode = "6")) }
        compose.onNodeWithText("All episodes watched.").assertIsDisplayed()
        compose.onNodeWithText("Show all episodes").performClick()
        compose.onNodeWithText("Episode 5").assertIsDisplayed()
        last.assertIsDisplayed()
    }
}
