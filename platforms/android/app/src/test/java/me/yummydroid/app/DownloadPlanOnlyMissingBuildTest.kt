package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.matchingVoiceKey

class DownloadPlanOnlyMissingBuildTest {
    @Test
    fun anotherVideoCannotReplaceThePlannedVideoDuringExecution() {
        val requested = downloadPlanTestVideo(id = 1, player = "CVH", dubbing = "Voice A", episode = "1", quality = 1080)
        val other = requested.copy(
            id = 2,
            dubbing = "Voice B",
            localFiles = listOf(OfflineVideoFile(playbackUrl = "file:///b.mp4", bytes = 1L, qualityTitle = "1080p")),
        )
        val videos = listOf(other, requested)
        val result = buildDownloadPlan(
            animeId = 100, animeTitle = "Anime", videos = videos,
            acceptableQualities = listOf(PreferredQuality.P1080),
            selectedVoiceKeys = setOf(requested.matchingVoiceKey),
            voiceOrder = listOf(requested.matchingVoiceKey),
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
        val downloaded = downloadPlanTestVideo(id = 1, player = "CVH", dubbing = "Voice A", episode = "1", quality = 1080)
            .copy(
                localFiles = listOf(
                    OfflineVideoFile(
                        playbackUrl = "file:///episode-1.m3u8",
                        bytes = 1L,
                        qualityTitle = "1080p",
                    ),
                ),
            )
        val pending = downloadPlanTestVideo(id = 2, player = "CVH", dubbing = "Voice A", episode = "2", quality = 1080)

        val result = buildDownloadPlan(
            animeId = 100,
            animeTitle = "Anime",
            videos = listOf(downloaded, pending),
            acceptableQualities = listOf(PreferredQuality.P1080),
            selectedVoiceKeys = setOf(downloaded.matchingVoiceKey),
            voiceOrder = listOf(downloaded.matchingVoiceKey),
            onlyMissing = true,
        )

        assertEquals(1, result.alreadyDownloaded)
        assertEquals(listOf(pending.id), result.plan.items.map { it.videoId })
    }
}
