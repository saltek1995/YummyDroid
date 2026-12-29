package me.yummydroid.app.data

import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking

class DownloadResolutionTest {
    private val video = VideoVariant(
        id = 10, animeId = 12, player = "Source A", dubbing = "Studio one", episode = "03",
        url = "https://player.test/episode", index = 3, durationSeconds = null, views = 0,
    )
    private val other = video.copy(id = 11, player = "Source B", url = "https://other.test/episode")
    private val media = ResolvedVideoStream("https://cdn.test/file.mp4", "video/mp4", emptyMap())

    @Test
    fun invalidSourcesCannotReplaceAPublicSampleOrReachTheResolver() = runBlocking {
        val local = video.copy(id = 12, episode = "9", url = "https://internal.local/episode")
        val insecure = other.copy(url = "http://player.test/episode")
        val probes = mutableListOf<Long>()
        val result = resolveSampledDownloadQualities(
            setOf(video.downloadPlanVoiceKey), listOf(video, local, insecure),
        ) { source, _ ->
            probes += source.id
            media.copy(availableQualities = listOf(SourceQuality(720)))
        }
        assertEquals(listOf(video.id), probes)
        assertEquals(mapOf(video.downloadPlanVoiceKey to listOf(PreferredQuality.P720)), result)
    }

    @Test
    fun samplesOnlyTheChosenVoiceAndSkipsKnownOrUnavailableSources() = runBlocking {
        val cached = video.copy(sourceQualities = listOf(SourceQuality(720)))
        val later = other.copy(id = 14, episode = "8")
        val blocked = video.copy(id = 15, player = "Source C")
        val selected = video.downloadPlanVoiceKey
        val probes = mutableListOf<Long>()
        val result = resolveSampledDownloadQualities(
            voiceKeys = setOf(selected, ""),
            videos = listOf(
                video.copy(id = 12, episode = "9"), cached, other, later, later,
                other.copy(id = 13, dubbing = "Studio two"), blocked,
            ),
            waitingFor = { sources -> if (blocked in sources) DownloadSourceCoolingDown(50) else null },
        ) { candidate, quality ->
            assertEquals(PreferredQuality.Auto, quality)
            probes += candidate.id
            media.copy(availableQualities = listOf(SourceQuality(1080), SourceQuality(720), SourceQuality(1080)))
        }
        assertEquals(listOf(later.id), probes)
        assertEquals(mapOf(selected to listOf(PreferredQuality.P1080, PreferredQuality.P720)), result)
    }

    @Test
    fun qualityCoverageUnionsAlternativesThenIntersectsEpisodes() = runBlocking {
        val first = video.copy(sourceQualities = listOf(SourceQuality(1080)))
        val second = other.copy(episode = "", sourceQualities = listOf(SourceQuality(720)))
        val next = first.copy(id = 12, episode = "4", sourceQualities = listOf(SourceQuality(720)))
        val sources = listOf(first, second, next)
        suspend fun qualities(all: Boolean) = resolveAvailableDownloadQualities(first, sources, all) { _, _ ->
            error("A cached source was fetched")
        }
        assertEquals(listOf(PreferredQuality.P1080, PreferredQuality.P720), qualities(false))
        assertEquals(listOf(PreferredQuality.P720), qualities(true))
    }

    @Test
    fun replacementIdMustMatchTitleEpisodeAndVoiceAndNeverUsesTheLocalFile() = runBlocking {
        val replacement = other.copy(
            episode = " ", index = 3, dubbing = "  Studio  ONE ",
            localPlaybackUrl = "file:///local.mp4", localMimeType = "video/mp4", localBytes = 250,
            localFiles = listOf(OfflineVideoFile("file:///second.mp4", "video/mp4", 125, "480p", "voice", "player")),
        )
        val sources = listOf(
            other.copy(id = 20, animeId = 13), other.copy(id = 21, episode = "4"),
            other.copy(id = 22, dubbing = "Another"), other.copy(id = 23, episode = "", index = 2),
            other.copy(id = 24, url = "file:///local.mp4"), replacement, replacement,
        )
        val resolved = mutableListOf<VideoVariant>()
        val result = resolveDownloadPlaybacks(video, sources, PreferredQuality.P720) { candidate, quality ->
            assertEquals(PreferredQuality.P720, quality)
            resolved += candidate
            media.copy(selectedVideoHeight = 720)
        }
        assertEquals(listOf(replacement.withoutLocalPlayback()), resolved)
        assertEquals(resolved, result.map { it.video })
        assertFalse(replacement.isSameEpisodeAs(video))
    }

