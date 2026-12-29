package me.yummydroid.app.ui

import android.app.Activity
import android.app.Application
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.webkit.WebViewFeature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PreferredQuality
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "w960dp-h540dp-land-mdpi")
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerScreenAwakeTest {
    @Test
    fun pausedPlayerAllowsScreenTimeoutUntilPlaybackResumes() = withPlayer { view ->
        val playback = TestTransportPlayer()
        try {
            view.player = playback
            assertTrue(view.keepScreenOn)
            playback.pause()
            assertFalse(view.keepScreenOn)
            assertFalse(view.useController)
            view.updateScreenAwakePolicy(isRemotePlayback = false)
            assertFalse(view.keepScreenOn)
            playback.play()
            assertTrue(view.keepScreenOn)
            playback.pause()
            assertFalse(view.keepScreenOn)
        } finally {
            view.player = null
            playback.release()
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun tvReleasesScreenOnEveryPauseAndOnlyActiveLocalPlaybackKeepsItAwake() = withPlayer { view ->
        val playback = TestTransportPlayer()
        val replacement = TestTransportPlayer()
        try {
            assertFalse(view.keepScreenOn)
            view.player = playback
            assertTrue(view.keepScreenOn)
            playback.pause()
            assertFalse(view.keepScreenOn)
            view.updateScreenAwakePolicy(isRemotePlayback = false)
            assertFalse(view.keepScreenOn)
            playback.play()
            assertTrue(view.keepScreenOn)
            playback.transition(Player.STATE_BUFFERING)
            assertTrue(view.keepScreenOn)
            playback.pause()
            assertFalse(view.keepScreenOn)
            playback.transition(Player.STATE_READY)
            assertFalse(view.keepScreenOn)
            playback.play()
            playback.transition(Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
            assertFalse(view.keepScreenOn)
            playback.transition(Player.STATE_READY)
            assertTrue(view.keepScreenOn)
            view.updateScreenAwakePolicy(isRemotePlayback = true)
            assertFalse(view.keepScreenOn)
            playback.pause()
            playback.play()
            assertFalse(view.keepScreenOn)
            view.updateScreenAwakePolicy(isRemotePlayback = false)
            assertTrue(view.keepScreenOn)
            playback.transition(Player.STATE_ENDED)
            assertFalse(view.keepScreenOn)
            playback.transition(Player.STATE_IDLE)
            assertFalse(view.keepScreenOn)
            replacement.pause()
            view.player = replacement
            playback.transition(Player.STATE_READY)
            assertFalse(view.keepScreenOn)
            replacement.play()
            assertTrue(view.keepScreenOn)
            view.player = null
            assertFalse(view.keepScreenOn)
        } finally {
            view.player = null
            playback.release()
            replacement.release()
        }
    }

    @Test
    fun embeddedPlayerReleasesScreenOnPauseAndEndWithoutOpeningAWebView() = withPlayer { view ->
        val playback = YummyPlayer("https://example.invalid/player", 1, 0, 60, true, PreferredQuality.Auto, 1f)
        try {
            view.player = playback
            playback.receive("""{"type":"ready"}""")
            playback.receive("""{"type":"state","ready":true,"duration":60,"time":1}""")
            assertTrue(view.keepScreenOn)
            playback.pause()
            assertFalse(view.keepScreenOn)
            playback.receive("""{"type":"state","ready":true,"paused":true,"time":1}""")
            assertFalse(view.keepScreenOn)
            playback.play()
            assertTrue(view.keepScreenOn)
            playback.receive("""{"type":"ended"}""")
            assertFalse(view.keepScreenOn)
        } finally {
            view.player = null
            playback.release()
        }
    }

    @Test
    fun unsupportedWebMessageListenerReleasesScreenAndDoesNotKeepAFrame() = withPlayer { view ->
        assertFalse(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
        val playback = YummyPlayer("https://yummyplayer.me/player/1/1", 1, 0, 60, true, PreferredQuality.Auto, 1f)
        try {
            view.player = playback
            assertTrue(view.keepScreenOn)
            playback.attach(view)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(playback.videoView)
            assertNotNull(playback.playerError)
            assertEquals(Player.STATE_IDLE, playback.playbackState)
            assertFalse(view.keepScreenOn)
            playback.attach(view)
            assertNull(playback.videoView)
        } finally {
            view.player = null
            playback.release()
        }
    }

    private fun withPlayer(block: (YummyPlayerView) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val player = inflateYummyPlayerView(activity)
            activity.setContentView(player)
            shadowOf(Looper.getMainLooper()).idle()
            block(player)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
