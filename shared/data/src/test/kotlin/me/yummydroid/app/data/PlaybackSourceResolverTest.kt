package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PlaybackSourceResolverTest {
    private val video = VideoVariant(
        id = 4, animeId = 12, player = "Kodik", playerId = 5, dubbing = "Voice A", episode = "2",
        url = "https://player.test/episode?token=old", index = 2, durationSeconds = null, views = 0,
    )
    private val stream = ResolvedVideoStream(
        "https://cdn.test/playing.mp4", "video/mp4", mapOf("Referer" to video.url),
        availableQualities = listOf(SourceQuality(height = 720)), playbackGeneration = 3L,
    )
    private val track = ResolvedSubtitleTrack("https://cdn.test/captions.vtt", headers = mapOf("Origin" to "https://player.test"))
    private val extra = stream.copy(
        url = "https://cdn.test/other.mp4", headers = emptyMap(), maxVideoHeight = 1080,
        subtitles = listOf(track), playbackGeneration = 0L, runtimeMetadataResolved = true,
    )
    private val foreign = listOf(
        video.copy(animeId = 13), video.copy(episode = "3"), video.copy(dubbing = "Voice B"),
        video.copy(id = 9), video.copy(player = "CVH"), video.copy(playerId = 9),
        video.copy(url = "https://different.test/episode"), video.copy(localPlaybackUrl = "file:///local.mp4"),
    )

    @Test
    fun metadataCannotCrossTitleEpisodeVoiceOrSourceEvenWhenTheIdIsReused() = runBlocking {
        val playing = ResolvedPlayback(video, stream)
        assertSame(playing, playing.withMergedPlaybackMetadata(emptyList()))
        assertSame(playing, playing.withMergedPlaybackMetadata(foreign.map { ResolvedPlayback(it, extra) }))
        val calls = mutableListOf<VideoVariant>()
        val resolver = PlaybackSourceResolver { candidate, _, wait ->
            calls += candidate
            assertTrue(wait)
            stream
        }
        val result = resolver.resolveBestPlayback(listOf(video), PreferredQuality.Auto, foreign, true)
        assertEquals(playing, result)
        assertEquals(listOf(video), calls)
    }

    @Test
    fun discoveredHeightsBelongToTheResolvedSourceIncludingItsDownloadedCopy() {
        val selected = PlaybackSourceQualities(video, stream.availableQualities)
        assertEquals(stream.availableQualities, selected.forVideo(video))
        assertEquals(stream.availableQualities, selected.forVideo(video.copy(localPlaybackUrl = "file:///download.mp4")))
        for (other in foreign.filterNot { it.isOfflineAvailable }) {
            assertTrue(selected.forVideo(other).isEmpty())
            assertTrue(selected.forVideo(other.copy(localPlaybackUrl = "file:///download.mp4")).isEmpty())
        }
    }

    @Test
    fun rankingUsesProviderThenResolutionThenSubtitlesThenInputOrder() = runBlocking {
        val high = video.copy(id = 5)
        val captioned = video.copy(id = 6)
        val tied = video.copy(id = 7)
        val priority = video.copy(id = 8, player = "CVH")
        val resolver = PlaybackSourceResolver { source, _, _ ->
            when (source) {
                priority -> stream.copy(availableQualities = emptyList(), maxVideoHeight = 360)
                high -> stream.copy(maxVideoHeight = 1080)
                captioned, tied -> extra
                else -> stream
            }
        }
        suspend fun choose(vararg variants: VideoVariant) =
            resolver.resolveBestPlayback(variants.toList(), PreferredQuality.Auto, emptyList(), true).video
        assertEquals(priority, choose(video, high, captioned, priority))
        assertEquals(high, choose(video, high))
        assertEquals(captioned, choose(high, captioned, tied))
        assertEquals(tied, choose(tied, captioned))
        assertEquals(video, choose(video, priority.copy(episode = "3"), priority.copy(dubbing = "Other")))
    }

    @Test
    fun fastStartAndRefreshPreserveThePlayingRequestAndWaitOnlyForMetadata() = runBlocking {
        val fresh = video.copy(url = "https://player.test/episode?token=fresh")
        val calls = mutableListOf<Pair<VideoVariant, Boolean>>()
        val resolver = PlaybackSourceResolver { source, quality, wait ->
            calls += source to wait
            assertEquals(PreferredQuality.P720, quality)
            if (wait) extra else stream.copy(subtitleValidationFailed = true)
        }
        val playing = resolver.resolveBestPlayback(listOf(video), PreferredQuality.P720, listOf(fresh), false)
        val enriched = resolver.resolvePlaybackMetadata(playing, foreign + fresh, PreferredQuality.P720)
        assertEquals(video, enriched.video)
        assertEquals(stream.url, enriched.stream.url)
        assertEquals(stream.headers, enriched.stream.headers)
        assertEquals(stream.playbackGeneration, enriched.stream.playbackGeneration)
        assertEquals(listOf(track), enriched.stream.subtitles)
        assertEquals(setOf(video.matchingSourceKey), enriched.stream.sourceSubtitleSourceKeys)
        assertEquals(listOf(1080, 720), enriched.stream.availableQualities.map { it.height })
        assertFalse(enriched.stream.subtitleValidationFailed)
        assertSame(enriched, resolver.resolvePlaybackMetadata(enriched, emptyList(), PreferredQuality.P720))
        assertEquals(listOf(video to false, fresh to true), calls)
    }

    @Test
    fun lackOfAdditionalMetadataKeepsKnownTracksAndReportsValidationFailure() = runBlocking {
        val resolver = PlaybackSourceResolver { source, _, wait ->
            assertTrue(wait)
            assertEquals(video, source)
            stream.copy(subtitleValidationFailed = true)
        }
        val playing = ResolvedPlayback(video, stream.copy(subtitles = listOf(track)))
        val result = resolver.resolvePlaybackMetadata(playing, emptyList(), PreferredQuality.Auto)
        assertEquals(listOf(track), result.stream.subtitles)
        assertTrue(result.stream.subtitleValidationFailed)
        val local = playing.copy(video = video.copy(localPlaybackUrl = "file:///download.mp4"))
        assertSame(local, resolver.resolvePlaybackMetadata(local, foreign, PreferredQuality.Auto))
    }

    @Test
    fun aMetadataResponseCannotReplaceAFailedSelectionAndCancellationPropagates() = runBlocking {
        val fresh = video.copy(url = "https://player.test/episode?token=fresh")
        val denied = IOException("selected source denied")
        val resolver = PlaybackSourceResolver { source, _, _ -> if (source == fresh) extra else throw denied }
        val failure = assertFailsWith<IOException> {
            resolver.resolveBestPlayback(listOf(video), PreferredQuality.Auto, listOf(fresh), true)
        }
        assertEquals(denied.message, failure.message)
        val cancelled = PlaybackSourceResolver { _, _, _ -> throw CancellationException("viewer left") }
        assertFailsWith<CancellationException> {
            cancelled.resolveBestPlayback(listOf(video), PreferredQuality.Auto, emptyList(), false)
        }
        Unit
    }
}
