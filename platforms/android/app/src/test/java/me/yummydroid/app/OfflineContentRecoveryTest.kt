package me.yummydroid.app

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.downloadSampleVoiceKey
import me.yummydroid.app.data.knownSourceQualityHeights
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class OfflineContentRecoveryTest : OfflineGuestFixture() {
    private val first = planEpisode(11)
    private val second = planEpisode(12, episode = "2")
    private val plan = testDownloadPlan(listOf(first, second), voices = listOf(first)).plan

    @Test
    fun retryAfterPlanReadFailureDeletesOnlyTheSelectedEpisodeForTheGuest() = withRuntime {
        val (target, _) = installEpisode(first)
        val (sibling, _) = installEpisode(second)
        val guestPlans = DownloadPlanStorage(app, null)
        val otherPlans = DownloadPlanStorage(app, 42L)
        guestPlans.save(plan)
        otherPlans.save(plan)
        val owner = DownloadCenter.controller.profileId
        val directory = app.filesDir.resolve("download_plans/${owner.downloadOwnerKey}")
        withUnavailableDirectory(directory) {
            runtime.deleteOfflineVideo(first.animeId, first.id)
            maintenance.awaitPending()
        }
        assertEquals(listOf(app.getString(R.string.ui_download_delete_failed)), notices)
        assertEquals(plan, guestPlans.read(plan.id))
        assertTrue(target.isFile && sibling.isFile)

        runtime.deleteOfflineVideo(first.animeId, first.id)
        maintenance.awaitPending()
        // Successful removal schedules a second, serialized cache-size read.
        maintenance.awaitPending()
        assertFalse(target.exists())
        assertTrue(sibling.isFile)
        val remaining = assertNotNull(guestPlans.read(plan.id))
        assertEquals(listOf(second.id), remaining.items.map { it.videoId })
        assertEquals(plan, otherPlans.read(plan.id))
        assertEquals(listOf(app.getString(R.string.ui_download_delete_failed)), notices)
        assertTrue(state.appContentCacheSizeBytes >= sibling.length())
        assertEquals(BrowseSection.Downloads, state.homeSection)
    }

    @Test
    fun failedMediaCleanupKeepsGuestHistoryUntilRetryReloadsTheVisibleHistoryTab() = withRuntime {
        val (media, _) = installEpisode(first)
        val anime = hostAnime(first.animeId)
        history.save(anime)
        val saved = watchHistoryProgress(
            first.animeId, first.id, positionMs = 32_000L, durationMs = 180_000L, updatedAtMs = 100L,
        )
        val record = assertNotNull(progress.save(saved)).progress
        state = state.copy(
            homeSection = BrowseSection.History,
            historyAnime = LoadState.Ready(listOf(anime)),
            playbackProgress = record,
            playbackHistory = listOf(record),
            offlineEntries = LoadState.Ready(OfflineAnimeStorage(app).readAll()),
        )
        val before = state
        withUnavailableDirectory(OfflineAnimeStorage.contentRoot(app)) {
            runtime.clearAppContentCache()
            maintenance.awaitPending()
        }
        assertEquals(listOf(app.getString(R.string.ui_cache_clear_failed)), notices)
        assertEquals(before, state)
        assertEquals(0, refreshes)
        assertEquals(listOf(record), progress.readForProfile(null))
        assertEquals(anime.id, history.read(anime.id)?.id)
        assertTrue(media.isFile)

        runtime.clearAppContentCache()
        maintenance.awaitPending()
        assertFalse(media.exists())
        assertTrue(progress.readForProfile(null).isEmpty())
        assertNull(history.read(anime.id))
        assertNull(state.playbackProgress)
        assertTrue(state.playbackHistory.isEmpty())
        assertEquals(LoadState.Loading, state.historyAnime)
        assertEquals(LoadState.Ready(emptyList()), state.offlineEntries)
        assertEquals(app.getString(R.string.ui_cache_cleared), state.offlineDownload.message)
        assertEquals(1, refreshes)
        assertEquals(1, notices.size)
        assertTrue(state.forcedOfflineMode)
    }

    @Test
    fun changingQueueOwnerInvalidatesPendingDeletionAndStaleGuestCleanup() = withRuntime {
        val (media, saved) = installEpisode(first)
        val viewerPlans = DownloadPlanStorage(app, 42L)
        viewerPlans.save(plan)
        runtime.deleteOfflineVideo(first.animeId, first.id, saved.playbackUrl)
        DownloadCenter.switchAccount(app, 42L)
        val task = DownloadCenter.addTask(first.animeId, first.id, "Anime", "Episode 1")
        val queued = assertNotNull(DownloadCenter.controller.task(task))
        runtime.clearAppContentCache()
        maintenance.awaitPending()
        assertTrue(media.isFile)
        assertEquals(plan, viewerPlans.read(plan.id))
        assertEquals(queued, DownloadCenter.controller.task(task))
        assertTrue(notices.isEmpty())
        assertEquals(0, refreshes)
    }

    @Test
    fun qualityPickersUseKnownSourceHeightsOnlyOutsideTheSavedTitle() = withRuntime {
        val requested = first.copy(sourceQualities = listOf(SourceQuality(height = 720), SourceQuality(height = 1080)))
        val videos = listOf(requested, second.copy(sourceQualities = listOf(SourceQuality(height = 720))))
        val voice = requested.downloadSampleVoiceKey
        // Both candidates have reusable metadata. Neither picker needs a provider probe.
        videos.forEach { assertTrue(listOf(it).knownSourceQualityHeights().isNotEmpty()) }
        state = state.copy(route = AppRoute.Details(first.animeId), forcedOfflineMode = false, networkUnavailable = false)
        assertEquals(
            listOf(PreferredQuality.P720),
            runtime.resolveAvailableDownloadQualities(requested, videos, allEpisodes = true),
        )
        assertEquals(
            mapOf(voice to listOf(PreferredQuality.P1080, PreferredQuality.P720)),
            runtime.resolveSampledDownloadQualities(setOf(voice), videos),
        )
        state = state.copy(savedTitleId = first.animeId)
        assertTrue(runtime.resolveAvailableDownloadQualities(requested, videos, allEpisodes = false).isEmpty())
        assertTrue(runtime.resolveSampledDownloadQualities(setOf(voice), videos).isEmpty())
    }

    class CancelledStartApplication : Application() {
        override fun startForegroundService(service: Intent): ComponentName? =
            throw CancellationException("Viewer changed")
    }

    @Test
    @Config(application = CancelledStartApplication::class)
    fun cancelledServiceStartReleasesItsReservationWithoutReportingAnErrorOrRedirecting() = withRuntime {
        state = YummyDroidUiState(route = AppRoute.Details(first.animeId))
        val before = state
        val cancelled = assertFailsWith<CancellationException> { runtime.downloadVideoForOffline(first) }
        assertEquals("Viewer changed", cancelled.message)
        assertTrue(DownloadService.commands.isIdle())
        assertTrue(notices.isEmpty())
        assertEquals(before, state)
    }

    // A regular file in place of the directory makes listFiles fail even on privileged test hosts.
    private suspend fun withUnavailableDirectory(directory: File, action: suspend () -> Unit) {
        val path = directory.toPath()
        val saved = Files.move(path, path.resolveSibling("${directory.name}.saved"))
        try {
            directory.writeText("Unavailable")
            action()
        } finally {
            Files.deleteIfExists(path)
            Files.move(saved, path)
        }
    }

    private fun withRuntime(test: suspend OfflineRuntimeFixture.() -> Unit) =
        withOfflineRuntime(app, YummyDroidUiState(homeSection = BrowseSection.Downloads, forcedOfflineMode = true), test)
}
