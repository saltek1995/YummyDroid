package me.yummydroid.app.ui

import android.app.Application
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import me.yummydroid.app.player.VideoPhase
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@androidx.annotation.OptIn(UnstableApi::class)
class AndroidMedia3EngineTest {
    @Test
    fun reactsBeforeTheNextClockTickAndDetachesWhenTheEpisodeLeaves() {
        val player = TestTransportPlayer()
        val engine = AndroidMedia3Engine(player)
        val detach = engine.observe()
        try {
            assertEquals(VideoPhase.Playing, engine.state.value.phase)
            player.transition(Player.STATE_ENDED)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(VideoPhase.Ended, engine.state.value.phase)
            detach()
            player.transition(Player.STATE_READY)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(VideoPhase.Ended, engine.state.value.phase)
        } finally {
            player.release()
        }
    }

    @Test
    fun interruptedAudioIsNeitherAdvancingNorAUserPause() {
        val player = TestTransportPlayer()
        val engine = AndroidMedia3Engine(player)
        fun phase() = engine.apply { refresh() }.state.value.phase
        try {
            assertEquals(VideoPhase.Playing, phase())
            player.transition(Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
            assertEquals(VideoPhase.Suppressed, phase())
            player.transition(Player.STATE_READY)
            assertEquals(VideoPhase.Playing, phase())
            player.transition(Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
            engine.pause()
            assertEquals(VideoPhase.Paused, phase())
            player.transition(Player.STATE_READY)
            assertEquals(VideoPhase.Paused, phase())
        } finally {
            player.release()
        }
    }

    @Test
    fun androidLeavesVolumeToTheSystem() {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            player.volume = 0.45f
            val engine = AndroidMedia3Engine(player)
            assertFalse(engine.state.value.canSetVolume)
            engine.refresh()
            assertFalse(engine.state.value.canSetVolume)
            engine.setVolume(0)
            assertEquals(0.45f, player.volume)
        } finally {
            player.release()
        }
    }
}
