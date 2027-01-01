package me.yummydroid.app.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.DownloadSourceCoolingDown
import me.yummydroid.app.data.OfflineTitle
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.UnsupportedDownloadFormat
import me.yummydroid.app.data.VideoVariant

class DesktopSelectionEdgesTest {
    @Test
    fun refreshingAnOpenQualityListShowsProgressAndRetriesTheReplacementVideo() {
        val answer = CompletableDeferred<Unit>()
        val picker = Picker(listOf(video(1))) { sample, attempt ->
            if (attempt == 2) {
                answer.await()
                throw IOException("Unreachable")
            }
            if (sample.id == 1L) listOf(PreferredQuality.P720, PreferredQuality.P480)
            else listOf(PreferredQuality.P1080, PreferredQuality.P720)
        }
        withSettingsWindow({ picker.Dialog() }) {
            choose("720p")
            assertTrue(shows("480p"))
            picker.videos = listOf(video(2))
            settle()
            assertTrue(shows(R.string.ui_checking_available_quality))
            assertFalse(shows("480p"))
            assertFalse(shows(R.string.ui_retry))
            answer.complete(Unit)
            settle()
            assertTrue(shows(R.string.ui_some_sources_did_not_respond))
            activate(R.string.ui_retry)
            assertEquals(listOf(1L, 2L, 2L), picker.samples)
            assertFalse(shows(R.string.ui_some_sources_did_not_respond))
            choose("1080p")
            submitPlan()
            val item = picker.plans.single().items.single()
            assertEquals(2L, item.videoId)
            assertEquals(PreferredQuality.P1080.name, item.qualityName)
        }
    }

    @Test
    fun unsupportedFormatAndProviderCooldownHaveDifferentRetryRules() {
        val picker = Picker(listOf(video(1))) { _, attempt ->
            if (attempt == 1) throw UnsupportedDownloadFormat()
            throw DownloadSourceCoolingDown(System.currentTimeMillis() + 90_000L)
        }
        withSettingsWindow({ picker.Dialog() }) {
            assertTrue(shows(R.string.client_download_playback_only))
            assertTrue(disabled(R.string.ui_download))
            activate(R.string.ui_retry)
            assertFalse(shows(R.string.client_download_playback_only))
            assertTrue(shows(desktopText(ContentLanguage.Russian, R.string.ui_download_source_cooldown, 2L)))
            assertTrue(disabled(R.string.ui_retry))
            assertTrue(disabled(R.string.ui_download))
            press(Key.Escape)
            assertEquals(1, picker.dismissals)
            assertEquals(listOf(1L, 1L), picker.samples)
            assertTrue(picker.plans.isEmpty())
        }
    }

    @Test
    fun aPlaybackOnlyCatalogueOffersNoPlanAndAFailedSourceIsNeverReplacedSilently() {
        val original = video(1)
        val picker = Picker(listOf(original.copy(player = "Yummy"), video(2).copy(animeId = 99L)))
        withSettingsWindow({ picker.Dialog() }) {
            assertTrue(shows(R.string.client_download_empty))
            assertTrue(picker.samples.isEmpty())
            picker.videos = listOf(original)
            settle()
            assertTrue(shows(R.string.ui_download))
            picker.videos = listOf(video(2).copy(player = "Other", playerId = 91L))
            settle()
            assertTrue(shows(R.string.client_download_source_unavailable))
            assertFalse(shows(R.string.ui_download))
            assertEquals(listOf(1L), picker.samples)
            press(Key.Escape)
            assertEquals(1, picker.dismissals)
            assertTrue(picker.plans.isEmpty())
        }
    }

    @Test
    fun disablingMissingOnlyIncludesSavedEpisodesButNeverDuplicatesAnActiveTransfer() {
        val picker = Picker((1..3).map(::video))
        val filter = R.string.ui_download_missing_episodes_only
        withSettingsWindow({ picker.Dialog(downloaded = setOf(1L), queued = setOf(2L)) }) {
            assertTrue(shows(R.string.client_download_queued))
            assertEquals(ToggleableState.On, action(filter).config[SemanticsProperties.ToggleableState])
            activate(R.string.client_download_all)
            assertTrue(shows("Выбрано 1 из 1 · 3"))
            activate(filter)
            assertEquals(ToggleableState.Off, action(filter).config[SemanticsProperties.ToggleableState])
            assertTrue(shows("Выбрано 1 из 2 · 3"))
            activate(R.string.client_download_all)
            submitPlan()
            val plan = picker.plans.single()
            assertFalse(plan.onlyMissing)
            assertEquals(listOf(1L, 3L), plan.items.map { it.videoId })
        }
    }

