package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.watchHistoryProgress
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class EpisodeWatchedBadgeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun offlineCardReevaluatesTheSameProgressWhenTheThresholdChanges() {
        val video = VideoVariant(
            id = 2, animeId = 1, player = "CVH", dubbing = "Voice", episode = "1",
            url = "", index = 1, durationSeconds = 120, views = 0, localPlaybackUrl = "file:///episode.mp4",
        )
        val saved = watchHistoryProgress(1, 2, "1", 108_000, 120_000, 1)
        val threshold = mutableStateOf<WatchedPolicy>(WatchedPolicy.Percent())
        lateinit var watched: String
        lateinit var downloaded: String
        compose.setContent {
            watched = uiText(UiStringKey.Watched)
            downloaded = uiText(UiStringKey.AvailableOffline)
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalWatchedPolicy provides threshold.value,
            ) {
                EpisodeCard(video, episodeViews = 1, watchProgress = saved, onClick = {})
            }
        }
        val badge = compose.onNodeWithContentDescription(watched, useUnmergedTree = true)
        badge.assertDoesNotExist()
        compose.runOnIdle { threshold.value = WatchedPolicy.Percent(85) }
        badge.assertIsDisplayed()
        compose.onNodeWithContentDescription(downloaded, useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { threshold.value = WatchedPolicy.Percent(100) }
        badge.assertDoesNotExist()
        compose.runOnIdle { threshold.value = WatchedPolicy.RemainingTime(shortSeconds = 15) }
        badge.assertIsDisplayed()
        compose.runOnIdle { threshold.value = WatchedPolicy.RemainingTime(shortSeconds = 10) }
        badge.assertDoesNotExist()
    }
}
