package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.DownloadQueueSnapshot
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadTaskUi
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.downloadPlanTestVideo
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.watchHistoryAnime
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h568dp-mdpi")
class DownloadScreenUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun phonePlanPreservesRadioSelectionAndGivesTheRangeAndQualityFullTouchTargets() {
        val first = downloadPlanTestVideo(1, "CVH", "Voice A", "1", 720)
        val second = downloadPlanTestVideo(2, "CVH", "Voice A", "2", 1080).copy(playerId = first.playerId)
        val plans = mutableListOf<DownloadPlan>()
        val pending = CompletableDeferred<Unit>()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalInterfaceMode provides InterfaceMode.Phone,
            ) {
                DownloadScreenTheme {
                    DownloadPlanDialog(
                        first.animeId, "Anime", listOf(first, second), first, PreferredQuality.Auto,
                        onResolveSampledQualities = { voices, samples ->
                            val quality = if (samples.single().id == first.id) PreferredQuality.P720 else {
                                pending.await()
                                PreferredQuality.P1080
                            }
                            mapOf(voices.single() to if (quality == PreferredQuality.P720) listOf(quality, PreferredQuality.P480) else listOf(quality))
                        },
                        onConfirm = { plans += it },
                        onDismiss = {},
                    )
                }
            }
        }
        compose.onNode(hasSetTextAction()).assertHeightIsAtLeast(48.dp).performTextReplacement("1")
        compose.onNodeWithText("720p").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("1080p").assertDoesNotExist()
        compose.onNodeWithText("720p").assertHeightIsAtLeast(48.dp)
            .assertIsSelected().performClick()
        compose.onNode(hasSetTextAction() and hasText("1")).assertExists()
        compose.onNodeWithText("720p").performClick()
        compose.onNodeWithText("720p").assertIsSelected().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("Download") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Download").performClick()
        compose.runOnIdle {
            assertEquals(1L, plans.single().items.single().videoId)
            assertEquals(PreferredQuality.P720, plans.single().preferredQuality)
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("2")
        compose.onNodeWithText("Download").assertIsNotEnabled()
        compose.runOnIdle { pending.complete(Unit) }
        compose.onNodeWithText("Selected quality is unavailable").assertExists()
        compose.onNodeWithText("Download").assertIsNotEnabled()
        compose.onNodeWithText("720p").performClick()
        compose.onNodeWithText("720p").assertDoesNotExist()
        compose.onNodeWithText("1080p").assertIsNotSelected()
        compose.onNodeWithText("Best").assertDoesNotExist()
    }

    @Test
    fun phonePlanSeparatesVoicesFromSourcesAndRequiresTheNewQualityToBeConfirmed() {
        val first = downloadPlanTestVideo(1, "CVH", "Студия", "1", 720)
        val second = downloadPlanTestVideo(2, "Kodik", "Студия", "1", 1080)
        val other = downloadPlanTestVideo(3, "Kodik", "Перевод", "1", 1080)
        val plans = mutableListOf<DownloadPlan>()
        val sampled = mutableListOf<Long>()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalInterfaceMode provides InterfaceMode.Phone,
            ) {
                DownloadScreenTheme {
                    DownloadPlanDialog(
                        first.animeId, "Anime", listOf(first, second, other), first, PreferredQuality.P720,
                        onResolveSampledQualities = { voices, samples ->
                            val item = samples.single()
                            sampled += item.id
                            val quality = if (item.id == first.id) PreferredQuality.P720 else PreferredQuality.P1080
                            mapOf(voices.single() to listOf(quality))
                        },
                        onConfirm = { plans += it },
                        onDismiss = { error("Selecting a provider must keep the dialog open") },
                    )
                }
            }
        }
        compose.onNodeWithText("Студия").assertIsDisplayed().performClick()
        compose.onNodeWithText("CVH").assertDoesNotExist()
        compose.onNodeWithText("Kodik").assertDoesNotExist()
        compose.onNodeWithText("Перевод").assertIsDisplayed()
        compose.onNodeWithText("Студия").assertIsSelected().performClick()
        compose.onNodeWithText("CVH").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("CVH").assertIsSelected()
        compose.onNodeWithText("Kodik").assertIsNotSelected().performClick()
        compose.onNodeWithText("Selected quality is unavailable").assertExists()
        compose.onNodeWithText("Download").assertIsNotEnabled()
        compose.onNodeWithText("720p").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("1080p").assertIsNotSelected().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("Download") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Download").performClick()
        compose.runOnIdle {
            assertEquals(listOf(first.id, second.id), sampled.distinct())
            assertEquals(second.id, plans.single().items.single().videoId)
            assertEquals(PreferredQuality.P1080, plans.single().preferredQuality)
        }
    }

    private fun openPickerWithSavedEpisodes(language: ContentLanguage = ContentLanguage.English) {
        val videos = (1L..12L).map { id -> downloadPlanTestVideo(id, "CVH", "Voice A", id.toString(), 720).copy(playerId = 1) } +
            downloadPlanTestVideo(13, "CVH", "Voice B", "1", 720)
        val first = videos.first()
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides language,
            ) {
                DownloadScreenTheme {
                    DownloadPlanDialog(
                        first.animeId, "Anime", videos, first, PreferredQuality.Auto,
                        onResolveSampledQualities = { voices, _ -> voices.associateWith { listOf(PreferredQuality.P720) } },
                        onConfirm = { error("No download expected") },
                        onDismiss = { error("The picker should stay open") },
                        downloaded = setOf(1L, 4L),
                    )
                }
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun phonePlanFillsTheRowWithBothActionsBelowTheCount() {
        openPickerWithSavedEpisodes()
        compose.captureDialog("android-download-picker-phone")
        checkPlanFooter("Selected ·", "Cancel", "Download")
    }

    @Test
    @Config(qualifiers = "ru-rRU-w320dp-h760dp-port-mdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largePhoneLabelsKeepTheFullDownloadAndCancelActions() {
        openPickerWithSavedEpisodes(ContentLanguage.Russian)
        compose.captureDialog("android-download-picker-phone-large")
        checkPlanFooter("Выбрано", "Отмена", "Скачать")
    }

    @Test
    @Config(qualifiers = "ru-rRU-w360dp-h260dp-land-mdpi", fontScale = 1.6f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun shortPlanCanScrollToBothLargeActions() {
        openPickerWithSavedEpisodes(ContentLanguage.Russian)
        checkPlanFooter("Выбрано", "Отмена", "Скачать")
        compose.captureDialog("android-download-picker-short-large")
    }

    private fun checkPlanFooter(countLabel: String, cancelLabel: String, downloadLabel: String, inline: Boolean = false) {
        val footer = compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
                hasAnyDescendant(hasText(cancelLabel)),
            useUnmergedTree = true,
        ).getUnclippedBoundsInRoot()
        val count = compose.onNodeWithText(countLabel, substring = true).getUnclippedBoundsInRoot()
        val cancel = compose.onNodeWithText(cancelLabel).getUnclippedBoundsInRoot()
        val download = compose.onNodeWithText(downloadLabel).getUnclippedBoundsInRoot()
        assertEquals(footer.left, count.left)
        assertEquals(footer.right, download.right)
        if (inline) {
            assertTrue(count.right < cancel.left && count.bottom > cancel.top)
        } else {
            assertTrue(count.bottom < cancel.top)
            assertEquals(footer.left, cancel.left)
        }
        if (cancel.top == download.top) {
            assertTrue(cancel.right < download.left)
        } else {
            assertTrue(cancel.bottom < download.top)
            assertEquals(footer.right, cancel.right)
            assertEquals(footer.left, download.left)
        }
        for (label in listOf(cancelLabel, downloadLabel)) {
            val button = compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
            val layouts = mutableListOf<TextLayoutResult>()
            val text = compose.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                .getUnclippedBoundsInRoot()
            val layout = layouts.single()
            val width = layout.getLineRight(0) - layout.getLineLeft(0)
            val geometry = "'$label' text=$text button=$button footer=$footer size=${layout.size}px " +
                "paragraph=${layout.multiParagraph.width}×${layout.multiParagraph.height}px " +
                "constraints=${layout.layoutInput.constraints} overflow=${layout.hasVisualOverflow} " +
                "lines=${layout.lineCount} ellipsis=${layout.isLineEllipsized(0)} " +
                "line=${layout.getLineLeft(0)}..${layout.getLineRight(0)} " +
                "width=$width bottom=${layout.getLineBottom(0)} " +
                "glyphWidths=${label.indices.map { layout.getBoundingBox(it).width }}"
            assertEquals(1, layout.lineCount, geometry)
            assertFalse(layout.isLineEllipsized(0), geometry)
            assertEquals(label.length, layout.getLineEnd(0, visibleEnd = true), geometry)
            // A centered paragraph can be wider than its single line. Check the visible line
            // against the integer pixel size and the actual text node against its button.
            assertTrue(width - layout.size.width < 1f, geometry)
            assertTrue(layout.getLineBottom(0) - layout.size.height < 1f, geometry)
            assertTrue(text.left >= button.left && text.right <= button.right, geometry)
            assertTrue(text.top >= button.top && text.bottom <= button.bottom, geometry)
            assertTrue(button.top >= footer.top && button.bottom <= footer.bottom, geometry)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h260dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun minimumWindowKeepsEpisodesReachableAcrossPages() {
        openPickerWithSavedEpisodes()
        checkPlanFooter("Selected ·", "Cancel", "Download", inline = true)
        compose.captureDialog("android-download-picker-minimum")
        val list = compose.onNode(hasScrollToIndexAction()).assertHeightIsAtLeast(48.dp)
        val range = compose.onNode(hasSetTextAction()).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(range.bottom <= list.getUnclippedBoundsInRoot().bottom)
        fun episode(number: Int) = compose.onNodeWithText("Episode $number").also {
            list.performScrollToNode(hasText("Episode $number"))
            it.performScrollTo().assertIsDisplayed()
            assertTrue(it.fetchSemanticsNode().boundsInRoot.height >= 48f)
        }
        episode(3).performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Next").assertIsDisplayed().performClick()
        episode(5).performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Previous").assertIsDisplayed().performClick()
        episode(3).assertIsSelected()
        compose.captureDialog("android-download-picker-minimum-return")
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun shortPickerFitsTheMissingOnlyOptionAndFourCompleteRows() {
        openPickerWithSavedEpisodes()
        checkPlanFooter("Selected ·", "Cancel", "Download", inline = true)
        compose.captureDialog("android-download-picker-short")
        val field = compose.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        val all = compose.onNodeWithText("All available").assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        assertEquals(field.bottom - 4f, all.bottom, 1f)
        compose.onNodeWithText("Download missing episodes only").assertIsDisplayed()
        val footer = compose.onNodeWithText("Cancel").fetchSemanticsNode().boundsInRoot
        for (number in 1..12) {
            val bounds = compose.onNodeWithText("Episode $number").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.height >= 48f && bounds.bottom <= footer.top, "Episode $number is clipped at $bounds")
        }
        compose.onNodeWithText("Episode 12").performClick().assertIsSelected()
        compose.onNodeWithText("Episode 1").assertIsNotEnabled()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun phoneQueueControlsKeepTheirTouchTargetsAndDoNotOpenTheTitle() {
        val task = DownloadTaskUi(
            id = 42, animeId = 100, videoId = 1, title = "Series", episodeTitle = "Episode 1",
            state = DownloadTaskState.Running, progress = 0.42f, downloadedBytes = 598765432,
            totalBytes = 1398765432, bytesPerSecond = 3456789,
        )
        val current = mutableStateOf(task)
        val entries = mutableStateOf<LoadState<List<OfflineAnimeEntry>>>(LoadState.Ready(emptyList()))
        val events = mutableListOf<String>()
        val files = DownloadFileActions({ _, _, _ -> }, {}, { events += "refresh files" })
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalInterfaceMode provides InterfaceMode.Phone,
                LocalDownloadFileActions provides files,
            ) {
                DownloadScreenTheme {
                    DownloadsSection(
                        state = YummyDroidUiState(
                            homeSection = BrowseSection.Downloads,
                            offlineEntries = entries.value,
                            downloadQueue = DownloadQueueSnapshot(listOf(current.value)),
                        ),
                        focusCurrentRequestNonce = 0L,
                        onClearHistory = { events += "clear" },
                        onCancelDownload = { events += "cancel:$it" },
                        onPauseDownload = { events += "pause:$it" },
                        onResumeDownload = { events += "resume:$it" },
                        onOpenAnime = { events += "open:$it" },
                        onRetry = { events += "refresh network" },
                    )
                }
            }
        }
        fun tap(label: String) {
            compose.onNodeWithContentDescription(label).assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        }
        compose.onNodeWithText("43%", substring = true).assertIsDisplayed()
        compose.runOnIdle {
            current.value = task.copy(progress = 1f, downloadedBytes = task.totalBytes - 1)
        }
        compose.onNodeWithText("99%", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Clear").assertDoesNotExist()
        tap("Pause")
        compose.runOnIdle { current.value = task.copy(state = DownloadTaskState.Paused) }
        compose.onNodeWithContentDescription("Retry").assertDoesNotExist()
        compose.captureCatalogPage("phone-downloads-paused")
        val title = compose.onNodeWithText("Download queue")
        val queueTop = title.fetchSemanticsNode().boundsInRoot.top
        val rowTop = compose.onNodeWithText("Series", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        tap("Resume download")
        val reason = "The episode could not be saved. Check the remaining free space on the device, " +
            "remove unused downloads, then retry saving the episode."
        compose.runOnIdle { current.value = task.copy(state = DownloadTaskState.Failed, message = reason) }
        val layout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(reason, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        val text = layout.single()
        val lastLine = text.lineCount - 1
        assertTrue(lastLine >= 2, "The fixture must exercise more than two lines")
        assertEquals(reason.length, text.getLineEnd(lastLine))
        assertFalse(text.isLineEllipsized(lastLine))
        assertTrue(text.getLineBottom(lastLine) <= text.size.height + 1f, "Clipped error message: $text")
        compose.onNodeWithContentDescription("Resume download").assertDoesNotExist()
        compose.captureCatalogPage("phone-downloads-failed")
        assertEquals(queueTop, title.fetchSemanticsNode().boundsInRoot.top)
        assertEquals(rowTop, compose.onNodeWithText("Series", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top)
        tap("Retry")
        tap("Cancel download")
        compose.onNodeWithText("Clear").performClick()
        compose.runOnIdle { assertEquals(listOf("pause:42", "resume:42", "resume:42", "cancel:42", "clear"), events) }
        compose.runOnIdle { entries.value = LoadState.Error("Unavailable files") }
        compose.onNodeWithText("Retry").performClick()
        compose.runOnIdle { assertEquals("refresh files", events.last()) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun phoneStorageOpensTheDownloadedFilesWithExportAndConfirmedDeletion() {
        val anime = watchHistoryAnime(100)
        val details = AnimeDetails(
            id = anime.id, title = anime.title, otherTitles = emptyList(), description = "", posterUrl = "",
            backdropUrl = null, year = null, rating = null, views = 0, status = "", type = "", minAge = "",
            genreTags = emptyList(), genres = emptyList(), episodeSummary = "", episodeAired = 1, episodeCount = 1,
            nextEpisodeText = "", durationSeconds = 0, ratingDetails = RatingDetails(), studios = emptyList(),
            creators = emptyList(), original = "", commentsCount = 0, listsCount = 0, translations = emptyList(),
            relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = emptyList(),
        )
        val video = downloadPlanTestVideo(5, "CVH", "Voice", "1", 720).copy(
            localPlaybackUrl = "file:///offline/episode.mp4", localBytes = 900000,
        )
        val entry = OfflineAnimeEntry(anime, details, listOf(video), updatedAtMs = 0)
        val events = mutableListOf<String>()
        val files = DownloadFileActions(
            deleteVideo = { animeId, videoId, url -> events += "$animeId/$videoId/$url" },
            deleteAnime = { events += "delete:$it" },
            refresh = {},
            openSaved = { events += "saved:${it.anime.id}:${it.downloadedVideos.single().id}" },
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalInterfaceMode provides InterfaceMode.Phone,
                LocalDownloadFileActions provides files,
            ) {
                DownloadScreenTheme {
                    DownloadsSection(
                        state = YummyDroidUiState(
                            homeSection = BrowseSection.Downloads, offlineEntries = LoadState.Ready(listOf(entry)),
                        ),
                        focusCurrentRequestNonce = 0L, onClearHistory = {}, onCancelDownload = {},
                        onPauseDownload = {}, onResumeDownload = {}, onOpenAnime = {}, onRetry = {},
                    )
                }
            }
        }
        compose.onNodeWithText(anime.title).performClick()
        compose.runOnIdle {
            assertEquals("saved:100:5", events.single())
            events.clear()
        }
        compose.onNodeWithText("Storage").performClick()
        compose.onNodeWithContentDescription("Export to MP4", substring = true).assertIsDisplayed()
        compose.captureCatalogPage("phone-downloads-storage", dialog = true)
        compose.onNodeWithContentDescription("Delete episode").performClick()
        compose.runOnIdle { assertEquals(emptyList(), events) }
        compose.captureCatalogPage("phone-downloads-delete-confirm", dialog = true)
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle { assertEquals(listOf("100/5/file:///offline/episode.mp4"), events) }
    }

    @Composable
    private fun DownloadScreenTheme(content: @Composable () -> Unit) {
        YummyDroidTheme {
            AppAppearanceTheme(AppAppearance.Classic) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    content = content,
                )
            }
        }
    }
}
