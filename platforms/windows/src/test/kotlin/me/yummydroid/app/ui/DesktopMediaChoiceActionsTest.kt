package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import me.yummydroid.app.DownloadEpisodeSelection
import me.yummydroid.app.R
import me.yummydroid.app.buildDownloadPlan
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.OpenSubtitleDownload
import me.yummydroid.app.data.OpenSubtitleMatch
import me.yummydroid.app.data.OpenSubtitlePage
import me.yummydroid.app.data.OpenSubtitleQuery
import me.yummydroid.app.data.OpenSubtitles
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant

class DesktopMediaChoiceActionsTest {
    @Test
    fun escapeLeavesTheKeyEditorAndResultsBeforeLeavingSubtitleSearch() {
        val service = SubtitleSearch()
        withSettingsWindow({ service.Dialog() }) {
            activate(R.string.open_subtitles_manage)
            assertTrue(shows(R.string.open_subtitles_forget))
            assertTrue(disabled(R.string.open_subtitles_save))
            press(Key.Escape)
            assertEquals(0, service.backs)
            assertTrue(shows(R.string.open_subtitles_privacy))
            assertTrue(service.queries.isEmpty())

            activate(R.string.ui_search)
            assertTrue(shows("Movie.srt"))
            press(Key.Escape)
            assertFalse(shows("Movie.srt"))
            assertTrue(shows(R.string.open_subtitles_manage))
            assertEquals(0, service.backs)
            press(Key.Escape)
            assertEquals(1, service.backs)
            assertEquals(listOf(OpenSubtitleQuery("Movie", "ru")), service.queries)
        }
    }

    @Test
    fun aViewerWithoutAKeyCanLeaveWithoutSearchingOrSaving() {
        val service = SubtitleSearch(configured = false)
        withSettingsWindow({ service.Dialog() }) {
            assertTrue(shows(R.string.open_subtitles_key_hint))
            assertFalse(shows(R.string.open_subtitles_forget))
            assertFalse(shows(R.string.ui_search))
            press(Key.Escape)
            assertEquals(1, service.backs)
            assertTrue(service.queries.isEmpty())
        }
    }

    @Test
    fun escapeCancelsTheOutstandingSearchAndReturnsToTracksOnce() {
        val service = SubtitleSearch(waitForCancellation = true)
        withSettingsWindow({ service.Dialog() }) {
            activate(R.string.ui_search)
            assertEquals(1, service.queries.size)
            assertTrue(disabled(R.string.ui_search))
            assertFalse(service.cancelled)
            press(Key.Escape)
            assertTrue(service.cancelled)
            assertEquals(1, service.backs)
            assertFalse(shows(R.string.open_subtitles_error))
        }
    }

    private class SubtitleSearch(
        private val configured: Boolean = true,
        private val waitForCancellation: Boolean = false,
    ) : OpenSubtitles {
        var backs = 0
        var cancelled = false
        val queries = mutableListOf<OpenSubtitleQuery>()

        @Composable
        fun Dialog() {
            OpenSubtitlesDialog<String>(
                service = this, initialTitle = "Movie", initialEpisode = "", initialLanguage = "ru", loadedId = null,
                decode = { _, _ -> throw AssertionError("Unexpected decode") },
                onSelect = { _, _, _ -> throw AssertionError("Unexpected subtitle change") },
                onBack = { backs++ },
            )
        }

        override fun hasKey() = configured
        override suspend fun saveKey(value: String) { throw AssertionError("Unexpected key save") }
        override suspend fun forgetKey() { throw AssertionError("Unexpected key removal") }
        override suspend fun download(fileId: Int): OpenSubtitleDownload = throw AssertionError("Unexpected download")

        override suspend fun search(query: OpenSubtitleQuery, page: Int): OpenSubtitlePage {
            assertEquals(1, page)
            queries += query
            if (waitForCancellation) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
            return OpenSubtitlePage(listOf(OpenSubtitleMatch(7, "Movie.srt", null, "ru", 5)), hasNext = false)
        }
    }

