package me.yummydroid.app.ui

import androidx.media3.common.Player
import androidx.media3.test.utils.FakeClock
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.PlayerBufferPreset
import me.yummydroid.app.data.ResolvedVideoStream
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Real loaders/extractors/sample queues and the actual Standard 35s/70s load-control preset.
 * Fake renderer/player clock; loopback synthetic media; no provider credentials, leases,
 * CVH advertised-host routing, hardware output, Compose recreation or real socket-idle timing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class BufferedRetryIntegrationTest {
    @Test fun cvhHlsKeepsHealthyQueueAcrossFourForbiddenResponses() = exercise(PlaybackProvider.Cvh)
    @Test fun allohaHlsKeepsHealthyQueueAcrossFourForbiddenResponses() = exercise(PlaybackProvider.Alloha)
    @Test fun kodikHlsKeepsHealthyQueueAcrossFourForbiddenResponses() = exercise(PlaybackProvider.Kodik)
    @Test fun aksorHlsKeepsHealthyQueueAcrossFourForbiddenResponses() = exercise(PlaybackProvider.Aksor)
    @Test fun sibnetHlsKeepsHealthyQueueAcrossFourForbiddenResponses() = exercise(PlaybackProvider.Sibnet)
    @Test fun cvhMp4KeepsHealthyQueueAcrossFourForbiddenResumeResponses() = exercise(PlaybackProvider.Cvh, hls = false)
    @Test fun allohaMp4KeepsHealthyQueueAcrossFourForbiddenResumeResponses() = exercise(PlaybackProvider.Alloha, hls = false)
    @Test fun ordinaryServerErrorsControlKeepsHealthyQueueAcrossFourResponses() = exercise(PlaybackProvider.Cvh, failureStatus = 500)

    private data class RequestObservation(val path: String, val offset: Long, val atMs: Long)
    private data class FailureObservation(val atMs: Long, val bufferedMs: Long, val loadStopped: Boolean)

    private class RetryDispatcher(
        val clock: FakeClock,
        val hls: Boolean,
        val failureStatus: Int,
    ) : Dispatcher() {
        private val mp4 = mediaFixture("long-buffer/audio.m4a")
        private val failureRequests = Collections.synchronizedList(mutableListOf<RequestObservation>())

        fun attempts() = synchronized(failureRequests) { failureRequests.toList() }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.mediaFileName
            val offset = request.mediaOffset
            val target = if (hls) path == "segment008.m4s" else offset > 0L
            if (target) {
                failureRequests += RequestObservation(path, offset, clock.elapsedRealtime())
                if (failureRequests.size <= 4) {
                    return MockResponse().setResponseCode(failureStatus).setBody("temporary fixture refusal")
                }
            }
            return when {
                hls -> hlsFixtureResponse("long-buffer", path, offset)
                offset == 0L -> mp4.truncatedResponse((mp4.size * 85L / 100L).toInt(), "audio/mp4")
                else -> mp4.mediaResponse(offset)
            }
        }
    }

    private fun exercise(provider: PlaybackProvider, hls: Boolean = true, failureStatus: Int = 403) {
        val clock = FakeClock(false)
        val dispatcher = RetryDispatcher(clock, hls, failureStatus)
        withMediaServer(dispatcher) { server ->
            val uri = server.url(if (hls) "/index.m3u8" else "/audio.m4a")
            val stream = ResolvedVideoStream(
                uri.toString(), if (hls) "application/x-mpegURL" else "audio/mp4",
                mapOf("User-Agent" to "BufferedRetryFixture/1", "Referer" to "https://fixture.test/"),
                provider = provider,
            )
            withProviderPlayback(stream, hls, clock, PlayerBufferPreset.Standard.toLoadControl()) {
                checkRecovery(stream, dispatcher)
            }
        }
    }

    private fun BufferingPlayback.checkRecovery(stream: ResolvedVideoStream, dispatcher: RetryDispatcher) {
        val failures = mutableListOf<FailureObservation>()
        val clock = dispatcher.clock
        val failureStatus = dispatcher.failureStatus
        onFailure = { eventTime, error, wasCanceled ->
            if (error.playbackHttpDetails()?.statusCode == failureStatus) {
                failures += FailureObservation(eventTime.realtimeMs, eventTime.totalBufferedDurationMs, wasCanceled)
            }
        }
        var initialBufferMs = 0L
        try {
            prepare(stream.url)
            advanceUntil(clock) { player.playbackState == Player.STATE_READY || player.playerError != null }
            advanceUntil(clock) {
                (player.totalBufferedDuration >= PlayerBufferPreset.Standard.maxBufferMs && !player.isLoading) ||
                    player.playerError != null
            }
            assertNull(player.playerError)
            initialBufferMs = player.totalBufferedDuration
            assertTrue(initialBufferMs >= 70_000L, "Standard preset never filled: $initialBufferMs")
            assertTrue(initialBufferMs < 95_000L, "Must stop before the selected failure point")
            val initialResets = audio.positionResetCount
            val initialDiscontinuities = discontinuities
            play()
            advanceUntil(clock) { player.playbackState == Player.STATE_ENDED || player.playerError != null }
            assertNull(player.playerError)
            checkAttempts(dispatcher, failures)
            assertEquals(0, rebufferCount)
            assertEquals(1, transitions)
            assertEquals(initialResets, audio.positionResetCount)
            assertEquals(initialDiscontinuities, discontinuities)
            assertTrue(audio.sampleBufferReadCount > 5_000)
            assertTrue(loadingStarts >= 2)
        } finally {
            println("Buffered retry provider=${stream.provider} hls=${dispatcher.hls} status=$failureStatus initialBufferMs=$initialBufferMs " +
                "failureRequests=${dispatcher.attempts()} failures=$failures " +
                "positionMs=${player.currentPosition} bufferMs=${player.totalBufferedDuration} error=${player.playerError?.errorCodeName} " +
                "bufferingAfterPlay=$rebufferCount transitions=$transitions rendererResets=${audio.positionResetCount} " +
                "samples=${audio.sampleBufferReadCount} loadingStarts=$loadingStarts")
        }
    }

    private fun checkAttempts(dispatcher: RetryDispatcher, failures: List<FailureObservation>) {
        assertEquals(4, failures.size)
        assertTrue(failures.all { it.bufferedMs > 0L }, "Each transient error must occur with queued media: $failures")
        assertTrue(failures.none { it.loadStopped }, "Temporary failure must not stop the load: $failures")
        val attempts = dispatcher.attempts()
        assertEquals(5, attempts.size)
        if (dispatcher.failureStatus == 403) {
            assertTrue(attempts.zipWithNext().all { (before, after) -> after.atMs - before.atMs >= 2_000L },
                "Retries must be paced by at least 2s on the player clock: $attempts")
        }
        if (!dispatcher.hls) assertTrue(attempts.all { it.offset == attempts.first().offset && it.offset > 0L })
    }

    private fun advanceUntil(clock: FakeClock, condition: () -> Boolean) {
        advancePlaybackTestClockUntil(clock, stepMs = 100L, condition = condition)
    }
}
