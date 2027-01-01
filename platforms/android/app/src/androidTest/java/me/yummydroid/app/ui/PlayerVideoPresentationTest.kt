package me.yummydroid.app.ui

import android.graphics.Color
import android.net.Uri
import android.view.TextureView
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PlayerDecoderMode
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The synthetic H.264 test pattern must actually reach the screen, even when audio is advancing. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerVideoPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun videoSurvivesBackgroundAndEpisodeChange() = checkVideo(false, exerciseReload = true)
    @Test fun displayMatchingShowsFrames() = checkVideo(true)
    @Test fun hardwareDecoderShowsFrames() = checkVideo(false, PlayerDecoderMode.Hardware)

    private fun checkVideo(
        match: Boolean,
        decoder: PlayerDecoderMode = PlayerDecoderMode.Auto,
        exerciseReload: Boolean = false,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, "local-pattern.mp4")
        instrumentation.context.assets.open("media/realtime-buffer/av-180s.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        try {
            val playback = VideoPresentation(Uri.fromFile(file).toString())
            playback.show(match, decoder)
            playback.awaitPicture("video:1")
            if (exerciseReload) playback.verifyResizeAndReload()
        } finally {
            file.delete()
        }
    }

    private inner class VideoPresentation(private val url: String) {
        private val video = VideoVariant(
            id = 1, animeId = 1, player = "Local", dubbing = "Fixture", episode = "1",
            url = url, index = 1, durationSeconds = 180, views = 0, localPlaybackUrl = url,
        )
        private val selected = mutableStateOf(video)
        private val compact = mutableStateOf(false)
        private val stream = mutableStateOf<LoadState<ResolvedVideoStream>>(LoadState.Loading)
        private var failure: String? = null
        private lateinit var root: View

        fun show(match: Boolean, decoder: PlayerDecoderMode) {
            compose.setContent {
                root = LocalView.current.rootView
                CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                    YummyDroidTheme {
                        Box(Modifier.fillMaxWidth().fillMaxHeight(if (compact.value) .62f else 1f)) {
                            AppLayerContainer(zIndex = 2f, visible = true, active = true, scaleFrom = 1f) {
                                PlayerScreen(
                                    PlayerScreenState(
                                        animeTitle = "Test pattern", video = selected.value, interactive = true,
                                        settings = AppSettings(matchDisplayModeToVideo = match, decoderMode = decoder), startPositionMs = 0,
                                        preferredQuality = PreferredQuality.Auto, allVideos = listOf(selected.value),
                                        selectedGroup = video.groupKey, streamState = stream.value,
                                        playbackMetadataLoading = false, resumeChoicePositionMs = null, playWhenReady = true,
                                        isInPictureInPicture = false, forcedOfflineMode = true, allowSubscriptions = false,
                                        canUsePictureInPicture = false,
                                    ),
                                    PlayerScreenActions(
                                        onSelectGroup = {}, onSelection = {}, onChooseResumePosition = {},
                                        onToggleVideoSubscription = {}, onRetry = {},
                                        onPlaybackFailed = { _, _, error -> failure = error.toString() },
                                        onPlaybackStarted = {}, onPlaybackEnded = {}, onPlaybackProgress = { _, _, _ -> },
                                        onEnterPictureInPicture = {}, onSettingsChange = {}, onBack = {},
                                        onRegisterModalInputActionHandler = {},
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            compose.runOnIdle { stream.value = LoadState.Ready(ResolvedVideoStream(url, "video/mp4", emptyMap())) }
        }

        private fun playerView() = (root as android.view.ViewGroup).descendants.filterIsInstance<YummyPlayerView>().firstOrNull()

        fun awaitPicture(mediaId: String, fromMs: Long = 0L) {
            compose.waitUntil(20_000) {
                compose.runOnIdle {
                    check(failure == null) { failure.orEmpty() }
                    val player = playerView()?.player
                    player?.currentMediaItem?.mediaId == mediaId && player.isPlaying && player.currentPosition > fromMs + 1_000L
                }
            }
            val centerY = compose.runOnIdle {
                val surface = checkNotNull(playerView()?.videoSurfaceView)
                assertTrue(surface is TextureView && surface.isAvailable)
                val location = IntArray(2)
                surface.getLocationOnScreen(location)
                location[1] + surface.height / 2
            }
            val screenshot = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            val colors = try {
                (1..9).count { column ->
                    val pixel = screenshot.getPixel(screenshot.width * column / 10, centerY)
                    val r = Color.red(pixel)
                    val g = Color.green(pixel)
                    val b = Color.blue(pixel)
                    maxOf(r, g, b) - minOf(r, g, b) > 80
                }
            } finally {
                screenshot.recycle()
            }
            assertTrue("Playback advanced, but only $colors of 9 test-pattern samples were visible", colors >= 5)
        }

        fun verifyResizeAndReload() {
            val player = compose.runOnIdle { checkNotNull(playerView()?.player) }
            for (narrow in listOf(true, false)) {
                val before = compose.runOnIdle {
                    compact.value = narrow
                    player.currentPosition
                }
                awaitPicture("video:1", before)
                compose.runOnIdle { assertTrue(playerView()?.player === player) }
            }
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            // Measure playback on the resumed surface. The old player may keep advancing
            // while Android is moving the activity into the background.
            compose.waitUntil(5_000) {
                compose.runOnIdle {
                    val surface = playerView()?.videoSurfaceView as? TextureView
                    surface?.isAvailable == true && surface.isShown && surface.hasWindowFocus()
                }
            }
            val resumedPosition = compose.runOnIdle { checkNotNull(playerView()?.player).currentPosition }
            awaitPicture("video:1", resumedPosition)
            compose.runOnIdle {
                selected.value = video.copy(id = 2, episode = "2", index = 2)
            }
            awaitPicture("video:2")
        }
    }
}
