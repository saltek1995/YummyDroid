package me.yummydroid.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.playbackSourceVideo
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.watchHistoryAnime
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h568dp-port-mdpi")
class DialogGeometryRegressionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun phoneEpisodePanelStaysInPlaceOnTheLastPage() = checkEpisodePaging()

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    fun wideEpisodePanelStaysInPlaceOnTheLastPage() = checkEpisodePaging()

    @Test
    fun phoneLibraryPageStaysInPlaceAcrossTabStates() = checkLibraryTabs()

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    fun wideLibraryPageStaysInPlaceAcrossTabStates() = checkLibraryTabs()

    private fun checkEpisodePaging() {
        // 240 is divisible by every supported page size, leaving one long title on the last page.
        val finale = "241 The long journey home beyond the islands at the far end of the summer sea"
        val videos = (1..241).map { number ->
            playbackSourceVideo(number.toLong(), "Fixture", number, "").copy(
                episode = if (number == 241) finale else number.toString(),
                localPlaybackUrl = "file:///episode-$number.mp4",
            )
        }
        val catalog = EpisodeCatalog(videos)
        val resume = videos[239]
        showContent {
            ShelfDialog(
                maxPanelWidth = 920.dp, paneTitle = "Episodes", onDismissRequest = {},
                scrollBody = true, confirmButton = null,
                text = {
                    ClientEpisodePicker(
                        catalog, resume.groupKey, initialEpisode = resume, inDialog = true,
                        modifier = Modifier.fillMaxWidth(), forcedOfflineMode = true,
                        onSelectGroup = {}, onPlayVideo = {}, onPlayVideoWithResumeChoice = { _, _ -> },
                    )
                },
            )
        }
        val selected = compose.onNodeWithText("Episode 240").assertIsDisplayed().assertIsSelected()
        val bounds = panelBounds("Episodes")
        val jump = compose.onNodeWithContentDescription("Go to episode")
        val jumpBounds = jump.assertIsDisplayed().getUnclippedBoundsInRoot()
        compose.mainClock.autoAdvance = false
        fun changePage(direction: String) {
            compose.onNodeWithContentDescription(direction).performClick()
            for (elapsed in listOf(96L, 800L)) {
                compose.mainClock.advanceTimeBy(elapsed)
                assertEquals(bounds, panelBounds("Episodes"), direction)
                assertEquals(jumpBounds, jump.getUnclippedBoundsInRoot(), direction)
            }
        }
        changePage("Next")
        compose.onNodeWithText("Episode $finale").assertIsDisplayed()
        compose.onNodeWithContentDescription("Next").assertIsNotEnabled()
        changePage("Previous")
        selected.assertIsDisplayed().assertIsSelected()
        compose.mainClock.autoAdvance = true
    }

    private fun checkLibraryTabs() {
        val watching = CompletableDeferred<Unit>()
        val favorite = watchHistoryAnime(31).copy(title = "The silent lighthouse beyond the mountains of a distant island")
        showContent {
            LibraryDialog(
                state = remember { YummyDroidUiState() },
                loadPage = { filters, _, _ ->
                    val rows = when {
                        filters.userMarks.size > 1 -> (1L..30L).map(::watchHistoryAnime)
                        filters.userMarks == setOf("4") -> listOf(favorite)
                        else -> {
                            watching.await()
                            emptyList()
                        }
                    }
                    RepositoryContent(rows, page = AnimePageCursor(rows.size, false))
                },
                onOpenAnime = {}, onDismiss = {},
            )
        }
        compose.onNodeWithText("Anime 1").assertIsDisplayed()
        val page = compose.assertCatalogPage("Library")
        val bounds = page.getUnclippedBoundsInRoot()
        assertEquals(compose.onRoot().getUnclippedBoundsInRoot(), bounds)
        fun select(tab: String) {
            compose.onNodeWithText(tab).performScrollTo().performClick().assertIsSelected()
            assertEquals(bounds, page.getUnclippedBoundsInRoot(), tab)
        }
        select("Watching")
        compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate),
        ).assertIsDisplayed()
        compose.runOnIdle { watching.complete(Unit) }
        compose.onNodeWithText("This list is empty.").assertIsDisplayed()
        assertEquals(bounds, page.getUnclippedBoundsInRoot(), "Empty tab")
        select("Favorites")
        compose.onNodeWithText(favorite.title).assertIsDisplayed()
        select("All")
        compose.onNodeWithText("Anime 1").assertIsDisplayed()
    }

    // The title belongs to ShelfDialog's Surface. The window alone can mask a moving panel.
    private fun panelBounds(title: String) =
        compose.onNode(hasDialogTitle(title)).assertIsDisplayed().getUnclippedBoundsInRoot()

    private fun showContent(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme { content() }
            }
        }
    }
}
