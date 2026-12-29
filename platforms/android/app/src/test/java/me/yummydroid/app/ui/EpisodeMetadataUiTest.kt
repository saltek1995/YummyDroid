package me.yummydroid.app.ui

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import me.yummydroid.app.R
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceTitle
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.watchHistoryProgress
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class EpisodeMetadataUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun compactCardRetainsFallbackVoiceBothBadgesAndLongPressActions() {
        val video = VideoVariant(
            id = 2, animeId = 1, player = "CVH", dubbing = "A voice with a very long studio and contributor name",
            episode = "1181", url = "", index = 1181, durationSeconds = 120, views = 0,
            localPlaybackUrl = "file:///episode.mp4",
        )
        val progress = watchHistoryProgress(1, 2, video.episode, 120_000, 120_000, 1)
        val actions = mutableListOf<String>()
        lateinit var fallback: String
        lateinit var watched: String
        lateinit var downloaded: String
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    fallback = uiText(R.string.ux_fallback_voice, video.matchingVoiceTitle)
                    watched = uiText(UiStringKey.Watched)
                    downloaded = uiText(UiStringKey.AvailableOffline)
                    EpisodeCard(
                        video, 0, Modifier.width(160.dp), watchProgress = progress, downloadedVariants = emptyList(),
                        onClick = { actions += "play" }, onMore = { actions += "menu" },
                        compact = true, selected = true, fallbackVoice = true,
                    )
                }
            }
        }
        compose.onNodeWithText(fallback, useUnmergedTree = true).assertIsDisplayed()
        for (description in listOf(watched, downloaded)) {
            compose.onNodeWithContentDescription(description, useUnmergedTree = true).assertIsDisplayed()
        }
        val card = compose.onNodeWithText("Episode 1181").assertIsSelected().assertHeightIsAtLeast(48.dp)
        card.performSemanticsAction(SemanticsActions.OnLongClick)
        card.performClick()
        compose.runOnIdle { assertEquals(listOf("menu", "play"), actions) }
    }

    @Test
    fun narrowCardShowsLocalizedKindAlongsideExistingIndicatorsAndKeepsTheOriginalAction() {
        val video = VideoVariant(
            id = 2, animeId = 1, player = "Special", dubbing = "Filler", episode = "12 [рекап]",
            url = "", index = 3, durationSeconds = 120, views = 0, localPlaybackUrl = "file:///episode.mp4",
        )
        val saved = watchHistoryProgress(1, 2, video.episode, 120_000, 120_000, 1)
        val current = mutableStateOf(video)
        var selected: VideoVariant? = null
        lateinit var watched: String
        lateinit var downloaded: String
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    watched = uiText(UiStringKey.Watched)
                    downloaded = uiText(UiStringKey.AvailableOffline)
                    EpisodeCard(
                        current.value, 0, Modifier.width(148.dp), watchProgress = saved, compact = true,
                        onClick = { error("Menu triggered playback") }, onMore = { selected = current.value },
                    )
                }
            }
        }
        compose.onNodeWithText("12", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Recap", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription(watched, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription(downloaded, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("12").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.runOnIdle {
            assertEquals(video, selected)
            current.value = video.copy(episode = "12.5")
        }
        compose.onNodeWithText("Episode 12.5", useUnmergedTree = true).assertIsDisplayed()
        listOf("Recap", "Special", "Filler").forEach {
            compose.onNodeWithText(it, useUnmergedTree = true).assertDoesNotExist()
        }
    }
}
