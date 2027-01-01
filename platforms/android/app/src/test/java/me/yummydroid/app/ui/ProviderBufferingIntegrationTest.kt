package me.yummydroid.app.ui

import androidx.media3.common.Player
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.robolectric.RobolectricUtil
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.ResolvedVideoStream
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Exercises production HTTP headers and per-provider load policy with real Media3 HLS/MP4 queues.
 * Provider credentials, Alloha WebSocket leases, websites, hardware audio and real idle timeouts
 * are not simulated. These tests do not establish audible volume or real-provider availability.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ProviderBufferingIntegrationTest {
    @Test fun allohaHlsRecoversSeriesOfForbiddenResponses() = exercise(PlaybackProvider.Alloha, failureStatus = 403, transientFailures = 3)
    @Test fun cvhHlsRecoversSeriesOfForbiddenResponses() = exercise(PlaybackProvider.Cvh, failureStatus = 403, transientFailures = 3)
    @Test fun kodikHlsRecoversSeriesOfForbiddenResponses() = exercise(PlaybackProvider.Kodik, failureStatus = 403, transientFailures = 3)
    @Test fun aksorHlsRecoversSeriesOfForbiddenResponses() = exercise(PlaybackProvider.Aksor, failureStatus = 403, transientFailures = 3)
    @Test fun sibnetHlsRecoversSeriesOfForbiddenResponses() = exercise(PlaybackProvider.Sibnet, failureStatus = 403, transientFailures = 3)

    @Test fun allohaHlsRecoversTransientSegmentFailure() = exercise(PlaybackProvider.Alloha)
    @Test fun kodikHlsRecoversTransientSegmentFailure() = exercise(PlaybackProvider.Kodik)
    @Test fun aksorHlsRecoversTransientSegmentFailure() = exercise(PlaybackProvider.Aksor)
    @Test fun sibnetHlsRecoversTransientSegmentFailure() = exercise(PlaybackProvider.Sibnet)

    @Test fun allohaMp4ResumesTruncatedBodyAndTransientFailure() = exercise(PlaybackProvider.Alloha, hls = false)
    @Test fun kodikMp4ResumesTruncatedBodyAndTransientFailure() = exercise(PlaybackProvider.Kodik, hls = false)
    @Test fun aksorMp4ResumesTruncatedBodyAndTransientFailure() = exercise(PlaybackProvider.Aksor, hls = false)
    @Test fun sibnetMp4ResumesTruncatedBodyAndTransientFailure() = exercise(PlaybackProvider.Sibnet, hls = false)

    @Test fun allohaHlsRateLimitIsTerminalWithoutRequestFlood() = exercise(PlaybackProvider.Alloha, terminal = true)
    @Test fun kodikHlsRateLimitIsTerminalWithoutRequestFlood() = exercise(PlaybackProvider.Kodik, terminal = true)
    @Test fun aksorHlsRateLimitIsTerminalWithoutRequestFlood() = exercise(PlaybackProvider.Aksor, terminal = true)
    @Test fun sibnetHlsRateLimitIsTerminalWithoutRequestFlood() = exercise(PlaybackProvider.Sibnet, terminal = true)

    @Test fun allohaHlsRetriesTransientForbiddenSegment() = exercise(PlaybackProvider.Alloha, failureStatus = 403)
    @Test fun kodikHlsRetriesTransientForbiddenSegment() = exercise(PlaybackProvider.Kodik, failureStatus = 403)
    @Test fun aksorHlsRetriesTransientForbiddenSegment() = exercise(PlaybackProvider.Aksor, failureStatus = 403)
    @Test fun sibnetHlsRetriesTransientForbiddenSegment() = exercise(PlaybackProvider.Sibnet, failureStatus = 403)
    @Test fun kodikHlsPermanentForbiddenFailsWhenBufferedSamplesRunOut() =
        exercise(PlaybackProvider.Kodik, terminal = true, failureStatus = 403, permanentFailure = true)
    @Test fun sibnetHlsPermanentForbiddenFailsWhenBufferedSamplesRunOut() =
        exercise(PlaybackProvider.Sibnet, terminal = true, failureStatus = 403, permanentFailure = true)

    private data class CapturedRequest(val path: String, val offset: Long, val referer: String?, val userAgent: String?, val fixture: String?)

    private fun exercise(provider: PlaybackProvider, hls: Boolean = true, terminal: Boolean = false,
        failureStatus: Int = if (terminal) 429 else 500, permanentFailure: Boolean = false,
        transientFailures: Int = 1) {
        val scenario = ProviderScenario(provider, hls, terminal, failureStatus, permanentFailure, transientFailures)
        val dispatcher = ProviderDispatcher(scenario)
        withMediaServer(dispatcher) { server ->
            val uri = server.url(if (hls) "/hls/index.m3u8" else "/media/audio.m4a")
            val stream = ResolvedVideoStream(
                uri.toString(), if (hls) "application/x-mpegURL" else "audio/mp4",
                mapOf("Referer" to "https://fixture-origin.test/", "User-Agent" to "ProviderFixture/1", "X-Fixture" to provider.name),
                provider = provider,
            )
            val clock = FakeClock(true)
            withProviderPlayback(stream, hls, clock, boundedLoadControl()) {
                prepare(stream.url)
                val fullBufferMs = awaitBoundedBuffer(provider)
                checkPlayback(clock, scenario)
                val captured = dispatcher.captured()
                checkRequests(scenario, captured, loadErrors)
                println("Provider integration provider=$provider hls=$hls status=$failureStatus terminal=$terminal bufferMs=$fullBufferMs " +
                    "requests=${captured.map { it.path to it.offset }} loadErrors=$loadErrors loadingStarts=$loadingStarts " +
                    "itemTransitions=$transitions rendererResets=${audio.positionResetCount} samples=${audio.sampleBufferReadCount}")
            }
        }
    }

    private data class ProviderScenario(
        val provider: PlaybackProvider,
        val hls: Boolean,
        val terminal: Boolean,
        val failureStatus: Int,
        val permanentFailure: Boolean,
        val transientFailures: Int,
    )

    private class ProviderDispatcher(private val scenario: ProviderScenario) : Dispatcher() {
        private val requests = Collections.synchronizedList(mutableListOf<CapturedRequest>())
        private val mp4 = mediaFixture("cvh-20s-aac.m4a")
        private var failedRequestCount = 0

        fun captured() = synchronized(requests) { requests.toList() }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.mediaFileName
            val offset = request.mediaOffset
            requests += CapturedRequest(
                path, offset, request.getHeader("Referer"), request.getHeader("User-Agent"), request.getHeader("X-Fixture"),
            )
            val failurePoint = if (scenario.hls) path == "segment004.m4s" else offset > 0L
            if (failurePoint && (scenario.permanentFailure || failedRequestCount < scenario.transientFailures)) {
                failedRequestCount++
                return MockResponse().setResponseCode(scenario.failureStatus).setBody("fixture transient failure")
            }
            if (scenario.hls) return hlsFixtureResponse("provider-hls", path, offset)
            val response = mp4.mediaResponse(offset)
            if (offset == 0L) response.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
            return response
        }
    }

    private fun BufferingPlayback.awaitBoundedBuffer(provider: PlaybackProvider): Long {
        TestPlayerRunHelper.advance(player).ignoringNonFatalErrors().untilState(Player.STATE_READY)
        // HLS briefly reports loading=false between segments. Wait for the load-control stop.
        RobolectricUtil.runMainLooperUntil {
            (player.totalBufferedDuration >= 4_000L && !player.isLoading) || player.playerError != null
        }
        assertNull(player.playerError)
        val fullBufferMs = player.totalBufferedDuration
        assertTrue(fullBufferMs in 3_000L..14_999L, "Expected bounded buffer for $provider, got $fullBufferMs")
        return fullBufferMs
    }

    private fun BufferingPlayback.checkPlayback(clock: FakeClock, scenario: ProviderScenario) {
        val initialResets = audio.positionResetCount
        val initialDiscontinuities = discontinuities
        advanceWhilePaused(clock)
        if (scenario.terminal) {
            play()
            val error = TestPlayerRunHelper.advance(player).ignoringNonFatalErrors().untilPlayerError()
            assertEquals(scenario.failureStatus, error.playbackHttpDetails()?.statusCode)
        } else {
            TestPlayerRunHelper.play(player).ignoringNonFatalErrors().untilState(Player.STATE_ENDED)
            assertNull(player.playerError)
            assertTrue(audio.sampleBufferReadCount > 800)
            assertTrue(loadingStarts >= 2)
            assertEquals(initialResets, audio.positionResetCount)
            assertEquals(initialDiscontinuities, discontinuities)
        }
        assertEquals(1, transitions)
    }

    private fun checkRequests(scenario: ProviderScenario, captured: List<CapturedRequest>, loadErrors: Int) {
        assertTrue(captured.all {
            it.referer == "https://fixture-origin.test/" && it.userAgent == "ProviderFixture/1" && it.fixture == scenario.provider.name
        })
        if (scenario.hls) {
            checkSegmentRequests(scenario, captured, loadErrors)
        } else {
            assertEquals(2 + scenario.transientFailures, captured.size)
            assertTrue(captured[1].offset > 0L)
            assertTrue(captured.drop(1).all { it.offset == captured[1].offset })
            assertEquals(1 + scenario.transientFailures, loadErrors)
        }
    }

    private fun checkSegmentRequests(scenario: ProviderScenario, captured: List<CapturedRequest>, loadErrors: Int) {
        val expectedErrors = when {
            scenario.permanentFailure -> 4
            scenario.terminal -> 1
            else -> scenario.transientFailures
        }
        val expectedAttempts = if (scenario.terminal || scenario.permanentFailure) expectedErrors else expectedErrors + 1
        assertEquals(expectedAttempts, captured.count { it.path == "segment004.m4s" })
        assertTrue(captured.size <= 13 + scenario.transientFailures, "Unexpected request retry loop: $captured")
        assertEquals(expectedErrors, loadErrors)
    }
}
