package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import me.yummydroid.app.data.VideoVariant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class EpisodeDownloadIndicatorTest {
    @get:Rule val compose = createComposeRule()

    @Test fun indicatorFollowsDownloadedVariantsOfTheEpisode() {
        val video = VideoVariant(
            id = 1, animeId = 2, player = "Player", dubbing = "Voice", episode = "1180",
            url = "", index = 1180, durationSeconds = 1200, views = 1,
        )
        val variants = mutableStateOf(emptyList<VideoVariant>())
        lateinit var description: String
        compose.setContent {
            description = uiText(UiStringKey.AvailableOffline)
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                EpisodeCard(video, episodeViews = 1, downloadedVariants = variants.value, onClick = {})
            }
        }
        val indicator = compose.onNodeWithContentDescription(description, useUnmergedTree = true)
        indicator.assertDoesNotExist()
        compose.runOnIdle { variants.value = listOf(video.copy(localPlaybackUrl = "file:///episode.mp4")) }
        indicator.assertIsDisplayed()
        compose.onNodeWithText("OFF", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { variants.value = emptyList() }
        indicator.assertDoesNotExist()
    }
}
