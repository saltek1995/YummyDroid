package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey

class DownloadBatchTest {
    @Test
    fun restoredSlotsKeepTerminalOutcomesAcrossMirrorsRetriesAndPartialScans() {
        val first = DownloadPlanSlot("1", "A")
        val second = DownloadPlanSlot("1", "B")
        val third = DownloadPlanSlot("2", "B")
        val previous = DownloadPlanResults()
            .record(first, DownloadTaskState.Completed)
            .record(first, DownloadTaskState.Cancelled)
            .record(second, DownloadTaskState.Cancelled)
            .record(third, DownloadTaskState.Failed)
        val member = DownloadPlanMember("batch", third, total = 5, unavailable = 1)
        val progress = DownloadPlanProgress.restore(member, previous)
        assertNull(progress.restoreEntry(member.copy(slot = first)))
        assertNull(progress.restoreEntry(member.copy(planId = "other")))
        val resumed = checkNotNull(progress.restoreEntry(member))
        assertNull(progress.restoreEntry(member))
        resumed.record(DownloadTaskState.Failed)
        assertEquals(1, progress.status.value.paused)
        val last = checkNotNull(progress.restoreEntry(member.copy(slot = DownloadPlanSlot("3", "A"))))
        last.record(DownloadTaskState.Completed)
        last.record(DownloadTaskState.Paused)
        assertEquals(2, progress.status.value.failed)
        resumed.record(DownloadTaskState.Queued)
        assertEquals(DownloadTaskState.Running, last.status.value.state)
        assertEquals(
            DownloadBatchStatus(5, 3, 1, 1, 0, DownloadTaskState.Failed),
            resumed.record(DownloadTaskState.Completed),
        )
    }

    @Test
    fun reservationFollowsTheEpisodeAndVoiceWhenTheProviderReplacesItsId() {
        val video = VideoVariant(
            id = 42, animeId = 50, player = "Player", dubbing = "Voice", episode = "1",
            url = "https://example.test/1.mp4", index = 1, durationSeconds = null, views = 0,
        )
        val videos = listOf(video, video.copy(id = 43, dubbing = "Other"), video.copy(id = 44, animeId = 51))
        val previous = DownloadTaskUi(
            id = 1, animeId = 50, videoId = 8, title = "Show", episodeTitle = "1", planId = "plan",
            episodeKey = "index:1", voiceKey = video.downloadPlanVoiceKey, state = DownloadTaskState.Paused,
        )
        assertEquals(setOf(8L, 42L), listOf(previous).reservedDownloadIds(50, videos))
        assertTrue(listOf(previous).reservedDownloadIds(50, videos, resumingPlanId = "plan").isEmpty())
        assertTrue(listOf(previous.copy(state = DownloadTaskState.Completed)).reservedDownloadIds(50, videos).isEmpty())
    }

    @Test
    fun explicitQualityIsNotDowngradedForDirectFilesAndOccupiedEpisodesAreSkipped() {
        fun video(id: Long, path: String) = VideoVariant(
            id = id, animeId = 42, player = "Player", dubbing = "Voice", episode = id.toString(),
            url = "https://example.test/$path", index = id.toInt(), durationSeconds = null, views = 0,
        )
        val videos = listOf(video(1, "fixed.MP4?u=x.m3u8"), video(2, "hls.M3U8"), video(3, "video.mpd"), video(4, "taken.mp4"))
        val voice = videos.first().downloadPlanVoiceKey
        val plan = buildDownloadPlan(42, "Title", videos, listOf(PreferredQuality.P720), setOf(voice), listOf(voice), true).plan
        val execution = plan.resolveExecution(videos, occupied = setOf(4L))
        assertEquals(listOf(1L, 2L, 3L), execution.targets.map { it.video.id })
        assertEquals(
            listOf(PreferredQuality.P720, PreferredQuality.P720, PreferredQuality.P720),
            execution.targets.map { it.quality },
        )
    }

    @Test
    fun partialSuccessStillRetainsFailedOrPausedWorkUntilRetried() {
        val progress = DownloadPlanProgress(4)
        progress.record(0, DownloadTaskState.Completed)
        progress.record(1, DownloadTaskState.Cancelled)
        progress.record(2, DownloadTaskState.Failed)
        assertEquals(DownloadTaskState.Running, progress.status.value.state)
        val paused = progress.entry(3)
        paused.record(DownloadTaskState.Paused)
        assertEquals(DownloadTaskState.Paused, progress.status.value.state)
        assertFalse(progress.status.value.state.releasesDownload)
        paused.record(DownloadTaskState.Queued)
        assertEquals(DownloadTaskState.Running, progress.status.value.state)
        paused.record(DownloadTaskState.Completed)
        assertEquals(DownloadTaskState.Failed, progress.status.value.state)
        assertFalse(progress.status.value.state.releasesDownload)
        progress.record(2, DownloadTaskState.Completed)
        progress.record(2, DownloadTaskState.Completed)
        val result = progress.finish(null)
        assertEquals(DownloadTaskState.Completed, result.state)
        assertEquals(3, result.completed)
        assertEquals(1, result.cancelled)
        assertEquals(0, result.failed)
        assertEquals(1f, result.fraction)
        assertTrue(result.state.releasesDownload)
    }

    @Test
    fun explicitStopWinsOverChildResultsAndUnstartedWorkCannotSucceed() {
        val progress = DownloadPlanProgress(2)
        progress.record(0, DownloadTaskState.Completed)
        assertEquals(DownloadTaskState.Failed, progress.finish(null).state)
        assertEquals(DownloadTaskState.Paused, progress.finish(DownloadTaskInterruption.Paused).state)
        assertEquals(DownloadTaskState.Cancelled, progress.finish(DownloadTaskInterruption.Cancelled).state)
        val cancelled = DownloadPlanProgress(1).record(0, DownloadTaskState.Cancelled)
        assertEquals(DownloadTaskState.Cancelled, cancelled.state)
        assertTrue(cancelled.state.releasesDownload)
        assertEquals(DownloadTaskState.Failed, DownloadPlanProgress(1, initialErrors = 1).finish(null).state)
        assertEquals(DownloadTaskState.Completed, DownloadPlanProgress(0).finish(null).state)
    }
}
