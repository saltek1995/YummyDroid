package me.yummydroid.app.ui

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.test.utils.FakePlayer
import java.io.IOException
import java.time.Duration
import me.yummydroid.app.BuildConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(UnstableApi::class)
class PlaybackAudioDiagnosticsTest {
    private val player = FakePlayer()
    private val diagnostics = PlaybackAudioDiagnostics(player)
    private val event = EventTime(0, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 1_250, 4_000)

    @After fun releasePlayer() = player.release()

    @Test fun warningWindowsCountBurstsIndependentlyAndOmitExceptionMessages() {
        diagnostics.onAudioUnderrun(event, 128, 40, 50)
        diagnostics.onAudioUnderrun(event, 128, 40, 60)
        diagnostics.onAudioSinkError(event, IllegalStateException("private sink details"))
        diagnostics.onAudioCodecError(event, IOException("private codec details"))
        ShadowSystemClock.advanceBy(Duration.ofMillis(9_999))
        diagnostics.onAudioUnderrun(event, 128, 40, 70)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        diagnostics.onAudioUnderrun(event, 256, 80, 90)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        diagnostics.onAudioUnderrun(event, 256, 80, 95)

        assertMessages(
            "underrun sinkBufferBytes=128 sinkBufferMs=40 sinceFeedMs=50 suppressedEvents=0",
            "sinkError type=IllegalStateException suppressedEvents=0",
            "codecError type=IOException suppressedEvents=0",
            "underrun sinkBufferBytes=256 sinkBufferMs=80 sinceFeedMs=90 suppressedEvents=2",
            "underrun sinkBufferBytes=256 sinkBufferMs=80 sinceFeedMs=95 suppressedEvents=0",
        )
        assertTrue(messages().all { "positionMs=1250 bufferedMs=4000" in it && "private" !in it })
    }

    @Test fun focusSuppressionLogsOnlyTransitionsAndPreservesPlaybackIntent() {
        player.playWhenReady = true
        player.volume = 0.75f
        val loss = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        val restored = Player.PLAYBACK_SUPPRESSION_REASON_NONE
        for (reason in listOf(loss, loss, restored, restored, loss)) {
            diagnostics.onPlaybackSuppressionReasonChanged(event, reason)
        }

        assertMessages("suppression reason=$loss", "suppression reason=$restored", "suppression reason=$loss")
        assertTrue(player.playWhenReady)
        assertEquals(0.75f, player.volume, 0f)
    }

    @Test fun gainDiagnosticsForwardEveryVolumeCommandWhileLoggingOnlyChanges() {
        val applied = mutableListOf<Float>()
        val sink = object : ForwardingAudioSink(DefaultAudioSink.Builder(RuntimeEnvironment.getApplication()).build()) {
            override fun setVolume(volume: Float) {
                applied += volume
            }
        }.withPlaybackGainDiagnostics()
        val commands = listOf(1f, 0.2f, 0.2f, 1f)
        try {
            commands.forEach(sink::setVolume)
            assertEquals(commands, applied)
            assertMessages("rendererGain=1.0", "rendererGain=0.2", "rendererGain=1.0")
        } finally {
            sink.release()
        }
    }

    private fun messages() = ShadowLog.getLogsForTag("YummyDroidAudio").map { it.msg }

    private fun assertMessages(vararg expected: String) {
        val events = messages().map { it.substringBefore(" positionMs=") }
        assertEquals(if (BuildConfig.DEBUG) expected.toList() else emptyList(), events)
    }
}
