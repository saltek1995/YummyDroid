package me.yummydroid.app.ui

import me.yummydroid.app.data.PlaybackRoute
import me.yummydroid.app.data.playbackRequest
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class DesktopEpisodeQueueTest {
    private fun video(number: Int) = VideoVariant(
        id = number.toLong(), animeId = 7, player = "Player A", playerId = 12, dubbing = "Studio",
        episode = number.toString(), index = number, url = "https://cdn.example.test/$number.mp4",
        durationSeconds = null, views = 0,
    )

    @Test
    fun directAndEmbeddedEpisodesUseOneVoiceQueue() {
        val first = video(1)
        val selected = video(2).copy(url = "https://example.test/episode/2")
        val third = video(3).copy(url = "https://cdn.example.test/3.m3u8")
        val available = listOf(third, first.copy(animeId = 1234), selected, first)
        assertEquals(first to third, findAdjacentPlayerVideos(selected, available, selected.groupKey))
    }

    @Test
    fun decoderOnlyReceivesMediaPathsWithoutPageResolution() = kotlinx.coroutines.runBlocking {
        for (extension in listOf("mp4", "M4V", "mov", "wmv", "avi", "MKV", "webm", "mpg", "mpeg", "m3u8", "mpd")) {
            val media = video(1).copy(url = "https://cdn.example.test/1.$extension?token=a%2Fb#t=10")
            assertEquals(PlaybackRoute.Direct, media.playbackRequest()?.route)
            assertEquals(media.url, resolveDesktopMedia(media, PreferredQuality.Auto, desktopDownloadClient).url)
        }
        for (url in listOf(
            "https://cdn.example.test/watch?url=1.mp4", "https://cdn.example.test/1.mp4/embed",
            "https://cdn.example.test/1.flv",
            "file:///C:/movie.mp4", "https://localhost/movie.mp4", "https://user@cdn.example.test/movie.mp4",
            "https://www.youtube.com/embed/abcdefghijk",
        )) {
            val source = video(1).copy(url = url, localPlaybackUrl = "file:///C:/movie.mp4")
            assertFalse(url, desktopPlaybackSource(source) != null && source.playbackRequest()?.route == PlaybackRoute.Direct)
        }
    }
}