    @Test
    fun partialPlanExplainsEachSkippedEpisodeAndQueuesOnlyTheAvailableOnes() {
        val plan = DownloadChoice(available = setOf(1L, 3L))
        withSettingsWindow({ plan.Dialog() }) {
            assertTrue(shows(R.string.ui_to_queue))
            assertTrue(shows("2 серии · 1, 3"))
            assertTrue(shows(R.string.ui_total_episodes))
            assertTrue(shows("6"))
            assertTrue(shows(R.string.ui_already_downloaded))
            assertTrue(shows("1 · 2"))
            assertTrue(shows(R.string.ui_not_available_in_selected_voices))
            assertTrue(shows("1 · 4"))
            assertTrue(shows(R.string.ui_selected_quality_is_unavailable))
            assertTrue(shows("1 · 5"))
            assertTrue(shows(R.string.ui_excluded_by_ranges))
            assertTrue(shows("1 · 6"))
            assertTrue(plan.submissions.isEmpty())
            activate(R.string.ui_download)
            assertEquals(listOf(1L, 3L), plan.submissions.single())
            assertEquals(0, plan.dismissals)
        }
    }

    @Test
    fun emptyPlanDisablesSubmissionAndAllowsCancellation() {
        val plan = DownloadChoice(available = emptySet())
        withSettingsWindow({ plan.Dialog() }) {
            assertTrue(shows("0 серий"))
            assertTrue(disabled(R.string.ui_download))
            activate(R.string.ui_cancel)
            assertEquals(1, plan.dismissals)
            assertTrue(plan.submissions.isEmpty())
        }
    }

    private class DownloadChoice(available: Set<Long>) {
        val submissions = mutableListOf<List<Long>>()
        var dismissals = 0
        private val videos = (1..6).map { number ->
            VideoVariant(
                id = number.toLong(), animeId = 50L, player = "Studio", playerId = 7L,
                dubbing = if (number == 4) "Alternate" else "Original", episode = number.toString(),
                index = number, url = "https://media.invalid/$number.mp4", durationSeconds = null, views = 0L,
                localFiles = if (number == 2) listOf(OfflineVideoFile("saved.mp4", bytes = 100L, qualityTitle = "720p"))
                    else emptyList(),
            )
        }
        private val quality = PreferredQuality.P720
        private val voices = downloadVoiceChoices(videos, videos.first().groupKey, emptySet(), quality = quality)
        private val source = voices.first()
        private val result = buildDownloadPlan(
            animeId = 50L, animeTitle = "Series", videos = videos, acceptableQualities = listOf(quality),
            selectedVoiceKeys = setOf(source.key), voiceOrder = listOf(source.key), onlyMissing = true,
            episodeSelectionsByVoice = mapOf(source.key to DownloadEpisodeSelection(listOf(1..5))),
            canProvide = { video, requested -> video.id in available && requested == quality },
        )
        private val state = DownloadPlanDialogUiState(
            step = DownloadPlanStep.Episodes, voices = voices, providers = listOf(source),
            episodeRange = "1-5", onlyMissing = true, selectedQuality = quality, qualityOptions = listOf(quality),
            qualityError = null, retryAtMs = 0, planResult = result,
            grid = DownloadEpisodeGridSelection(source, checkNotNull(source.range("1-5")), invalidRange = false),
        )

        @Composable
        fun Dialog() {
            DownloadPlanDialogContent(state, DownloadPlanDialogUiActions(
                onDismiss = { dismissals++ }, onConfirm = { submissions.add(result.plan.items.map { it.videoId }) },
                onStepChange = {}, onOnlyMissingToggle = {}, onVoiceSelected = {}, onSourceSelected = {},
                onQualitySelected = {}, onRangeChange = {}, onEpisodesSelected = {}, retry = {},
            ))
        }
    }
}
