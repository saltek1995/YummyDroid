package me.yummydroid.app.ui

import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in with -e localFirstFrameSample true. Each opening gets a fresh activity and decoder. */
@LargeTest
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class LocalFirstFrameSampleTest {
    @Test
    fun localVideoStartupAndPlayback() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localFirstFrameSample") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = File.createTempFile("first-frame-", ".mp4", instrumentation.targetContext.cacheDir)
        try {
            instrumentation.context.assets.open("media/realtime-buffer/av-180s.mp4").use { input ->
                fixture.outputStream().use(input::copyTo)
            }
            val url = Uri.fromFile(fixture).toString()
            for (opening in 1..3) sample(url, opening)
        } finally {
            fixture.delete()
        }
    }

    private fun sample(url: String, opening: Int) {
        var firstFrameMs: Long? = null
        var failure: String? = null
        lateinit var player: ExoPlayer
        lateinit var texture: TextureView
        val binding = binding(url, opening) { failure = it }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                // Include composition and native player construction, excluding activity launch and fixture I/O.
                val openedAtMs = SystemClock.elapsedRealtime()
                activity.setContent {
                    CompositionLocalProvider(
                        LocalAppNavigationController provides remember { AppNavigationController() },
                        LocalPlayerCastEnabled provides false,
                    ) {
                        val session = rememberNativeVideoPlayerRuntimeSession(binding)
                        val local = requireNotNull(session.reusablePlayer).player
                        DisposableEffect(local) {
                            player = local
                            local.volume = 0f
                            val listener = object : AnalyticsListener {
                                override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) {
                                    if (firstFrameMs == null) firstFrameMs = renderTimeMs - openedAtMs
                                }
                            }
                            local.addAnalyticsListener(listener)
                            onDispose { local.removeAnalyticsListener(listener) }
                        }
                        BindNativeVideoPlayerRuntimeEffects(binding, session)
                        AndroidView(
                            modifier = Modifier.fillMaxSize().nativeVideoPresentation(session),
                            factory = { context ->
                                inflateYummyPlayerView(context).apply {
                                    this.player = session.displayModePlayer
                                    useController = false
                                    texture = videoSurfaceView as TextureView
                                }
                            },
                            update = { session.playerView.value = it },
                        )
                    }
                }
            }
            runBlocking(Dispatchers.Main) {
                withTimeout(20_000L) {
                    while (firstFrameMs == null || !player.isPlaying) {
                        check(failure == null) { failure.orEmpty() }
                        delay(16L)
                    }
                }
                assertEquals("video:$opening", player.currentMediaItem?.mediaId)
                val counters = requireNotNull(player.videoDecoderCounters)
                counters.ensureUpdated()
                val rendered = counters.renderedOutputBufferCount
                val skipped = counters.skippedOutputBufferCount
                val dropped = counters.droppedBufferCount
                val position = player.currentPosition
                val started = SystemClock.elapsedRealtime()
                delay(2_000L)
                val windowMs = SystemClock.elapsedRealtime() - started
                val endPosition = player.currentPosition
                check(failure == null) { failure.orEmpty() }
                assertEquals("video:$opening", player.currentMediaItem?.mediaId)
                assertTrue("Playback did not advance", endPosition > position)
                check(counters === player.videoDecoderCounters) { "Video decoder changed during sample" }
                counters.ensureUpdated()
                val frameCount = counters.renderedOutputBufferCount - rendered
                val skipCount = counters.skippedOutputBufferCount - skipped
                val dropCount = counters.droppedBufferCount - dropped
                assertTrue("No video frames during playback", frameCount > 0)
                assertPicture(texture)
                Log.i(
                    "LocalFirstFrameSample",
                    "opening=$opening firstFrameMs=$firstFrameMs windowMs=$windowMs " +
                        "positionStartMs=$position positionEndMs=$endPosition " +
                        "rendered=$frameCount skipped=$skipCount dropped=$dropCount",
                )
            }
        }
    }

    private fun assertPicture(texture: TextureView) {
        assertTrue(texture.isAvailable && texture.isShown)
        val picture = requireNotNull(texture.getBitmap(10, 10))
        try {
            val colors = (0..9).count { x ->
                val pixel = picture.getPixel(x, 5)
                val r = Color.red(pixel)
                val g = Color.green(pixel)
                val b = Color.blue(pixel)
                maxOf(r, g, b) - minOf(r, g, b) > 80
            }
            assertTrue("Missing color bars on the video texture", colors >= 5)
        } finally {
            picture.recycle()
        }
    }

    private fun binding(url: String, opening: Int, failed: (String) -> Unit): NativeVideoPlayerRuntimeBinding {
        val video = VideoVariant(
            id = opening.toLong(), animeId = 1, player = "Local", dubbing = "Fixture", episode = "1",
            url = url, index = 1, durationSeconds = 180, views = 0, localPlaybackUrl = url,
        )
        return NativeVideoPlayerRuntimeBinding(
            stream = ResolvedVideoStream(url, "video/mp4", emptyMap()),
            animeTitle = "Test pattern", currentVideo = video, interactive = false,
            settings = AppSettings(autoplayNextEpisode = false, skipOpeningsAndEndings = false),
            startPositionMs = 0L, playbackPreferredQuality = PreferredQuality.Auto,
            playbackMetadataLoading = false, playbackSelectionResolving = false, playWhenReady = true,
            groups = mapOf(video.groupKey to listOf(video)), selectedKey = video.groupKey,
            sourceOptions = emptyList(), selectedSourceKey = null, previousVideo = null, nextVideo = null,
            allowSubscription = false, subscriptionActive = false, onToggleSubscription = {},
            onSelectGroup = { _, _, _ -> }, onSelectSource = { _, _ -> }, onPlayVideoAt = { _, _ -> },
            onPlayVideoAtQuality = { _, _, _ -> }, onPlaybackFailed = { _, _, error -> failed(error.toString()) },
            onPlaybackStarted = {}, onPlaybackEnded = {}, onPlaybackProgress = { _, _, _ -> },
            canUsePictureInPicture = false, isInPictureInPicture = false, onEnterPictureInPicture = {},
            onSettingsChange = {}, onBack = {}, offlineMode = true, modifier = Modifier,
        )
    }
}
