package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.MAX_DOWNLOAD_PARALLELISM
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadSourceKey

class ClientQueueBoundaryTest {
    private val first = VideoVariant(
        id = 7, animeId = 42, player = "CVH", playerId = 11, dubbing = "Studio", episode = "1",
        url = "", index = 1, durationSeconds = null, views = 0,
    )

    @Test
    fun invalidSavedAndLiveSettingsCannotDisableOrOvercommitTheQueue() {
        val limits = DownloadExecutionLimits(AppSettings(downloadParallelism = 0))
        assertEquals(1, limits.parallelism)

        limits.update(AppSettings(downloadParallelism = 99, downloadSpeedLimitMegabytesPerSecond = 2))
        assertEquals(MAX_DOWNLOAD_PARALLELISM, limits.parallelism)
        assertEquals(2L * 1024 * 1024, limits.speedBytesPerSecond)
    }

    @Test
    fun resumingOnePlanKeepsTheOtherPlansReservationAfterTheProviderReplacesItsId() {
        val own = DownloadTaskUi(
            id = 1, animeId = 42, videoId = 7, title = "Show", episodeTitle = "1", planId = "own",
            episodeKey = "1", voiceKey = first.downloadPlanVoiceKey, state = DownloadTaskState.Interrupted,
        )
        val other = own.copy(id = 2, videoId = 8, planId = "other", episodeKey = "index:1")
        val queue = listOf(own, other)
        assertEquals(setOf(7L, 8L), queue.queuedVideoIds(42))
        assertEquals(setOf(8L), queue.queuedVideoIds(42, "own"))
        assertEquals(setOf(7L, 8L), queue.reservedDownloadIds(42, listOf(first), resumingPlanId = "own"))
    }

    @Test
    fun emptyPlanIdDoesNotReleaseStandaloneEpisodesAfterTheCatalogueChanges() {
        val queue = listOf(DownloadTaskUi(
            id = 1, animeId = 42, videoId = 8, title = "Show", episodeTitle = "1",
            episodeKey = "1", voiceKey = first.downloadPlanVoiceKey, state = DownloadTaskState.Paused,
        ))
        val videos = listOf(first, first.copy(id = 9, episode = "2"))
        assertEquals(setOf(7L, 8L), queue.reservedDownloadIds(42, videos))
        assertEquals(setOf(7L, 8L), queue.reservedDownloadIds(42, videos, resumingPlanId = ""))
    }

    @Test
    fun viewerChangeClearsTheNetworkWaitEvenWhenTheQueueIsRestoredAgain() {
        val waiting = DownloadTaskUi(
            id = 1, animeId = 42, videoId = 7, title = "Show", episodeTitle = "1",
            state = DownloadTaskState.Paused, waitingForUnmetered = true, message = "network",
            downloadedBytes = 250, attemptCount = 2,
        )
        assertTrue(waiting.shouldPause(DownloadPauseReason.ViewerChange))
        val paused = waiting.applyUpdate(stoppedDownloadTaskUpdate(DownloadTaskState.Paused), updatedAtMs = 30)
        val restored = listOf(paused).restoreInterruptedTasks("network", "resume")
        assertEquals(waiting.copy(waitingForUnmetered = false, message = "", updatedAtMs = 30), restored.single())
        assertTrue(restored.automaticResumeTargets(includeInterrupted = true).isEmpty())
    }

    @Test
    fun wholeEpisodeRangesExcludeSpecialsThatAnUnrestrictedSourceIncludes() {
        val half = first.copy(id = 8, episode = "1.5")
        val special = first.copy(id = 9, episode = "OVA", index = 0)
        val videos = listOf(first, half, special, first.copy(id = 10, player = "Kodik"))
        val voice = first.downloadPlanVoiceKey
        val sources = mapOf(voice to setOf(first.downloadSourceKey))
        assertEquals(listOf(first, half, special), downloadPlanSelectedVideos(videos, setOf(voice), sources))

        val range = validateDownloadEpisodeSelection("1-2", availableRanges = emptyList())
        assertNull(range.error)
        val restricted = downloadPlanSelectedVideos(videos, setOf(voice), sources, mapOf(voice to range.selection))
        assertEquals(listOf(first), restricted)
    }

    @Test
    fun clearingAnOptionalRangeSelectsAllButExplicitEntryStillRequiresANumber() {
        val cleared = validateDownloadEpisodeSelection("  ", listOf(1..3))
        assertNull(cleared.error)
        assertTrue(cleared.selection.allows(null))
        assertTrue(cleared.selection.allows(1.5))
        assertEquals(
            DownloadEpisodeSelectionError.InvalidEpisodeNumber(""),
            parseDownloadEpisodeSelection("  ", requireExplicitNumbers = true).error,
        )
    }

    @Test
    fun staleVoiceSelectionReportsTheRemainingEpisodesWithoutSubstitutingAnotherStudio() {
        val remaining = first.copy(dubbing = "Other")
        val videos = listOf(remaining.copy(id = 9, episode = "4"), remaining, remaining.copy(id = 8, episode = "2"))
        val qualities = listOf(PreferredQuality.P720)
        val available = buildDownloadVoiceCoverages(videos, qualities).single()
        assertEquals(listOf("1-2", "4"), available.ranges)
        val result = buildDownloadPlan(
            42, "Show", videos, qualities, setOf(first.downloadPlanVoiceKey), listOf(available.voiceKey),
            onlyMissing = true,
        ) { _, _ -> error("An unselected voice must not be probed") }
        assertEquals(0, result.selectedVoiceCount)
        assertEquals(available.episodeCoverage, result.missingVoiceCoverage)
        assertEquals(0, result.scheduledCount)
    }

    @Test
    fun unavailableSourceWithAutomaticQualityDoesNotReportAMissingResolution() {
        val voice = first.downloadPlanVoiceKey
        val result = buildDownloadPlan(
            42, "Show", listOf(first), listOf(PreferredQuality.Auto), setOf(voice), listOf(voice), onlyMissing = false,
        )
        assertEquals(1, result.missingInSelectedVoices)
        assertEquals(0, result.missingSelectedQuality)
        assertEquals(0, result.scheduledCount)
    }
}
