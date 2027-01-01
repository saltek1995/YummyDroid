package me.yummydroid.app.ui

import androidx.media3.common.Player
import androidx.media3.test.utils.FakeClock
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * Real Media3 loader/extractor/sample queues with a fake renderer and player clock.
 * Baseline means default transport/load-error policy, not a reconstruction of an earlier app version.
 * No wall-clock socket-idle timeout, hardware decoder or Compose/player recreation is simulated.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class CvhBufferingIntegrationTest {
    @Test
    fun transientForbiddenOpenRetriesTheSameHostWithinOneMediaItem() = exercise(forbiddenOpen = true)

    @Test
    fun closedConnectionAfterBufferFillResumesWithoutResettingRendererQueues() = exercise()

    @Test
    fun baselineDefaultTransportAlsoResumesClosedBodyWithoutResettingRendererQueues() = exercise(withCvh = false)

    @Test
    fun unknownLengthCleanEofRetriesThroughExtractorWithoutRendererReset() = exercise(cleanEof = true)

    @Test
    fun baselineDefaultTransportHasSameUnknownLengthCleanEofBehavior() = exercise(withCvh = false, cleanEof = true)

    @Test
    fun forbiddenResumeRetriesTheSameRangeAndHost() = exercise(resumeFailure = 403)

    @Test
    fun transientResumeFailureRetriesTheSameRangeAndHost() = exercise(resumeFailure = 500)

    @Test
    fun baselineRetriesTransientResumeFailure() = exercise(withCvh = false, resumeFailure = 500)

    private fun exercise(
        withCvh: Boolean = true,
        cleanEof: Boolean = false,
        forbiddenOpen: Boolean = false,
        resumeFailure: Int? = null,
    ) {
        val clock = FakeClock(false)
        val dispatcher = CvhDispatcher(clock, cleanEof, forbiddenOpen, resumeFailure)
        withMediaServer(dispatcher) { server ->
            fixtureClientBuilder().loopbackClient(withCvh).useFixtureClient { client ->
                val factory = client.progressiveFixtureSource(withCvh)
                    .setContinueLoadingCheckIntervalBytes(4_096)
                BufferingPlayback(clock, factory, boundedLoadControl()).use { playback ->
                    playback.prepare(server.progressiveFixtureUri("/signed/audio.m4a?token=local-fixture"))
                    val fullBufferMs = playback.awaitBufferFill(clock)
                    playback.checkQueueContinuity(clock)
                    val captured = dispatcher.captured()
                    assertTrue(captured.all { it.host == "primary.test" })
                    assertTrue(playback.loadErrors >= 1, "The original error must reach the Media3 loader")
                    checkRequests(dispatcher, captured)
                    println("CVH integration withCvh=$withCvh cleanEof=$cleanEof resumeFailure=$resumeFailure bufferMs=$fullBufferMs " +
                        "requests=$captured loadErrors=${playback.loadErrors} loadingStarts=${playback.loadingStarts} " +
                        "itemTransitions=${playback.transitions} rendererPositionResets=${playback.audio.positionResetCount} " +
                        "samples=${playback.audio.sampleBufferReadCount}")
                }
            }
        }
    }

    private class CvhDispatcher(
        private val clock: FakeClock,
        private val cleanEof: Boolean,
        val forbiddenOpen: Boolean,
        val resumeFailure: Int?,
    ) : ProgressiveFixtureDispatcher() {
        // Synthetic fixture: ffmpeg -f lavfi -i sine=frequency=440:sample_rate=44100:duration=20
        // -c:a aac -b:a 64k -movflags +faststart -fflags +bitexact -flags:a +bitexact -map_metadata -1 output.m4a
        private val bytes = mediaFixture("cvh-20s-aac.m4a")

        override fun requestTimeMs() = clock.elapsedRealtime()

        override fun respond(offset: Long): MockResponse {
            if (forbiddenOpen && captured().size == 1) {
                return MockResponse().setResponseCode(403).setBody("temporary edge failure")
            }
            if (resumeFailure != null && isFirstResume(offset)) {
                return MockResponse().setResponseCode(resumeFailure).setBody("temporary resume failure")
            }
            val response = bytes.mediaResponse(offset)
            if (!forbiddenOpen && offset == 0L) truncate(response)
            return response
        }

        private fun isFirstResume(offset: Long) = offset > 0L && captured().count { it.offset > 0L } == 1

        private fun truncate(response: MockResponse) {
            if (cleanEof) {
                // A valid final HTTP chunk leaves an incomplete MP4 sample for Media3's extractor.
                response.setChunkedBody(Buffer().write(bytes, 0, bytes.size / 2), 4_096)
            } else {
                response.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
            }
        }
    }

    private fun BufferingPlayback.awaitBufferFill(clock: FakeClock): Long {
        advancePlaybackTestClockUntil(clock, stepMs = 100L) {
            player.playbackState == Player.STATE_READY || player.playerError != null
        }
        assertNull(player.playerError)
        advancePlaybackTestClockUntil(clock, stepMs = 100L) {
            (!player.isLoading && player.totalBufferedDuration >= 4_000L) || player.playerError != null
        }
        assertNull(player.playerError)
        val fullBufferMs = player.totalBufferedDuration
        assertTrue(fullBufferMs >= 3_000L, "Expected full bounded buffer, got $fullBufferMs")
        assertTrue(fullBufferMs < 15_000L, "Fixture must not load entirely before the recovery exercise")
        return fullBufferMs
    }

    private fun BufferingPlayback.checkQueueContinuity(clock: FakeClock) {
        val queueResetCount = audio.positionResetCount
        val initialTransitions = transitions
        val initialDiscontinuities = discontinuities
        advanceWhilePaused(clock)
        play()
        advancePlaybackTestClockUntil(clock, stepMs = 100L) {
            player.currentPosition >= 12_000L || player.playerError != null
        }
        assertNull(player.playerError)
        assertEquals(queueResetCount, audio.positionResetCount)
        assertEquals(initialTransitions, transitions)
        assertEquals(initialDiscontinuities, discontinuities)
        advancePlaybackTestClockUntil(clock, stepMs = 100L) {
            player.playbackState == Player.STATE_ENDED || player.playerError != null
        }
        assertNull(player.playerError)
        assertEquals(1, transitions)
        assertEquals(queueResetCount, audio.positionResetCount)
        assertTrue(audio.sampleBufferReadCount > 800, "Real extractor samples must reach renderer queues")
        assertTrue(loadingStarts >= 2, "Playback must pass a full-buffer stop and later refill")
    }

    private fun checkRequests(dispatcher: CvhDispatcher, captured: List<ProgressiveRequest>) {
        if (dispatcher.forbiddenOpen) {
            assertEquals(listOf(0L, 0L), captured.map { it.offset })
        } else {
            assertTrue(captured.any { it.offset > 0L }, "Media3 must resume with a nonzero byte range")
        }
        if (dispatcher.resumeFailure != null) {
            assertEquals(3, captured.size)
            assertTrue(captured.drop(1).all { it.offset == captured[1].offset && it.offset > 0L })
            val times = captured.map { it.atMs }
            assertTrue(times.last() - times[times.lastIndex - 1] >= 1_000L,
                "Media3 must pace the next Range request after the failed open: $times")
        }
    }
}