    @Test
    fun cancellingAnEpisodeJumpRestoresThePagerAndKeepsTheCheckedEpisode() {
        val picker = Picker((1..25).map(::video))
        withSettingsWindow({ picker.Dialog() }) {
            choose("Серия 2")
            activate(R.string.ux_jump_episode)
            assertTrue(shows(R.string.ux_episode_number))
            press(Key.Escape)
            assertFalse(shows(R.string.ux_episode_number))
            assertEquals(true, action(R.string.ux_jump_episode).config.getOrNull(SemanticsProperties.Focused))
            assertEquals(0, picker.dismissals)
            submitPlan()
            assertEquals(2L, picker.plans.single().items.single().videoId)
        }
    }

    @Test
    fun aPartialSwipeAlignsOnlyAfterReleaseAndPublishesTheSettledPageOnce() {
        var held by mutableStateOf(true)
        var requested by mutableStateOf(99)
        val settled = mutableListOf<Int>()
        lateinit var pager: PagerState
        withSettingsWindow({
            val layout = episodeGridLayout(600.dp, 40, requested, capacity = 3)
            val visible = layout.pageEnd - layout.pageStart
            pager = rememberPagerState(initialPage = 1, initialPageOffsetFraction = .25f) { layout.pageCount }
            EpisodeGridEffects(
                requestedPage = requested, pageRequest = null, layout = layout, pagerState = pager,
                pendingFocusSlot = null, visibleItemCount = visible,
                navigator = EpisodeGridNavigator(layout, 40, visible, { false }, { _, _ -> false }),
                onRequestedPageChange = { requested = it },
                onPageRequestHandled = { error("No page request was sent") },
                onPagerSettled = { settled += it; requested = it },
                onPendingFocusHandled = { error("No focus change was requested") },
                pointerDown = held,
            )
            HorizontalPager(pager) { Text("Page $it") }
        }) {
            assertEquals(3, requested)
            assertTrue(abs(pager.currentPageOffsetFraction) > .2f)
            assertTrue(settled.isEmpty())
            held = false
            repeat(3) { settle() }
            assertTrue(abs(pager.currentPageOffsetFraction) <= .001f)
            assertEquals(listOf(1), settled)
            assertEquals(1, requested)
        }
    }

    @Test
    fun samePageJumpsMoveFocusAndASwipeClearsTheOldTarget() {
        val layout = episodeGridLayout(600.dp, 25, 0, capacity = 3)
        val anchors = mutableListOf<Int>()
        val paging = EpisodePagingState(layout, 25) { anchors += it }
        paging.jumpTo(5)
        assertNull(paging.request)
        assertEquals(5, paging.pendingSlot)
        paging.settle(1)
        assertNull(paging.pendingSlot)
        assertFalse(paging.changePage(1, 0))
        assertTrue(paging.changePage(2, 5))
        assertNull(paging.pendingSlot)
        assertEquals(listOf(5, 12, 24), anchors)
        assertEquals(2, paging.request?.page)
    }

    @Test
    fun outwardArrowsStayInTheGridAndUnknownPagerControlsHaveNoTarget() {
        val layout = episodeGridLayout(600.dp, 25, 0, capacity = 3)
        val focused = mutableListOf<Int>()
        val grid = EpisodeGridNavigator(layout, 25, 12, focused::add, { _, _ -> error("Unexpected page change") })
        assertTrue(grid.handleDirection(0, Key.DirectionUp))
        assertTrue(grid.handlePagerControlDirection(EpisodeJumpFocusSlot, Key.DirectionDown))
        assertTrue(focused.isEmpty())
        assertNull(episodeCardFocusSlotAbovePagerControl(-1, 12, 3))
        assertTrue(grid.handlePagerControlDirection(EpisodeJumpFocusSlot, Key.DirectionUp))
        assertEquals(listOf(11), focused)
    }

    @Test
    fun onlineAndSavedQueuesUseDifferentSidesOfTheSameEpisodes() {
        val first = video(1)
        val second = video(2).copy(url = "file:///2.mp4", localPlaybackUrl = "file:///2.mp4")
        val third = video(3).copy(localPlaybackUrl = "file:///3.mp4")
        val catalog = listOf(first, second, third)
        val online = playerEpisodeQueue(first, catalog)
        assertEquals(listOf(first, video(3)), online.episodes)
        val saved = playerEpisodeQueue(third, catalog)
        assertEquals(listOf(second, third), saved.episodes)
        assertEquals(1, saved.startIndex)
    }

