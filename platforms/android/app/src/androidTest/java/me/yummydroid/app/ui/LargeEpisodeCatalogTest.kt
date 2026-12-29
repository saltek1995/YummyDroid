package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import me.yummydroid.app.R
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LargeEpisodeCatalogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun jumpToLastEpisodePlaysSelectedVoiceWithoutOpeningIntermediatePages() {
        val videos = (1..1000).flatMap { number ->
            (0..5).map { variant ->
                VideoVariant(
                    id = number * 10L + variant, animeId = 1L, player = "Player ${variant % 3}",
                    dubbing = "Studio ${variant / 3}", episode = number.toString(), index = number,
                    url = "", durationSeconds = 1200, views = 10,
                )
            }
        }
        var played: VideoVariant? = null
        lateinit var previous: String
        lateinit var next: String
        lateinit var jump: String
        lateinit var first: String
        lateinit var last: String
        compose.setContent {
            val controller = remember { AppNavigationController() }
            CompositionLocalProvider(LocalAppNavigationController provides controller) {
                YummyDroidTheme {
                    previous = uiText(UiStringKey.Previous)
                    next = uiText(UiStringKey.Next6ff11d)
                    jump = uiText(R.string.ux_jump_episode)
                    first = videos.first().localizedEpisodeTitle()
                    last = videos.last().localizedEpisodeTitle()
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ClientEpisodePicker(
                            catalog = remember(videos) { EpisodeCatalog(videos) }, selectedGroup = videos.last().groupKey,
                            onSelectGroup = {}, onPlayVideo = { played = it },
                            onPlayVideoWithResumeChoice = { _, _ -> error("No history") },
                            forcedOfflineMode = false,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(first).assertExists()
        compose.onNodeWithText(last).assertDoesNotExist()
        val back = compose.onNodeWithContentDescription(previous).assertIsNotEnabled()
        val forward = compose.onNodeWithContentDescription(next).assertIsEnabled()
        val control = compose.onNodeWithContentDescription(jump)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHasClickAction().assertHeightIsAtLeast(48.dp)
        val center = control.getUnclippedBoundsInRoot()
        assertEquals(1f, (center.left - back.getUnclippedBoundsInRoot().right).value, 0.6f)
        assertEquals(1f, (forward.getUnclippedBoundsInRoot().left - center.right).value, 0.6f)
        control.performClick()
        val input = compose.onNode(hasSetTextAction())
        input.performTextReplacement("1000")
        input.performImeAction()
        compose.waitForIdle()
        back.assertIsEnabled()
        forward.assertIsNotEnabled()
        compose.onNodeWithText(last).performClick()
        compose.runOnIdle { assertEquals(videos.last(), played) }
    }
}
