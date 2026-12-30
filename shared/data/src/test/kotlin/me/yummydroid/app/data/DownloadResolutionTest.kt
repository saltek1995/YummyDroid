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
    fun playbackOnlyFormatReachesBothQualityPickersWithoutASecondSource() = runBlocking {
        val frame = video.copy(player = "VK", url = "https://ru.yummyani.me/iframeVK.html?episode=1")
        val calls = mutableListOf<Long>()
        val resolve: suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream = { item, _ ->
            calls += item.id
            throw UnsupportedDownloadFormat()
        }
        assertFailsWith<UnsupportedDownloadFormat> {
            resolveSampledDownloadQualities(setOf(frame.downloadPlanVoiceKey), listOf(frame), resolve = resolve)
        }
        assertFailsWith<UnsupportedDownloadFormat> {
            resolveAvailableDownloadQualities(frame, listOf(frame, other), allEpisodes = false, resolve = resolve)
        }
        assertEquals(listOf(frame.id, frame.id), calls)
    }

    @Test
    fun yummyNeverUsesCachedDownloadQualityOrProbesAndASecondProviderKeepsItsOwnQuality() = runBlocking {
        val frame = video.copy(
            player = "Yummy", url = "https://yummyplayer.me/player/4/1?default_audio=5",
            sourceQualities = listOf(SourceQuality(1080)),
        )
        for (item in listOf(frame, frame.copy(url = "https://media.test/1080p.mp4"))) {
            val voices = setOf(item.downloadPlanVoiceKey)
            val mixed = listOf(item, other.copy(sourceQualities = listOf(SourceQuality(720))))
            assertTrue(listOf(item).knownSourceQualityHeights().isEmpty())
            assertTrue(resolveSampledDownloadQualities(voices, listOf(item)) { _, _ -> error("probe") }.isEmpty())
            assertEquals(mapOf(item.downloadPlanVoiceKey to listOf(PreferredQuality.P720)),
                resolveSampledDownloadQualities(voices, mixed) { _, _ -> error("probe") })
            assertTrue(resolveAvailableDownloadQualities(item, mixed, true) { _, _ -> error("probe") }.isEmpty())
            assertFalse(item.canMaybeProvideDownloadQuality(PreferredQuality.P1080))
            assertFailsWith<IOException> {
                resolveDownloadPlaybacks(item, mixed, PreferredQuality.P720) { _, _ -> error("transfer") }
            }
        }
    }

    @Test
    fun staleVkPlaybackCacheCannotHideAChangeToTheAvailableDownloadFormat() = runBlocking {
        val frame = video.copy(
            player = "VK", url = "https://ru.yummyani.me/iframeVK.html?episode=1",
            sourceQualities = listOf(SourceQuality(1080)),
        )
        val options = resolveAvailableDownloadQualities(frame, listOf(frame), allEpisodes = false) { candidate, _ ->
            assertEquals(frame, candidate)
            media.copy(selectedVideoHeight = 720)
        }
        assertEquals(listOf(PreferredQuality.P720), options)
        assertTrue(frame.canMaybeProvideDownloadQuality(PreferredQuality.P720))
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
    fun qualityCoverageIntersectsOnlyEpisodesFromTheSelectedProviderAndVoice() = runBlocking {
        val first = video.copy(sourceQualities = listOf(SourceQuality(1080), SourceQuality(720)))
        val second = other.copy(episode = "", sourceQualities = listOf(SourceQuality(480)))
        val next = first.copy(id = 12, episode = "4", sourceQualities = listOf(SourceQuality(720)))
        val sources = listOf(
            second, first.copy(id = 13, sourceQualities = listOf(SourceQuality(480))), first, next,
            next.copy(id = 14, episode = "5", playerId = 99, sourceQualities = emptyList()),
            other.copy(id = 15, episode = "6"), next.copy(id = 16, episode = "7", dubbing = "Other"),
        )
        assertEquals(listOf(first, next), sources.downloadQualityCandidatesFor(first, allEpisodes = true))
        suspend fun qualities(all: Boolean) = resolveAvailableDownloadQualities(first, sources, all) { _, _ ->
            error("A cached source was fetched")
        }
        assertEquals(listOf(PreferredQuality.P1080, PreferredQuality.P720), qualities(false))
        assertEquals(listOf(PreferredQuality.P720), qualities(true))
    }

    @Test
    fun refreshedUrlMustMatchTheSelectedVideoAndNeverUsesTheLocalFile() = runBlocking {
        val replacement = video.copy(
            episode = " ", index = 3, dubbing = "  Studio  ONE ", url = "https://player.test/episode?new",
            localPlaybackUrl = "file:///local.mp4", localMimeType = "video/mp4", localBytes = 250,
            localFiles = listOf(OfflineVideoFile("file:///second.mp4", "video/mp4", 125, "480p", "voice", "player")),
        )
        val sources = listOf(
            other, video.copy(id = 20), video.copy(animeId = 13), video.copy(episode = "4"),
            video.copy(dubbing = "Another"), video.copy(episode = "", index = 2),
            video.copy(playerId = 99), video.copy(player = "Other"), replacement, replacement,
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
    fun autoCannotProbeOtherVideosAndMissingSelectionFailsBeforeResolution() = runBlocking {
        val sameProvider = video.copy(id = 13, sourceQualities = listOf(SourceQuality(2160)))
        val others = listOf(other, sameProvider)
        val result = resolveDownloadPlaybacks(video, others + video, PreferredQuality.Auto) { source, _ ->
            assertEquals(video, source)
            media.copy(selectedVideoHeight = 720)
        }
        assertEquals(video, result.single().video)
        assertFailsWith<IOException> {
            resolveDownloadPlaybacks(video, others, PreferredQuality.Auto) { _, _ -> kotlin.test.fail("Substituted video") }
        }
        Unit
    }

    @Test
    fun fixedQualityRejectsDowngradesEvenWithCachedOrAdvertisedAlternatives() = runBlocking {
        val cached = video.copy(sourceQualities = listOf(SourceQuality(1080)))
        for (stream in listOf(
            media.copy(selectedVideoHeight = 720, availableQualities = listOf(SourceQuality(1080))),
            media.copy(url = "https://cdn.test/movie-480p.mp4"),
            media.copy(maxVideoHeight = 720),
            media.copy(maxVideoHeight = 1080, availableQualities = listOf(SourceQuality(720), SourceQuality(1080))),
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
        for (stream in listOf(dash, hls)) {
            val result = resolveDownloadPlaybacks(video, listOf(video), PreferredQuality.P720) { _, _ -> stream }
            assertEquals(stream, result.single().stream)
        }
        assertFailsWith<IOException> {
            resolveDownloadPlaybacks(video, listOf(video), PreferredQuality.P720) { _, _ -> media }
        }
        Unit
    }

    @Test
    fun nonMediaAndDisallowedTransportsCannotReachTransfer() = runBlocking {
        val streams = listOf(
            media.copy(mimeType = "text/html; charset=UTF-8"),
            media.copy(url = "file:///video.mp4"), media.copy(url = "content://local/file"),
            media.copy(url = "https://cdn.test/ads/clip.mp4"), media.copy(url = "http://cdn.test/file.mp4"),
            media.copy(url = "https://intranet.local/file.mp4"), media.copy(url = "https://@cdn.test/file.mp4"),
        )
        for (stream in streams) {
            assertFailsWith<IOException> {
                resolveDownloadPlaybacks(video, listOf(video), PreferredQuality.Auto) { _, _ -> stream }
            }
        }
    }

    @Test
    fun providerRefusalPreservesHttpStatusAndDoesNotProbeAWorkingAlternative() = runBlocking {
        val candidates = listOf(video, other)
        val forbidden = downloadHttpFailure(403)
        val resolved = mutableListOf<Long>()
        val failure = assertFailsWith<DownloadTransferFailure> {
            resolveDownloadPlaybacks(video, candidates, PreferredQuality.Auto) { source, _ ->
                resolved += source.id
                if (source == video) throw forbidden
                media
            }
        }
        assertEquals(listOf(video.id), resolved)
        assertSame(forbidden, failure)
        assertEquals(403, failure.statusCode)
    }

    @Test
    fun cooldownOfSelectedVideoPreventsAllResolution() = runBlocking {
        val sources = listOf(video, other)
        val cooldown = DownloadSourceCoolingDown(123)
        val failure = assertFailsWith<DownloadSourceCoolingDown> {
            resolveDownloadPlaybacks(
                video, sources, PreferredQuality.Auto, waitingFor = { assertEquals(listOf(video), it); cooldown },
            ) { _, _ -> error("Source is cooling down") }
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
    fun resolvingAndTransferringStripAdditionalAddressesButKeepTheSelectedTrackAndHeaders() = runBlocking {
        val selected = media.copy(
            selectedVideoHeight = 1080, providerAudioId = "dub", headers = mapOf("Referer" to "https://player.test/"),
            availableQualities = listOf(SourceQuality(1080), SourceQuality(720)),
        )
        val withAlternatives = selected.copy(alternatives = listOf(
            PlaybackStreamAlternative("https://mirror.test/hd.mp4", "video/mp4", emptyMap(), 1080, "dub"),
            PlaybackStreamAlternative("https://mirror.test/low.mp4", "video/mp4", emptyMap(), 720, "dub"),
        ))
        val result = resolveDownloadPlaybacks(video, listOf(video), PreferredQuality.P1080) { _, _ -> withAlternatives }
        assertEquals(selected, result.single().stream)
        val raw = listOf(ResolvedPlayback(video, withAlternatives))
        val transferred = transferDownloadPlaybacks(raw) { it.stream }
        assertEquals(selected, transferred)
    }

    @Test
    fun failedTransferDoesNotAttemptAnyOtherAddressOrLoseTheOriginalError() = runBlocking {
        val source = media.copy(alternatives = listOf(
            PlaybackStreamAlternative("https://mirror.test/video.mp4", "video/mp4", emptyMap()),
        ))
        val playbacks = listOf(ResolvedPlayback(video, source))
        val failures = listOf(IOException("disk full"), CancellationException("stopped"), SocketTimeoutException()) +
            listOf(403, 404, 410, 429, 502).map(::downloadHttpFailure)
        for (failure in failures) {
            val addresses = mutableListOf<String>()
            val thrown = runCatching {
                transferDownloadPlaybacks<Unit>(playbacks) { playback ->
                    addresses += playback.stream.url
                    throw failure
                }
            }.exceptionOrNull()
            assertSame(failure, thrown)
            assertEquals(listOf(source.url), addresses)
        }
    }

    @Test
    fun ambiguousOrMissingSelectionCannotStartTransfer() = runBlocking {
        val candidates = listOf(ResolvedPlayback(video, media), ResolvedPlayback(other, media))
        for (playbacks in listOf(emptyList(), candidates)) {
            assertFailsWith<IOException> {
                transferDownloadPlaybacks<Unit>(playbacks) { kotlin.test.fail("No single selection") }
            }
        }
    }

    @Test
    fun cancellationBeforeOrDuringTransferStopsTheWriter() = runBlocking {
        val playbacks = listOf(ResolvedPlayback(video, media))
        var calls = 0
        assertFailsWith<IllegalStateException> {
            transferDownloadPlaybacks(playbacks, isCancelled = { true }) { calls++ }
        }
        var cancelled = false
        assertFailsWith<IllegalStateException> {
            transferDownloadPlaybacks<Unit>(playbacks, isCancelled = { cancelled }) {
                calls++
                cancelled = true
                throw IOException("Interrupted")
            }
        }
        assertEquals(1, calls)
    }
}
