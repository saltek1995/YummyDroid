package me.yummydroid.app.ui

import android.view.View
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoSkipKind
import me.yummydroid.app.data.VideoSkipSegment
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
    fun frameHidesItsOwnControlsBeforePlaybackAndKeepsTimingParameters() {
        compose.runOnIdle {
            val url = "https://yummyplayer.me/player/1/1?default_audio=84&opening=20-110&ending=1200-1290" +
                "&chrome=visible&enable=segmentSkip,autoSkip&parent_origin=*"
            val player = YummyPlayer(url, 1, 0, null, false, PreferredQuality.Auto, 1f)
            val frame = player.frameUrl()
            val hidden = frame.queryParameter("hide").orEmpty().split(',')
            val disabled = frame.queryParameter("disable").orEmpty().split(',')
            assertEquals("hidden", frame.queryParameter("chrome"))
            assertTrue(hidden.containsAll(listOf("controlBar", "centerPlayButton", "loadingOverlay", "mobileSeekOverlay")))
            assertTrue(disabled.containsAll(listOf("autoSkip", "segmentSkip", "autoplay")))
            assertEquals(null, frame.queryParameter("enable"))
            assertEquals("84", frame.queryParameter("default_audio"))
            assertEquals("20-110", frame.queryParameter("opening"))
            assertEquals("1200-1290", frame.queryParameter("ending"))
            player.release()
        }
    }

    @Test
    fun lateSegmentsOverrideOnlyMatchingCatalogueKindsAndIgnoreAds() {
        compose.runOnIdle {
            val url = "https://yummyplayer.me/player/1/1"
            val ending = VideoSkipSegment(VideoSkipKind.Ending, 510000, 590000)
            val video = VideoVariant(
                1, 1, "Yummy", 12, "Test", "1", url, 1, 600, 0,
                skipSegments = listOf(VideoSkipSegment(VideoSkipKind.Opening, 0, 90000), ending),
            )
            val player = YummyPlayer(url, 1, 0, null, true, PreferredQuality.Auto, 1f)
            player.receive("""{"type":"state","ready":true,"duration":600}""")
            assertEquals(video, player.controllerVideo(video))
            player.receive("""{"type":"state","ready":true,"segments":[
                {"kind":"opening","start":15.25,"end":105.75},
                {"kind":"opening","start":15.25,"end":105.75},
                {"kind":"ending","start":580,"end":570},
                {"kind":"ending","start":-1,"end":5},
                {"kind":"ending","start":610,"end":700},
                {"kind":"recap","start":1,"end":10},null]}""")
            val opening = VideoSkipSegment(VideoSkipKind.Opening, 15250, 105750)
            assertEquals(listOf(opening, ending), player.controllerVideo(video).skipSegments)
            player.receive("""{"type":"ad","phase":"started"}""")
            player.receive("""{"type":"state","ready":true,"segments":[]}""")
            player.receive("""{"type":"ad","phase":"ended"}""")
            player.receive("""{"type":"state","ready":true}""")
            assertEquals(listOf(opening, ending), player.controllerVideo(video).skipSegments)
            player.receive("""{"type":"state","ready":true,"segments":[{"kind":"ending","start":520,"end":610}]}""")
            assertEquals(VideoSkipSegment(VideoSkipKind.Ending, 520000, 600000), player.controllerVideo(video).skipSegments.last())
            player.receive("""{"type":"state","ready":true,"segments":[]}""")
            assertEquals(video, player.controllerVideo(video))
            player.release()
        }
    }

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
        val episode = EpisodeDiagnostic(video)
        episode.show()
        episode.checkSeekAndPlayback()
        episode.assertVisibleFrame()
        if (InstrumentationRegistry.getArguments().getString("yummyCheckSkips") == "true") {
            episode.checkSkipPrompts()
        }
        episode.switchToLocalFile()
    }

    private inner class EpisodeDiagnostic(private val video: VideoVariant) {
        private val instrumentation = InstrumentationRegistry.getInstrumentation()
        private val stream = mutableStateOf(runBlocking { VideoStreamResolver().resolve(video) })
        private var failure: String? = null
        private var started = false
        private val navigation = AppNavigationController()
        private var skipLabel = ""

        fun show() {
            compose.setContent {
                CompositionLocalProvider(LocalAppNavigationController provides navigation) {
                    YummyDroidTheme {
                        skipLabel = uiText(R.string.ui_skip)
                        PlayerScreen(
                            PlayerScreenState(
                                "Diagnostic", video, true, AppSettings(), 20000, PreferredQuality.P480,
                                listOf(video), video.groupKey, LoadState.Ready(stream.value), false, null, true,
                                false, false, false, false,
                            ),
                            PlayerScreenActions(
                                onSelectGroup = {}, onSelection = {}, onChooseResumePosition = {},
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
        }

        private fun view() = (compose.activity.window.decorView as android.view.ViewGroup).descendants
            .filterIsInstance<YummyPlayerView>().first()
        private fun player() = view().player as YummyPlayer
        private fun awaitPosition(ms: Long) = compose.waitUntil(45000) {
            compose.runOnUiThread {
                check(failure == null) { failure.orEmpty() }
                val current = view().player as? YummyPlayer
                started && current != null && current.isPlaying && current.duration > ms && current.currentPosition > ms
            }
        }

        fun checkSeekAndPlayback() {
            awaitPosition(22000)
            compose.runOnUiThread { player().pause() }
            // Let the frame process the pause before sending another command.
            android.os.SystemClock.sleep(750)
            compose.runOnUiThread {
                player().seekTo(60000)
                player().setPlaybackSpeed(1.25f)
                assertFalse(player().isPlaying)
                player().play()
            }
            awaitPosition(62000)
            compose.runOnUiThread {
                assertEquals("AniLibria", player().audioLabel)
                assertEquals(480, player().currentHeight)
                navigation.playerInputController?.hideVisibleControls()
            }
        }

        fun assertVisibleFrame() {
            val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                val samples = (1..15).flatMap { x ->
                    (6..10).map { y -> bitmap.getPixel(bitmap.width * x / 16, bitmap.height * y / 16) }
                }
                assertTrue("No video frame visible", samples.distinct().size > 15)
            } finally {
                bitmap.recycle()
            }
        }

        fun checkSkipPrompts() {
            val ranges = compose.runOnUiThread { player().controllerVideo(video).skipSegments }
            assertEquals("Frame timings: $ranges", VideoSkipKind.entries.toSet(), ranges.map { it.kind }.toSet())
            for (range in ranges) {
                compose.runOnUiThread { player().seekTo(range.startMs + 1000) }
                val prompt = compose.onNodeWithText(skipLabel, substring = true)
                compose.waitUntil(5000) { runCatching { prompt.fetchSemanticsNode() }.isSuccess }
                prompt.performClick()
                compose.runOnUiThread { assertEquals(range.endMs, player().currentPosition) }
                awaitPosition(range.endMs)
            }
        }

        fun switchToLocalFile() {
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
}