    @Test
    fun automaticRankingUsesSelectedHeightAndPreservesRequestedSourceOnTies() = runBlocking {
        val fixed = other.copy(id = 12)
        val better = other.copy(id = 13)
        val result = resolveDownloadPlaybacks(video, listOf(other, fixed, better, video), PreferredQuality.Auto) { source, _ ->
            when (source) {
                fixed -> media.copy(selectedVideoHeight = 480, availableQualities = listOf(SourceQuality(2160)))
                better -> media.copy(url = "https://cdn.test/movie-1080p.mp4")
                else -> media.copy(selectedVideoHeight = 720)
            }
        }
        assertEquals(listOf(better.id, video.id, other.id, fixed.id), result.map { it.video.id })
    }

    @Test
    fun fixedQualityRejectsDowngradesEvenWithCachedOrAdvertisedAlternatives() = runBlocking {
        val cached = video.copy(sourceQualities = listOf(SourceQuality(1080)))
        for (stream in listOf(
            media.copy(selectedVideoHeight = 720, availableQualities = listOf(SourceQuality(1080))),
            media.copy(url = "https://cdn.test/movie-480p.mp4"),
            media.copy(maxVideoHeight = 720),
            media.copy(url = "https://cdn.test/movie.mpd", mimeType = "application/dash+xml", selectedVideoHeight = 480),
        )) {
            val failure = assertFailsWith<IOException> {
                resolveDownloadPlaybacks(cached, listOf(cached), PreferredQuality.P1080) { _, _ -> stream }
            }
            assertTrue(failure.message.orEmpty().contains("1080p"))
        }
        val fixed = resolveDownloadPlaybacks(cached, listOf(cached), PreferredQuality.P1080) { _, _ -> media }
        assertEquals(cached.sourceQualities, fixed.single().stream.availableQualities)
    }

    @Test
    fun cacheLooksUpOnlyUniqueEligibleSourcesAndCannotTurnAnUnknownFileIntoSeveralQualities() = runBlocking {
        val sources = listOf(video, video, other.copy(episode = "4"), other.copy(animeId = 33))
        val failure = assertFailsWith<IOException> {
            resolveDownloadPlaybacks(
                video, sources, PreferredQuality.P720,
                applyCachedQualities = { selected ->
                    assertEquals(listOf(video), selected)
                    selected.map { it.copy(sourceQualities = listOf(SourceQuality(1080), SourceQuality(720))) }
                },
            ) { _, _ -> media }
        }
        assertTrue(failure.message.orEmpty().contains("720p"))
    }

    @Test
    fun onlyManifestTransfersMayDeferUnknownHeightToTheirExactSelector() = runBlocking {
        val dash = media.copy(url = "https://cdn.test/movie.mpd", mimeType = "application/dash+xml")
        val hls = media.copy(url = "https://cdn.test/movie.m3u8", mimeType = "application/x-mpegURL")
        val direct = video.copy(id = 12)
        val result = resolveDownloadPlaybacks(video, listOf(video, other, direct), PreferredQuality.P720) { source, _ ->
            when (source) {
                other -> hls
                direct -> media
                else -> dash
            }
        }
        assertEquals(listOf(dash, hls), result.map { it.stream })
    }

    @Test
    fun nonMediaAndDisallowedTransportsCannotReachTransfer() = runBlocking {
        val streams = listOf(
            media.copy(mimeType = "text/html; charset=UTF-8"),
            media.copy(url = "file:///video.mp4"), media.copy(url = "content://local/file"),
            media.copy(url = "https://cdn.test/ads/clip.mp4"), media.copy(url = "http://cdn.test/file.mp4"),
            media.copy(url = "https://intranet.local/file.mp4"), media.copy(url = "https://@cdn.test/file.mp4"),
            media,
        )
        val candidates = streams.indices.map { video.copy(id = it + 1L) }
        val result = resolveDownloadPlaybacks(
            requested = video, videos = candidates, preferredQuality = PreferredQuality.Auto,
        ) { candidate, _ -> streams[candidate.id.toInt() - 1] }
        assertEquals(listOf(media), result.map { it.stream })
    }

