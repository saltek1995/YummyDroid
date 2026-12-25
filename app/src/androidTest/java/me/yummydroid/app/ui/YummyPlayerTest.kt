package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.descendants
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoStreamResolver
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class YummyPlayerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun stateUsesMillisecondsAndRejectsLateEvents() {
        compose.runOnIdle {
            val player = YummyPlayer("https://yummyplayer.me/player/1/1", 1, 15000, null, true, PreferredQuality.Auto, 1f)
            assertEquals(Player.STATE_BUFFERING, player.playbackState)
            player.receive("""{"type":"ready"}""")
            assertFalse(player.isPlaying)
            player.receive("""{"type":"state","ready":true,"duration":600,"time":15.5,"buffered":40}""")
            assertTrue(player.isPlaying)
            assertEquals(15500L, player.currentPosition)
            assertEquals(40000L, player.bufferedPosition)
            assertEquals(600000L, player.duration)
            var seekPosition = -1L
            player.addListener(object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) seekPosition = newPosition.positionMs
                }
            })
            player.pause()
            player.seekTo(50000)
            assertEquals(50000L, seekPosition)
            player.receive("""{"type":"state","ready":true,"paused":true,"time":16}""")
            assertEquals(50000L, player.currentPosition)
            player.receive("""{"type":"state","ready":true,"paused":true,"time":50.1}""")
            assertFalse(player.isPlaying)
            player.play()
            player.receive("""{"type":"ended"}""")
            player.receive("""{"type":"state","ready":true,"time":55}""")
            assertEquals(Player.STATE_ENDED, player.playbackState)
            assertEquals(player.duration, player.currentPosition)
            player.release()
            player.receive("""{"type":"error"}""")
            assertEquals(Player.STATE_IDLE, player.playbackState)
            assertEquals(null, player.playerError)
        }
    }

    @Test
    fun adDoesNotAdvanceEpisodeOrOverridePendingPauseAndSeek() {
        compose.runOnIdle {
            val player = YummyPlayer("https://yummyplayer.me/player/1/1", 1, 0, null, true, PreferredQuality.Auto, 1f)
            player.receive("""{"type":"state","ready":true,"duration":600,"time":90}""")
            player.receive("""{"type":"ad","phase":"started"}""")
            val now = android.os.SystemClock.elapsedRealtime()
            assertTrue(player.waitingForAd(now))
            assertFalse(player.waitingForAd(now + 120000))
            player.receive("""{"type":"state","ready":true,"duration":15,"time":12}""")
            player.receive("""{"type":"ended"}""")
            player.receive("""{"type":"error"}""")
            assertEquals(90000L, player.currentPosition)
            assertEquals(600000L, player.duration)
            assertEquals(Player.STATE_BUFFERING, player.playbackState)
            assertEquals(null, player.playerError)
            player.pause()
            player.seekTo(120000)
            player.receive("""{"type":"ad","phase":"ended"}""")
            assertFalse(player.waitingForAd(now))
            player.receive("""{"type":"ended"}""")
            player.receive("""{"type":"state","ready":true,"time":90}""")
            assertEquals(120000L, player.currentPosition)
            assertFalse(player.playWhenReady)
            player.receive("""{"type":"state","ready":true,"time":120}""")
            player.play()
            player.receive("""{"type":"ended"}""")
            assertEquals(Player.STATE_ENDED, player.playbackState)
            player.release()
        }
    }

    @Test
    fun pausedStartAndErrorDoNotConfirmPlayback() {
        compose.runOnIdle {
            val player = YummyPlayer("https://yummyplayer.me/player/1/1", 1, 15000, 300, false, PreferredQuality.Auto, 1f)
            player.receive("""{"type":"ready"}""")
            assertFalse(player.isPlaying)
            player.play()
            assertEquals(Player.STATE_BUFFERING, player.playbackState)
            player.receive("""{"type":"state","ready":false,"time":0}""")
            assertEquals(15000L, player.currentPosition)
            player.receive("""{"type":"error"}""")
            player.receive("""{"type":"state","ready":true,"time":22}""")
            assertFalse(player.isPlaying)
            assertEquals(Player.STATE_IDLE, player.playbackState)
            assertTrue(player.playerError != null)
            player.release()
        }
    }

    /** Separate opt-in diagnostic. A normal test run never loads a remote frame. */
    @Test
    fun liveEpisodePlayback() {
        val url = InstrumentationRegistry.getArguments().getString("yummyFrame").orEmpty()
        assumeTrue(url.isNotBlank())
        val video = VideoVariant(1, 5029, "Плеер Yummy", 12, "Озвучка AniLibria", "1", url, 1, null, 0)
        val stream = mutableStateOf(runBlocking { VideoStreamResolver().resolve(video) })
        var failure: String? = null
        var started = false
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    PlayerScreen(
                        PlayerScreenState(
                            "Diagnostic", video, true, AppSettings(), 20000, PreferredQuality.P480,
                            listOf(video), video.groupKey, LoadState.Ready(stream.value), false, null, true,
                            false, false, false, false,
                        ),
                        PlayerScreenActions(
                            onSelectGroup = {}, onPlayVideoAtQuality = { _, _, _ -> },
                            onSelectPlaybackSource = { _, _ -> }, onChooseResumePosition = {},
                            onToggleVideoSubscription = {}, onRetry = {},
                            onPlaybackFailed = { _, _, error -> failure = error.toString() },
                            onPlaybackStarted = { started = true }, onPlaybackEnded = {},
                            onPlaybackProgress = { _, _, _ -> }, onEnterPictureInPicture = {},
                            onSettingsChange = {}, onBack = {}, onRegisterModalInputActionHandler = {},
                        ),
                    )
                }
            }
        }
        fun view() = (compose.activity.window.decorView as android.view.ViewGroup).descendants
            .filterIsInstance<YummyPlayerView>().first()
        fun player() = view().player as YummyPlayer
        fun awaitPosition(ms: Long) = compose.waitUntil(45000) {
            compose.runOnUiThread {
                check(failure == null) { failure.orEmpty() }
                val current = view().player as? YummyPlayer
                started && current != null && current.isPlaying && current.duration > ms && current.currentPosition > ms
            }
        }
        awaitPosition(22000)
        compose.runOnUiThread {
            player().pause()
            player().seekTo(60000)
            player().setPlaybackSpeed(1.25f)
            assertFalse(player().isPlaying)
            player().play()
        }
        awaitPosition(62000)
        compose.runOnUiThread {
            assertEquals("AniLibria", player().audioLabel)
            assertEquals(480, player().currentHeight)
            view().hidePlayerControls()
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            val samples = (1..15).flatMap { x ->
                (6..10).map { y -> bitmap.getPixel(bitmap.width * x / 16, bitmap.height * y / 16) }
            }
            assertTrue("No video frame visible", samples.distinct().size > 15)
        } finally {
            bitmap.recycle()
        }
        val file = java.io.File(instrumentation.targetContext.cacheDir, "yummy-switch.mp4")
        instrumentation.context.assets.open("media/realtime-buffer/av-180s.mp4").use { input ->
            file.outputStream().use(input::copyTo)
        }
        val web = compose.runOnUiThread { checkNotNull(player().videoView) }
        compose.runOnUiThread { stream.value = ResolvedVideoStream(file.toURI().toString(), "video/mp4", emptyMap()) }
        compose.waitUntil(15000) {
            compose.runOnUiThread {
                check(failure == null) { failure.orEmpty() }
                view().player !is YummyPlayer && view().player?.isPlaying == true
            }
        }
        compose.runOnUiThread { assertEquals(null, web.parent) }
    }
}
