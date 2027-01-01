package me.yummydroid.app.ui

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.AppRoute
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.uiLanguage
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class TvEpisodeJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun offlineGuestCanCancelThenResumeTheFirstEpisodeWithTheRemote() {
        val first = VideoVariant(
            id = 301, animeId = 73, player = "Local", dubbing = "Voice", episode = "1",
            url = "", index = 0, durationSeconds = 1_440, views = 0, localPlaybackUrl = "file:///first.mp4",
        )
        val second = first.copy(id = 302, episode = "2", index = 1, localPlaybackUrl = "file:///second.mp4")
        val progress = PlaybackProgress(
            animeId = first.animeId, videoId = first.id, groupKey = first.groupKey, episode = first.episode,
            positionMs = 510_000, durationMs = 1_440_000, updatedAtMs = 1,
        )
        val state = YummyDroidUiState(
            route = AppRoute.Details(first.animeId), details = LoadState.Ready(focusTestDetails(first.animeId)),
            settings = AppSettings(interfaceMode = InterfaceMode.Television), forcedOfflineMode = true,
            videos = LoadState.Ready(listOf(first, second)), selectedVideoGroup = first.groupKey,
            playbackProgress = progress, playbackHistory = listOf(progress),
        )
        val launches = mutableListOf<Pair<Long, Long>>()
        lateinit var continueLabel: String
        lateinit var episodesLabel: String
        lateinit var firstLabel: String
        lateinit var secondLabel: String
        lateinit var resumeLabel: String
        compose.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(input) { input.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalInterfaceMode provides state.settings.interfaceMode,
                LocalUiLanguage provides state.settings.uiLanguage,
            ) {
                YummyDroidTheme {
                    continueLabel = uiText(R.string.ui_continue)
                    episodesLabel = uiText(R.string.ui_episodes)
                    firstLabel = first.localizedEpisodeTitle()
                    secondLabel = second.localizedEpisodeTitle()
                    resumeLabel = uiText(R.string.client_episode_resume, formatPlaybackTime(progress.positionMs))
                    DetailsScreenModern(
                        state = state, screenUiState = remember { DetailsScreenUiState() },
                        interactive = true, activeFocusRequestNonce = 1L,
                        onRefresh = { error("Offline title must not refresh") },
                        onOpenAnime = {}, onOpenLogin = {}, onTitleCatalog = { _, _ -> },
                        onSelectVideoGroup = {}, onPlayVideo = { error("Expected a resume position") },
                        onPlayVideoAt = { video, position -> launches += video.id to position },
                        onSelectAnimeListMark = {}, onToggleFavorite = {}, onSetAnimeRating = {},
                        onAddAnimeComment = {}, onToggleVideoSubscription = {},
                        onResolveSampledDownloadQualities = { _, _ -> emptyMap() }, onDownloadAllVideos = {},
                        onResetAnimeWatchProgress = {}, onRegisterModalInputActionHandler = {},
                    )
                }
            }
        }

        pressOn(compose.onNodeWithText(continueLabel), KeyEvent.KEYCODE_DPAD_RIGHT)
        pressOn(compose.onNodeWithContentDescription(episodesLabel), KeyEvent.KEYCODE_DPAD_CENTER)
        val row = compose.onNode(hasText(firstLabel) and hasClickAction())
        val resume = compose.onNodeWithText(resumeLabel)
        compose.onNodeWithText(secondLabel).assertIsDisplayed()
        pressOn(row, KeyEvent.KEYCODE_DPAD_CENTER)
        pressOn(resume, KeyEvent.KEYCODE_BACK)
        resume.assertDoesNotExist()
        compose.runOnIdle { assertTrue(launches.isEmpty()) }

        pressOn(row, KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertTrue(launches.isEmpty()) }
        pressOn(resume, KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(first.id to progress.positionMs), launches) }
    }

    private fun pressOn(target: SemanticsNodeInteraction, key: Int) {
        // The picker and resume prompt each receive keys through their own Android window.
        val root = target.fetchSemanticsNode().root as ViewRootForTest
        compose.waitUntil(5_000) { compose.runOnUiThread { root.view.hasWindowFocus() } }
        target.assertIsDisplayed().assertIsFocused()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(key)
        compose.waitForIdle()
    }
}
