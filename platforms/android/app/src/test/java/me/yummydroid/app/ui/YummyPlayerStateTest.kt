package me.yummydroid.app.ui

import android.app.Application
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PreferredQuality
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@androidx.annotation.OptIn(UnstableApi::class)
class YummyPlayerStateTest {
    private fun player() = YummyPlayer("https://example.invalid/player", 1, 0, 60, true, PreferredQuality.Auto, 1f)

    @Test
    fun pausedQualityChangeKeepsVoiceAndSeekWhileTheFrameCatchesUp() {
        val player = player()
        try {
            player.receive("""{"type":"state","ready":true,"time":30,"buffered":48,
                "audio":"Studio","height":480,"heights":[480,720]}""")
            assertTrue(player.isPlaying)
            assertEquals(18_000L, player.totalBufferedDuration)
            player.pause()
            player.seekTo(10_000)
            player.playbackParameters = PlaybackParameters(1.25f, 0.9f)
            player.selectQuality(PreferredQuality.P720)
            assertEquals(PreferredQuality.P720, player.preferredQuality)
            assertEquals(480, player.currentHeight)
            assertEquals("Studio", player.audioLabel)

            player.receive("""{"type":"state","ready":true,"time":31,"buffered":50,"height":480,"audio":"Studio"}""")
            assertEquals(10_000L, player.currentPosition)
            assertEquals(10_000L, player.bufferedPosition)
            assertEquals(0L, player.totalBufferedDuration)
            assertFalse(player.playWhenReady)

            player.receive("""{"type":"state","ready":true,"time":10.5,"buffered":17,"height":720,"audio":"Studio"}""")
            assertEquals(10_500L, player.currentPosition)
            assertEquals(6_500L, player.totalBufferedDuration)
            assertEquals(720, player.currentHeight)
            assertEquals(PreferredQuality.P720, player.preferredQuality)
            assertEquals("Studio", player.audioLabel)
            assertEquals(PlaybackParameters(1.25f, 0.9f), player.playbackParameters)
            assertFalse(player.isPlaying)
            player.play()
            assertTrue(player.isLoading)
            player.receive("""{"type":"state","ready":true,"time":11,"height":720,"audio":"Studio"}""")
            assertTrue(player.isPlaying)
        } finally {
            player.release()
        }
    }

    @Test
    fun releaseIgnoresLateMetadataAndErrors() {
        val player = player()
        player.receive("""{"type":"state","ready":true,"audio":"Studio","height":720}""")
        player.release()
        player.receive("""{"type":"state","ready":true,"audio":"Late","height":360}""")
        player.receive("""{"type":"error"}""")
        assertEquals("Studio", player.audioLabel)
        assertNull(player.playerError)
        assertEquals(Player.STATE_IDLE, player.playbackState)
    }

    @Test
    fun firstFailureIsReportedOnceAndLateEventsCannotRestartTheEpisode() {
        for ((type, code) in listOf(
            "error" to PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            "host-error" to PlaybackException.ERROR_CODE_UNSPECIFIED,
        )) {
            val player = player()
            try {
                val errors = mutableListOf<Int>()
                player.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        errors += error.errorCode
                    }
                })
                player.receive("""{"type":"state","ready":true,"time":15,"audio":"Studio"}""")
                assertTrue(player.isPlaying)
                player.receive("""{"type":"$type"}""")
                player.receive("""{"type":"error"}""")
                player.receive("""{"type":"state","ready":true,"time":45,"audio":"Late"}""")
                assertEquals(listOf(code), errors)
                assertEquals(code, player.playerError?.errorCode)
                assertEquals(Player.STATE_IDLE, player.playbackState)
                assertEquals(15_000L, player.currentPosition)
                assertEquals("Studio", player.audioLabel)
            } finally {
                player.release()
            }
        }
    }
}
