package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.LoadState
import me.yummydroid.app.PlaybackCheckpoint
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercises the runtime-owned load effect with a local MP4; it performs no provider traffic. */
@RunWith(AndroidJUnit4::class)
class NativeRuntimeLoadTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun stableRuntimeUpdatesKeepOneLoadAndGenerationReloadsAtTheObservedPosition() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = File(instrumentation.targetContext.cacheDir, "native-runtime-load-fixture.mp4")
        instrumentation.context.assets.open("media/realtime-buffer/av-180s.mp4").use { input ->
            fixture.outputStream().use(input::copyTo)
        }
        val fileUrl = fixture.toURI().toString()
        val video = VideoVariant(1L, 1L, "CVH", dubbing = "fixture", episode = "1", url = fileUrl,
            index = 0, durationSeconds = 180, views = 0L)
        val progress = mutableListOf<Long>()
        val failures = mutableListOf<String>()
        val current = mutableStateOf(binding(video, fileUrl, progress, failures))
        current.value = current.value.copy(onPlaybackProgress = { _, positionMs, _ ->
            synchronized(progress) { progress += positionMs }
            current.value = current.value.copy(startPositionMs = positionMs)
        })
        val visible = mutableStateOf(true)
        var session: NativeVideoPlayerRuntimeSession? = null
        try {
            compose.setContent {
                val navigation = remember { AppNavigationController() }
                CompositionLocalProvider(
                    LocalAppNavigationController provides navigation,
                    LocalPlayerViewContent provides rememberPlayerViewContent(),
                ) {
                    if (visible.value) {
                        val binding = current.value
                        NativeVideoPlayerRuntime(binding) { runtime, controller ->
                            SideEffect { session = runtime }
                            FixturePlayer(binding, runtime, controller)
                        }
                    }
                }
            }
            compose.waitUntil(20_000) { onMain { loadRequests(session?.player) == 1L } }
            val initialPlayer = onMain { requireNotNull(session).player }
            val initialPlaybackPlayer = onMain { requireNotNull(session).playbackPlayer }
            assertTrue(onMain { !requireNotNull(session).castSession.isRemotePlayback.value })

            compose.runOnIdle { current.value = current.value.copy(playWhenReady = true) }
            compose.waitUntil(40_000) { onMain { initialPlayer.isPlaying } &&
                synchronized(progress) { progress.any { it >= 10_000L } } }
            val resumeAtMs = synchronized(progress) { progress.last() }.coerceAtLeast(1L)
            assertTrue("runtime load failed: $failures", failures.isEmpty())

            repeat(100) { index ->
                compose.runOnIdle {
                    val latest = current.value
                    current.value = latest.copy(
                        startPositionMs = resumeAtMs,
                        stream = latest.stream.copy(runtimeMetadataResolved = index % 2 == 0),
                        currentVideo = latest.currentVideo.copy(durationSeconds = 180 + index % 2),
                        onPlaybackProgress = { _, positionMs, _ -> synchronized(progress) { progress += positionMs } },
                    )
                }
            }
            compose.waitForIdle()
            assertSame(initialPlayer, onMain { requireNotNull(session).player })
            assertSame(initialPlaybackPlayer, onMain { requireNotNull(session).playbackPlayer })
            assertEquals(1L, onMain { loadRequests(initialPlayer) })

            compose.runOnIdle {
                val latest = current.value
                current.value = latest.copy(
                    startPositionMs = resumeAtMs,
                    playWhenReady = false,
                    stream = latest.stream.copy(playbackGeneration = 1L),
                )
            }
            compose.waitUntil(20_000) { onMain { loadRequests(initialPlayer) == 2L } }
            compose.waitUntil(20_000) { onMain { initialPlayer.playbackState == Player.STATE_READY } }
            assertTrue(onMain { kotlin.math.abs(initialPlayer.currentPosition - resumeAtMs) <= 1_000L })
            assertTrue("runtime reload failed: $failures", failures.isEmpty())

            var checkpoint: PlaybackCheckpoint? = null
            compose.runOnIdle {
                current.value = current.value.copy(playWhenReady = true, onPlaybackCheckpoint = { checkpoint = it })
            }
            compose.waitUntil(20_000) { onMain { initialPlaybackPlayer.playWhenReady } }
            compose.runOnIdle {
                initialPlaybackPlayer.pause()
                initialPlaybackPlayer.seekTo(83_123L)
            }
            compose.waitUntil(20_000) { onMain { initialPlaybackPlayer.playbackState == Player.STATE_READY } }
            val pausedAtMs = onMain { initialPlaybackPlayer.currentPosition }
            assertTrue(kotlin.math.abs(pausedAtMs - 83_123L) <= 1_000L)
            compose.runOnIdle { visible.value = false }
            compose.runOnIdle {
                val saved = requireNotNull(checkpoint)
                assertEquals(1L, saved.playbackGeneration)
                assertEquals(pausedAtMs, saved.positionMs)
                assertTrue(!saved.playWhenReady)
                current.value = current.value.copy(startPositionMs = saved.positionMs, playWhenReady = saved.playWhenReady)
                visible.value = true
            }
            compose.waitUntil(20_000) { onMain {
                val restored = session?.playbackPlayer
                restored !== initialPlaybackPlayer && restored?.playbackState == Player.STATE_READY
            } }
            val restored = onMain { requireNotNull(session).playbackPlayer }
            assertTrue(onMain { !restored.playWhenReady && kotlin.math.abs(restored.currentPosition - pausedAtMs) <= 1_000L })
            assertTrue("runtime recreation failed: $failures", failures.isEmpty())
        } finally {
            compose.runOnIdle { visible.value = false }
            fixture.delete()
        }
    }

    // Keep the runtime observable while using the production surface and its periodic checkpoints.
    @Composable
    private fun FixturePlayer(
        binding: NativeVideoPlayerRuntimeBinding,
        session: NativeVideoPlayerRuntimeSession,
        controller: PlayerControllerBinding,
    ) {
        val state = PlayerScreenState(
            animeTitle = binding.animeTitle, video = binding.currentVideo, interactive = binding.interactive,
            settings = binding.settings, startPositionMs = binding.startPositionMs,
            preferredQuality = binding.playbackPreferredQuality, allVideos = listOf(binding.currentVideo),
            selectedGroup = binding.selectedKey, streamState = LoadState.Ready(binding.stream),
            playbackMetadataLoading = binding.playbackMetadataLoading, resumeChoicePositionMs = null,
            playWhenReady = binding.playWhenReady, isInPictureInPicture = binding.isInPictureInPicture,
            forcedOfflineMode = binding.offlineMode, allowSubscriptions = binding.allowSubscription,
            canUsePictureInPicture = binding.canUsePictureInPicture,
        )
        val presentation = buildPlayerScreenPresentation(
            video = state.video, startPositionMs = state.startPositionMs, preferredQuality = state.preferredQuality,
            allVideos = state.allVideos, selectedGroup = state.selectedGroup, streamState = state.streamState,
            retainedReadyPlayback = null, resumeChoicePositionMs = null, forcedOfflineMode = state.forcedOfflineMode,
            sourceSubtitleLabel = uiText(UiStringKey.HasSubtitles),
        )
        val actions = PlayerScreenActions(
            onSelectGroup = {}, onSelection = {}, onChooseResumePosition = {}, onToggleVideoSubscription = {},
            onRetry = binding.onRetry, onPlaybackFailed = binding.onPlaybackFailed,
            onPlaybackStarted = binding.onPlaybackStarted, onPlaybackEnded = binding.onPlaybackEnded,
            onPlaybackProgress = binding.onPlaybackProgress, onPlaybackCheckpoint = binding.onPlaybackCheckpoint,
            onEnterPictureInPicture = binding.onEnterPictureInPicture, onSettingsChange = binding.onSettingsChange,
            onBack = binding.onBack, onRegisterModalInputActionHandler = {},
        )
        AndroidClientPlayer(state, presentation, actions, session, controller)
    }

    private fun binding(
        video: VideoVariant,
        fileUrl: String,
        progress: MutableList<Long>,
        failures: MutableList<String>,
    ) =
        NativeVideoPlayerRuntimeBinding(
            stream = ResolvedVideoStream(fileUrl, "video/mp4", emptyMap()),
            animeTitle = "Fixture",
            currentVideo = video,
            interactive = false,
            settings = AppSettings(autoplayNextEpisode = false, skipOpeningsAndEndings = false),
            startPositionMs = 0L,
            playbackPreferredQuality = PreferredQuality.Auto,
            playbackMetadataLoading = false,
            playbackSelectionResolving = false,
            playWhenReady = false,
            groups = mapOf(video.groupKey to listOf(video)),
            selectedKey = video.groupKey,
            sourceOptions = emptyList(),
            selectedSourceKey = null,
            previousVideo = null,
            nextVideo = null,
            allowSubscription = false,
            subscriptionActive = false,
            onToggleSubscription = {},
            onSelectGroup = { _, _, _ -> },
            onSelectSource = { _, _ -> },
            onPlayVideoAt = { _, _ -> },
            onPlayVideoAtQuality = { _, _, _ -> },
            onPlaybackFailed = { _, positionMs, failure -> synchronized(failures) { failures += "$failure@$positionMs" } },
            onPlaybackStarted = {},
            onPlaybackEnded = {},
            onPlaybackProgress = { _, positionMs, _ -> synchronized(progress) { progress += positionMs } },
            canUsePictureInPicture = false,
            isInPictureInPicture = false,
            onEnterPictureInPicture = {},
            onSettingsChange = {},
            onBack = {},
            offlineMode = false,
            modifier = Modifier,
        )

    private fun loadRequests(player: Player?): Long {
        val text = player?.playbackLoadDiagnosticsText().orEmpty()
        return Regex("loadRequests=(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }
}
