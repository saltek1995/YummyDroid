package me.yummydroid.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.playbackSourceVideo
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-port-mdpi")
class EpisodeDialogStabilityTest {
    @get:Rule val compose = createComposeRule()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun compactVoiceLabelShowsTheEpisodeCountAtLargeFontSize() {
        val videos = (1..12).map { number ->
            playbackSourceVideo(number.toLong(), "CVH", number, "").copy(
                episode = number.toString(), dubbing = "Морской бриз",
            )
        }
        val catalog = EpisodeCatalog(videos)
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.Russian,
                LocalDensity provides Density(LocalDensity.current.density, 1.4f),
            ) {
                YummyDroidTheme {
                    // Content width of a 320 dp phone after the dialog margin and insets.
                    ClientEpisodePicker(
                        catalog, videos.first().groupKey, inDialog = true, modifier = Modifier.width(268.dp),
                        onSelectGroup = {}, onPlayVideo = {}, onPlayVideoWithResumeChoice = { _, _ -> },
                        forcedOfflineMode = false,
                    )
                }
            }
        }
        val label = "Морской бриз · 12 серий"
        val layouts = mutableListOf<TextLayoutResult>()
        val voice = compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed().assertHasNoClickAction()
        voice.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val text = layouts.single()
        assertTrue(!text.hasVisualOverflow && !text.isLineEllipsized(text.lineCount - 1))
        assertEquals(label.length, text.getLineEnd(text.lineCount - 1))
        val bounds = voice.getUnclippedBoundsInRoot()
        assertTrue(bounds.right <= compose.onNodeWithText("Все (12)").getUnclippedBoundsInRoot().left)
        assertTrue(bounds.bottom <= compose.onNodeWithText("Серия 1").getUnclippedBoundsInRoot().top)
    }

    @Test
    fun unavailableSourceWaitsForAnExplicitEpisodeChoice() {
        val pinned = playbackSourceVideo(1, "Alloha", 1, "https://first.test/1").copy(episode = "1")
        val other = playbackSourceVideo(2, "Kodik", 2, "https://second.test/2").copy(episode = "2")
        val catalog = EpisodeCatalog(listOf(pinned, other))
        val selected = mutableListOf<String>()
        val played = mutableListOf<Long>()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.Russian,
            ) {
                YummyDroidTheme {
                    ClientTitleEpisodeDialog(
                        episodes = ClientTitleEpisodes(
                            catalog, pinned.groupKey, null, emptyList(),
                            onPlay = { video, _ -> played += video.id }, onSelect = { selected += it },
                        ),
                        offline = false, onDismiss = {}, beforePlay = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Серия 2").performClick()
        compose.runOnIdle {
            assertTrue(selected.isEmpty())
            assertTrue(played.isEmpty())
        }
        compose.onNodeWithText("AniLibria · Kodik").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(other.groupKey), selected)
            assertEquals(listOf(other.id), played)
        }
    }

    @Test
    fun failureWrapsItsContentEvenWhenRetryFailsAgain() {
        val failure = mutableStateOf<String?>("Ошибка загрузки")
        showEpisodeFailure({ failure.value }) { failure.value = null }
        val dialog = compose.onNode(isDialog())
        val retry = compose.onNodeWithText("Повторить").assertIsDisplayed()
        val bottom = retry.getUnclippedBoundsInRoot().bottom
        assertTrue(dialog.getUnclippedBoundsInRoot().bottom - bottom in 0.dp..16.dp)
        val compact = dialog.fetchSemanticsNode().size
        retry.performClick()
        compose.onNodeWithText("Ошибка загрузки").assertDoesNotExist()
        val reserved = dialog.fetchSemanticsNode().size
        assertEquals(420, reserved.height)
        compose.runOnIdle { failure.value = "Повторная ошибка" }
        retry.assertIsDisplayed()
        assertEquals(compact, dialog.fetchSemanticsNode().size)
    }

    @Test
    fun failureAfterLoadingReleasesTheGridSpace() {
        val failure = mutableStateOf<String?>(null)
        showEpisodeFailure({ failure.value }) { failure.value = null }
        val dialog = compose.onNode(isDialog())
        assertEquals(420, dialog.fetchSemanticsNode().size.height)
        compose.runOnIdle { failure.value = "Ошибка загрузки" }
        val retry = compose.onNodeWithText("Повторить").assertIsDisplayed()
        val message = compose.onNodeWithText("Ошибка загрузки").assertIsDisplayed()
        val panel = dialog.getUnclippedBoundsInRoot()
        assertTrue(message.getUnclippedBoundsInRoot().top - panel.top in 0.dp..16.dp)
        assertTrue(panel.bottom - retry.getUnclippedBoundsInRoot().bottom in 0.dp..16.dp)
        retry.performClick()
        assertEquals(420, dialog.fetchSemanticsNode().size.height)
    }

    @Test
    @Config(qualifiers = "w360dp-h260dp-land-mdpi")
    fun longErrorAndRetryShareOneScrollableViewportInShortWindows() {
        val message = (1..20).joinToString("\n") { "Ошибка загрузки $it" }
        var retries = 0
        showEpisodeFailure({ message }) { retries++ }
        val text = compose.onNodeWithText(message).getUnclippedBoundsInRoot()
        assertTrue(text.bottom - text.top > 260.dp)
        compose.onNodeWithText("Повторить").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    private fun showEpisodeFailure(message: () -> String?, retry: () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.Russian,
            ) {
                YummyDroidTheme {
                    ClientTitleEpisodeDialog(
                        episodes = ClientTitleEpisodes(
                            catalog = null, selectedGroup = null, resume = null, history = emptyList(),
                            onPlay = { _, _ -> }, onSelect = {}, failure = message(), retry = retry,
                        ),
                        offline = false, onDismiss = {}, beforePlay = {},
                    )
                }
            }
        }
    }

    @Test
    fun opensOnResumeAndKeepsControlsInPlaceWhenPagingToOneLastEpisodeAndBack() {
        // 1,200 fills an exact number of pages at every supported column count.
        val videos = (1..1201).map { number ->
            playbackSourceVideo(number.toLong(), "CVH", number, "").copy(
                episode = number.toString(), localPlaybackUrl = "file:///episode-${number}.mp4",
            )
        }
        val catalog = EpisodeCatalog(videos)
        val resume = videos[1199]
        val sizes = mutableSetOf<IntSize>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    ShelfDialog(
                        maxPanelWidth = 920.dp, paneTitle = "Episodes", onDismissRequest = {},
                        scrollBody = true, confirmButton = null,
                        text = {
                            ClientEpisodePicker(
                                catalog, resume.groupKey, initialEpisode = resume, inDialog = true,
                                modifier = Modifier.fillMaxWidth().onSizeChanged { sizes += it },
                                onSelectGroup = {}, onPlayVideo = {}, onPlayVideoWithResumeChoice = { _, _ -> },
                                forcedOfflineMode = true,
                            )
                        },
                    )
                }
            }
        }

        compose.mainClock.advanceTimeByFrame()
        val selected = compose.onNodeWithText("Episode 1200")
        selected.assertIsDisplayed().assertIsSelected()
        // Opening should only change opacity. Check the same bounds after the fade and during page transitions.
        compose.mainClock.advanceTimeBy(600)
        val dialog = compose.onNode(isDialog())
        val filter = compose.onNodeWithText("All (1201)")
        val jump = compose.onNodeWithContentDescription("Go to episode")
        val dialogSize = dialog.fetchSemanticsNode().size
        val filterTop = filter.assertIsDisplayed().getUnclippedBoundsInRoot().top
        val jumpTop = jump.assertIsDisplayed().getUnclippedBoundsInRoot().top
        fun checkLayout() {
            assertEquals(dialogSize, dialog.fetchSemanticsNode().size)
            assertEquals(filterTop, filter.getUnclippedBoundsInRoot().top)
            assertEquals(jumpTop, jump.getUnclippedBoundsInRoot().top)
            assertEquals(1, sizes.size, "Measured picker sizes: $sizes")
        }

        fun changePage(button: String) {
            compose.onNodeWithContentDescription(button).performClick()
            compose.mainClock.advanceTimeBy(96)
            checkLayout()
            compose.mainClock.advanceTimeBy(1000)
            checkLayout()
        }

        checkLayout()
        changePage("Next")
        compose.onNodeWithText("Episode 1201").assertIsDisplayed()
        compose.onNodeWithContentDescription("Next").assertIsNotEnabled()
        changePage("Previous")
        selected.assertIsDisplayed().assertIsSelected()
        compose.mainClock.autoAdvance = true
    }
}