    @Test
    fun refreshingAnEmptyLibraryKeepsQueueControlsAvailableWhenTheSavedIndexFails() {
        var state by mutableStateOf<DownloadQueueState?>(null)
        withSettingsWindow({
            val transfer = state
            if (transfer == null) {
                ClientDownloadsEmpty(Modifier, ClientDownloadAction({ state = DownloadQueueState.Running }, Modifier))
            } else {
                ClientDownloads(
                    grid = rememberLazyGridState(), contentPadding = PaddingValues(0.dp),
                    queue = listOf(transfer), saved = emptyList(), taskKey = { "transfer" },
                    task = {
                        ClientDownloadTask(
                            "Series", "Episode 1", it, it.name, it.transferStatus(0, 1000, bytesPerSecond = 200),
                            onPause = { state = DownloadQueueState.Paused },
                            onResume = { state = DownloadQueueState.Running },
                            onCancel = { state = null },
                        )
                    },
                    onOpenSaved = { error("No saved title") }, savedModifier = { Modifier },
                    error = "Index unavailable",
                )
            }
        }) {
            assertTrue(shows(R.string.browse_downloads_hint))
            activate(R.string.client_downloads_refresh)
            assertTrue(shows("Index unavailable"))
            assertFalse(shows(R.string.ui_retry))
            activate(R.string.ui_pause)
            assertTrue(shows("Paused"))
            activate(R.string.ui_resume_download)
            assertTrue(shows("Running"))
            activate(R.string.ui_cancel_download)
            assertTrue(shows(R.string.ui_no_downloaded_episodes_yet))
        }
    }

    @Test
    fun storageReadFailureCanRefreshToAnEmptyListWithoutDeletingAnything() {
        var entries by mutableStateOf<LoadState<List<OfflineTitle>>>(LoadState.Error("Index unavailable"))
        var dismissals = 0
        withSettingsWindow({
            ClientDownloadStorage(
                entries, onRetry = { entries = LoadState.Ready(emptyList()) }, onDismiss = { dismissals++ },
                onDelete = { _, _ -> error("Nothing is available to delete") },
            )
        }) {
            assertTrue(shows("Index unavailable"))
            activate(R.string.ui_retry)
            assertTrue(shows(R.string.ui_no_downloaded_episodes_yet))
            assertFalse(shows(R.string.ui_retry))
            press(Key.Escape)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun savedVoiceNamesUseTheInnermostDownloadFolderAndIgnoreAutomaticSelections() {
        fun voice(path: String) = OfflineVideoFile(path, bytes = 100L).voiceTitleFromDownloadPath()
        assertEquals("Voice A", voice("file:///YummyDroid/old/auto/YUMMYDROID/Series/Voice_A/4.mp4"))
        assertEquals("", voice("file:///YummyDroid/Series/Auto/4.mp4"))
        assertEquals("", voice("file:///YummyDroid/Series/4.mp4"))
        assertEquals("", voice("file:///other/Series/Voice_A/4.mp4"))
        assertEquals("", voice("not a URI"))
    }

    private suspend fun SettingsTestWindow.choose(label: String) {
        val row = nodes().single { it.hasTestLabel(label) && SemanticsActions.OnClick in it.config }
        assertFalse(SemanticsProperties.Disabled in row.config)
        assertTrue(checkNotNull(row.config[SemanticsActions.OnClick].action).invoke())
        settle()
    }

    private suspend fun SettingsTestWindow.submitPlan() {
        withTimeout(5_000) {
            while (nodes().none {
                it.hasTestLabel(russianText(R.string.ui_download)) && SemanticsActions.OnClick in it.config &&
                    SemanticsProperties.Disabled !in it.config
            }) settle()
        }
        activate(R.string.ui_download)
    }

    private fun video(number: Int) = VideoVariant(
        id = number.toLong(), animeId = 50L, player = "Studio", playerId = 7L,
        dubbing = "Original", episode = number.toString(), index = number,
        url = "https://media.invalid/$number.m3u8", durationSeconds = null, views = 0L,
    )

    private class Picker(
        initial: List<VideoVariant>,
        val resolve: suspend (VideoVariant, Int) -> List<PreferredQuality> = { _, _ -> listOf(PreferredQuality.P720) },
    ) {
        var videos by mutableStateOf(initial)
        val samples = mutableListOf<Long>()
        val plans = mutableListOf<DownloadPlan>()
        var dismissals = 0

        @Composable
        fun Dialog(downloaded: Set<Long> = emptySet(), queued: Set<Long> = emptySet()) {
            DownloadPlanDialog(
                50L, "Series", videos, videos.firstOrNull(), PreferredQuality.P720,
                onResolveSampledQualities = { voices, variants ->
                    val sample = variants.single()
                    samples += sample.id
                    mapOf(voices.single() to resolve(sample, samples.size))
                },
                onConfirm = { plans += it }, onDismiss = { dismissals++ },
                downloaded = downloaded, queued = queued,
            )
        }
    }
}
