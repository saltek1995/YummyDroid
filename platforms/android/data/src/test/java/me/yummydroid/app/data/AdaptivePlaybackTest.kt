package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException

class AdaptivePlaybackTest {
    private val stream = ResolvedVideoStream("https://cdn.test/episode.mp4", "video/mp4", emptyMap())

    @Test
    fun browserRunsOnlyAfterRecoverableFailure() = runBlocking {
        var discoveries = 0
        suspend fun discover(): ResolvedVideoStream { discoveries++; return stream }
        for (route in listOf(PlaybackRoute.Page, PlaybackRoute.Kodik, PlaybackRoute.Sibnet, PlaybackRoute.Aksor, PlaybackRoute.Cvh)) {
            val before = discoveries
            assertSame(stream, route.resolveAdaptively(true, { stream }, ::discover))
            for (failure in listOf(IOException("missing episode"), PlaybackHttpException(403), SourceHttpRestricted(429), CancellationException())) {
                val thrown = assertFailsWith<Exception> { route.resolveAdaptively(true, { throw failure }, ::discover) }
                assertSame(failure, thrown)
            }
            assertFailsWith<PlayerLayoutChanged> {
                route.resolveAdaptively(false, { throw PlayerLayoutChanged("missing") }, ::discover)
            }
            assertEquals(before, discoveries)
            assertSame(stream, route.resolveAdaptively(true, { throw PlayerLayoutChanged("missing") }, ::discover))
            assertEquals(before + 1, discoveries)
        }
    }

    @Test
    fun providerRestrictionsWinOverFallbackAndAllohaDoesNotRepeatSession() = runBlocking {
        assertFailsWith<IOException> {
            PlaybackRoute.Alloha.resolveAdaptively(true, { throw IOException("session failed") }, { error("retry") })
        }
        assertSame(stream, PlaybackRoute.Alloha.resolveAdaptively(true, { throw UnsupportedAllohaBootstrap() }, { stream }))
        assertSame(stream, PlaybackRoute.Cvh.resolveAdaptively(true, { throw SerializationException("layout") }, { stream }))
        assertFailsWith<SourceHttpRestricted> {
            PlaybackRoute.Page.resolveAdaptively(true, { throw PlayerLayoutChanged("layout") }, { throw SourceHttpRestricted(429) })
        }
        Unit
    }

    @Test
    fun routesWithoutDiscoveryFallbackPropagateLayoutFailures() = runBlocking {
        for (route in listOf(PlaybackRoute.Direct, PlaybackRoute.YummyFrame, PlaybackRoute.Vk)) {
            val failure = PlayerLayoutChanged("unavailable")
            val thrown = assertFailsWith<PlayerLayoutChanged> {
                route.resolveAdaptively(true, { throw failure }, { error("Unexpected discovery for $route") })
            }
            assertSame(failure, thrown)
        }
    }

    @Test
    fun failedDiscoveryPreservesBothCausesUnlessItReplacesAnUnsupportedBootstrap() = runBlocking {
        val layout = PlayerLayoutChanged("missing player")
        val discovery = IOException("page unavailable")
        val pageFailure = assertFailsWith<PlayerLayoutChanged> {
            PlaybackRoute.Page.resolveAdaptively(true, { throw layout }, { throw discovery })
        }
        assertSame(layout, pageFailure)
        // Coroutine stack-trace recovery may wrap the exception across the timeout boundary.
        val cause = pageFailure.suppressed.single()
        assertTrue(generateSequence(cause) { it.cause }.any { it === discovery })

        val bootstrapFailure = assertFailsWith<IOException> {
            PlaybackRoute.Alloha.resolveAdaptively(true, { throw UnsupportedAllohaBootstrap() }, { throw discovery })
        }
        assertSame(discovery, bootstrapFailure)
    }

    @Test
    fun cancelledDiscoveryStopsResolutionWithoutHidingCancellationBehindTheLayoutFailure() = runBlocking {
        val cancelled = CancellationException("viewer changed episode")
        val thrown = assertFailsWith<CancellationException> {
            PlaybackRoute.Cvh.resolveAdaptively(true, { throw PlayerLayoutChanged("layout") }, { throw cancelled })
        }
        assertSame(cancelled, thrown)
    }

    @Test
    fun manifestSurvivesSubsequentMp4SegmentCapture() {
        val manifest = CapturedPlayback("https://cdn.test/index.mpd", "application/dash+xml", emptyMap(), null)
        val segment = CapturedPlayback("https://cdn.test/video-init.mp4", "video/mp4", emptyMap(), null)
        assertSame(manifest, manifest.mergeWith(segment))
        assertSame(manifest, segment.mergeWith(manifest))
        val captured = manifest.copy(url = "https://cdn.test/?resource=video.mpd", mimeType = null)
        assertSame(captured, captured.mergeWith(segment.copy(url = "https://cdn.test/init.webm")))
        assertFalse("https://cdn.test/video.mkv?ref=video.mpd".looksLikeAdaptiveStreamUrl())
    }
}
