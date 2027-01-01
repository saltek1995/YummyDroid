package me.yummydroid.app.ui

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.Clock
import androidx.media3.test.utils.FakeRenderer
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PlayerBufferPreset
import me.yummydroid.app.data.defaultVideoPlaybackClient
import me.yummydroid.app.data.defaultVideoResolveClient
import okhttp3.mockwebserver.MockResponse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSystemClock

/**
 * Actual wall time: real sockets, call deadlines, MP4 extraction and A/V queues.
 * Clock.DEFAULT reads Robolectric's Android clock, paced 1:1 from System.nanoTime below because
 * PAUSED mode otherwise freezes it. Only the dedicated 3x test changes the player speed. FakeRenderer consumes
 * encoded samples: hardware decoding/output, provider authentication and TV performance are absent.
 * Baseline reconstructs the v1.4.50 transport/policy settings, not that entire app revision.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class RealTimeBufferingIntegrationTest {
    @Test fun baselineTwentySecondCallDeadlineRefillsRealTimeAv() = exercise(current = false)
    @Test fun currentUnlimitedCallDeadlineRefillsRealTimeAv() = exercise(current = true)
    @Test fun currentMaximumBufferResumesAcrossLongIdle() = exercise(current = true, maximum = true)

    @Test fun tripleSpeedRecoversTruncatedStreamWithoutRebuffer() =
        exercise(current = true, maximum = true, speed = 3f)

    private fun exercise(current: Boolean, maximum: Boolean = false, speed: Float = 1f) {
        val fixture = RealTimeFixture(maximum)
        withMediaServer(fixture) { server ->
            val baseClient = if (current) defaultVideoPlaybackClient() else defaultVideoResolveClient()
            baseClient.newBuilder().loopbackClient(current).useFixtureClient { client ->
                assertEquals(if (current) 0 else 20_000, client.callTimeoutMillis)
                // Deliberately retain Media3's default 1MiB continueLoadingCheckIntervalBytes.
                val factory = client.progressiveFixtureSource(current)
                val video = FakeRenderer(C.TRACK_TYPE_VIDEO)
                BufferingPlayback(Clock.DEFAULT, factory, fixture.preset.toLoadControl(), video).use { playback ->
                    playback.checkRefill(server.progressiveFixtureUri("/fixture.mp4"), current, fixture, video, speed)
                }
            }
        }
    }

    private class RealTimeFixture(val maximum: Boolean) : ProgressiveFixtureDispatcher() {
        private val started = System.nanoTime()
        val durationSeconds = if (maximum) 540L else 180L
        val preset = if (maximum) PlayerBufferPreset.Maximum else PlayerBufferPreset.Standard
        private val media = mediaFixture("realtime-buffer/av-${durationSeconds}s.mp4")

        fun wallMs() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        override fun requestTimeMs() = wallMs()

        override fun respond(offset: Long): MockResponse {
            // Cut off 75% into constant-bitrate A/V, beyond the maximum buffer plus the
            // production 1MiB extraction interval. The body ends before Content-Length.
            return if (offset == 0L) media.truncatedResponse(media.size * 3 / 4, "video/mp4")
            else media.mediaResponse(offset, "video/mp4")
        }
    }

    private class WallClockPlayback(private val player: Player, private val fixture: RealTimeFixture) {
        private var lastTick = System.nanoTime()

        fun waitFor(condition: () -> Boolean) {
            while (!condition() && player.playerError == null) {
                check(fixture.wallMs() < (fixture.durationSeconds + 60L) * 1_000L) { "Wall-clock test deadline exceeded" }
                Thread.sleep(10)
                val now = System.nanoTime()
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(now - lastTick)
                if (elapsedMs > 0) {
                    ShadowSystemClock.advanceBy(Duration.ofMillis(elapsedMs))
                    lastTick += TimeUnit.MILLISECONDS.toNanos(elapsedMs)
                }
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertNull(player.playerError)
        }
    }

    private fun BufferingPlayback.checkRefill(
        uri: String, current: Boolean, fixture: RealTimeFixture, video: FakeRenderer, speed: Float,
    ) {
        val preset = fixture.preset
        onLoading = { isLoading ->
            println("realtime current=$current wall=${fixture.wallMs()} loading=$isLoading pos=${player.currentPosition} buf=${player.totalBufferedDuration}")
        }
        onFailure = { eventTime, error, wasCanceled ->
            println("realtime current=$current wall=${fixture.wallMs()} loadError=${error.javaClass.simpleName} stopped=$wasCanceled pos=${player.currentPosition} buf=${eventTime.totalBufferedDurationMs}")
        }
        val clock = WallClockPlayback(player, fixture)
        try {
            prepare(uri)
            clock.waitFor {
                player.playbackState == Player.STATE_READY && !player.isLoading && player.totalBufferedDuration >= preset.maxBufferMs
            }
            val fullBuffer = player.totalBufferedDuration
            assertTrue(fullBuffer >= preset.maxBufferMs, "$preset buffer never filled: $fullBuffer")
            assertTrue(fullBuffer < if (fixture.maximum) 378_000L else 130_000L, "Body must fail after the initial fill: $fullBuffer")
            val videoResets = video.positionResetCount
            val audioResets = audio.positionResetCount
            player.setPlaybackSpeed(speed)
            val playAt = fixture.wallMs()
            play()
            clock.waitFor { player.playbackState == Player.STATE_ENDED }
            checkElapsed(fixture.wallMs() - playAt, fixture.durationSeconds, speed)
            checkQueues(fixture.maximum, video, videoResets, audioResets)
            val captured = fixture.captured()
            assertTrue(captured.any { it.offset > 0L }, "Media3 must resume the body using Range")
            assertTrue(captured.all { it.host == "primary.test" })
            println("realtime COMPLETE current=$current preset=$preset fullBuffer=$fullBuffer wall=${fixture.wallMs()} rebuffers=$rebufferCount videoSamples=${video.sampleBufferReadCount} audioSamples=${audio.sampleBufferReadCount}")
        } finally {
            println("realtime FINAL current=$current preset=$preset wall=${fixture.wallMs()} pos=${player.currentPosition} buffer=${player.totalBufferedDuration} state=${player.playbackState} error=${player.playerError?.errorCodeName} requests=${fixture.captured()} loadingStarts=$loadingStarts loadErrors=$loadErrors rebuffers=$rebufferCount transitions=$transitions videoResets=${video.positionResetCount} audioResets=${audio.positionResetCount}")
        }
    }

    private fun BufferingPlayback.checkElapsed(elapsed: Long, durationSeconds: Long, speed: Float) {
        val expectedMs = (durationSeconds * 1_000L / speed).toLong()
        assertTrue(elapsed >= expectedMs - 5_000L, "Playback finished too early: $elapsed ms at $speed")
        if (speed > 1f) {
            assertEquals(speed, player.playbackParameters.speed)
            assertTrue(elapsed <= expectedMs + 12_000L, "Playback fell behind: $elapsed ms at $speed")
        }
    }

    private fun BufferingPlayback.checkQueues(maximum: Boolean, video: FakeRenderer, videoResets: Int, audioResets: Int) {
        assertEquals(1, transitions)
        assertEquals(videoResets, video.positionResetCount)
        assertEquals(audioResets, audio.positionResetCount)
        assertTrue(video.sampleBufferReadCount >= if (maximum) 13_490 else 4_490)
        assertTrue(audio.sampleBufferReadCount >= if (maximum) 25_300 else 8_400)
        assertTrue(loadingStarts >= if (maximum) 3 else 2)
        if (maximum) assertEquals(0, rebufferCount, "Maximum buffer must refill without draining")
        assertTrue(loadErrors >= 1)
    }
}
