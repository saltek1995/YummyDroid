package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.data.VideoSkipKind
import me.yummydroid.app.data.VideoVariant

class YummyCastPlaybackTest {
    @Test
    fun payloadKeepsCurrentEpisodeAndNavigationWithoutTheCatalog() {
        val segment = VideoSkipSegment(VideoSkipKind.Opening, 10_000L, 90_000L)
        val current = video(id = 20, episode = "2", index = 2, player = "Alloha").copy(skipSegments = listOf(segment))
        val payload = createYummyCastPlaybackPayload(
            animeTitle = "Anime",
            currentVideo = current,
            skipOpeningsAndEndings = false,
            autoplayNextEpisode = false,
            hasPreviousEpisode = true,
            hasNextEpisode = true,
            seekSeconds = 30,
        )

        assertEquals(current.id, payload.video.id)
        assertEquals(current.player, payload.video.player)
        assertEquals(current.dubbing, payload.video.dubbing)
        assertEquals(listOf(segment), payload.video.skipSegments)
        val encoded = encodeYummyCastPlaybackPayload(payload)
        assertTrue("\"seekSeconds\":30" in encoded)
        assertFalse("episodeVideos" in encoded)
        assertFalse(current.url in encoded)
        assertTrue(encoded.toByteArray().size < 1024)
        assertFalse(payload.skipOpeningsAndEndings)
        assertFalse(payload.autoplayNextEpisode)
        assertTrue(payload.hasPreviousEpisode)
        assertTrue(payload.hasNextEpisode)
    }

    @Test
    fun payloadNeverSendsDeviceLocalFilesToReceiver() {
        val current = video(id = 20, episode = "2", index = 2, player = "Alloha").copy(
            localPlaybackUrl = "file:///storage/episode.mp4",
            localMimeType = "video/mp4",
            localBytes = 123L,
            localFiles = listOf(
                OfflineVideoFile(
                    playbackUrl = "file:///storage/episode-720.mp4",
                    mimeType = "video/mp4",
                    bytes = 456L,
                ),
            ),
        )

        val payload = createYummyCastPlaybackPayload(
            animeTitle = "Anime",
            currentVideo = current,
        )
        val encoded = encodeYummyCastPlaybackPayload(payload)
        assertFalse("storage" in encoded)
        assertFalse("localFiles" in encoded)
        assertFalse("playbackUrl" in encoded)
    }

    private fun video(
        id: Long,
        episode: String,
        index: Int,
        player: String,
        dubbing: String = "AniLibria",
    ): VideoVariant {
        return VideoVariant(
            id = id,
            animeId = 100,
            player = player,
            dubbing = dubbing,
            episode = episode,
            url = "https://${player.lowercase()}.test/$id",
            index = index,
            durationSeconds = 1_400,
            views = 0,
        )
    }
}