    @Test
    fun deniedOrMissingPageDoesNotHideAWorkingSourceOrLoseHttpStatus() = runBlocking {
        val candidates = listOf(video, other)
        val forbidden = downloadHttpFailure(403)
        val result = resolveDownloadPlaybacks(video, candidates, PreferredQuality.Auto) { source, _ ->
            if (source == video) throw forbidden
            media
        }
        assertEquals(other, result.single().video)
        val failure = assertFailsWith<DownloadTransferFailure> {
            resolveDownloadPlaybacks(video, candidates, PreferredQuality.Auto) { source, _ ->
                if (source == video) throw forbidden
                throw IOException("No media")
            }
        }
        assertSame(forbidden, failure)
        assertEquals(403, failure.statusCode)
    }

    @Test
    fun cooldownWaitsOnlyWhenThereIsNoUsableAlternative() = runBlocking {
        val sources = listOf(video, other)
        val cooldown = DownloadSourceCoolingDown(123)
        val failure = assertFailsWith<DownloadSourceCoolingDown> {
            resolveDownloadPlaybacks(
                video, sources, PreferredQuality.Auto, waitingFor = { if (video in it) cooldown else null },
            ) { candidate, _ ->
                assertEquals(other, candidate)
                throw IOException("Missing page")
            }
        }
        assertSame(cooldown, failure)
    }

    @Test
    fun localTimeoutIsRecoverableButCallerCancellationEscapesResolutionAndSampling() = runBlocking {
        assertFailsWith<SocketTimeoutException> {
            video.resolveDownloadStream(PreferredQuality.Auto, timeoutMs = 1) { _, _ -> awaitCancellation() }
        }
        assertFailsWith<CancellationException> {
            resolveDownloadPlaybacks(video, listOf(video, other), PreferredQuality.Auto) { candidate, _ ->
                if (candidate == video) throw CancellationException("stopped")
                media
            }
        }
        assertFailsWith<CancellationException> {
            resolveSampledDownloadQualities(setOf(video.downloadPlanVoiceKey), listOf(video)) { _, _ ->
                throw CancellationException("stopped")
            }
        }
        Unit
    }

    @Test
    fun alternateTransfersReuseResolvedStreamsAndStopAtFirstSuccess() = runBlocking {
        val candidates = listOf(video, other, other.copy(id = 12))
        val resolved = mutableListOf<Long>()
        val transferred = mutableListOf<Long>()
        val playbacks = resolveDownloadPlaybacks(video, candidates, PreferredQuality.Auto) { source, _ ->
            resolved += source.id
            media.copy(url = "https://cdn.test/${source.id}.mp4")
        }
        val result = transferDownloadPlaybacks(playbacks) { playback ->
            transferred += playback.video.id
            if (playback.video == video) throw downloadHttpFailure(429)
            playback.stream.url
        }
        assertEquals(candidates.map { it.id }.sorted(), resolved.sorted())
        assertEquals(listOf(video.id, other.id), transferred)
        assertEquals("https://cdn.test/11.mp4", result)
    }

    @Test
    fun cancellationDuringTransferNeverAdvancesAndExhaustionKeepsTheOriginalError() = runBlocking {
        val playbacks = listOf(ResolvedPlayback(video, media), ResolvedPlayback(other, media))
        var calls = 0
        assertFailsWith<CancellationException> {
            transferDownloadPlaybacks<Unit>(playbacks) {
                calls++
                throw CancellationException("stop")
            }
        }
        var cancelled = false
        assertFailsWith<IllegalStateException> {
            transferDownloadPlaybacks<Unit>(playbacks, isCancelled = { cancelled }) {
                calls++
                cancelled = true
                throw IOException("Interrupted")
            }
        }
        assertEquals(2, calls)
        val limited = downloadHttpFailure(429)
        val failure = assertFailsWith<DownloadTransferFailure> {
            transferDownloadPlaybacks<Unit>(playbacks) {
                if (it.video == video) throw IOException("Unavailable")
                throw limited
            }
        }
        assertSame(limited, failure)
        assertEquals(429, failure.statusCode)
    }
}
