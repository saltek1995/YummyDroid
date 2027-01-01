package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.data.OfflineVideoFile

class DownloadPlanOnlyMissingBuildTest {
    @Test
    fun anotherVideoCannotReplaceThePlannedVideoDuringExecution() {
        val requested = planEpisode(1)
        val other = requested.copy(
            id = 2,
            dubbing = "Voice B",
            localFiles = listOf(OfflineVideoFile(playbackUrl = "file:///b.mp4", bytes = 1L, qualityTitle = "1080p")),
        )
        val videos = listOf(other, requested)
        val result = testDownloadPlan(
            videos = videos,
            voices = listOf(requested),
            onlyMissing = true,
        )
        assertEquals(0, result.alreadyDownloaded)
        assertEquals(requested, result.plan.resolveExecution(videos).targets.single().video)
        val same = other.copy(dubbing = requested.dubbing, player = "Alloha")
        assertEquals(requested, result.plan.resolveExecution(videos + same).targets.single().video)
        assertEquals(0, result.plan.resolveExecution(listOf(requested.copy(localFiles = other.localFiles))).total)
    }

    @Test
    fun downloadedEpisodeInSelectedQualityIsSkipped() {
        val downloaded = planEpisode(1).copy(
            localFiles = listOf(
                OfflineVideoFile(playbackUrl = "file:///episode-1.m3u8", bytes = 1L, qualityTitle = "1080p"),
            ),
        )
        val pending = planEpisode(2, episode = "2")

        val result = testDownloadPlan(
            videos = listOf(downloaded, pending),
            voices = listOf(downloaded),
            onlyMissing = true,
        )

        assertEquals(1, result.alreadyDownloaded)
        assertEquals(listOf(pending.id), result.plan.items.map { it.videoId })
    }
}
