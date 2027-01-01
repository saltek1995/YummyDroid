package me.yummydroid.app.ui

import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.LoadState
import me.yummydroid.app.PlaybackCheckpoint
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.VideoPhase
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
    fun switchingVoicesPreservesAudioOutputWhilePlayingAndAfterExplicitResume() =
        withFixture {
            // Different sample rate and channel layout force Media3 to reconfigure its audio sink.
            val alternate = copyAsset("stereo-60s.mp4")
            try {
                verifyVoiceSwitches(alternate.toURI().toString())
            } finally {
                alternate.delete()
            }
        }

    @Test
    fun stableRuntimeUpdatesKeepOneLoadAndGenerationReloadsAtTheObservedPosition() =
        withFixture { verifyLoadsAndRecreation() }

    private fun copyAsset(name: String): File {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = File(instrumentation.targetContext.cacheDir, "native-runtime-$name")
        instrumentation.context.assets.open("media/realtime-buffer/$name").use { input ->
            fixture.outputStream().use(input::copyTo)
        }
        return fixture
    }

    private fun withFixture(action: RuntimeFixture.() -> Unit) {
        val fixture = copyAsset("av-180s.mp4")
        val fileUrl = fixture.toURI().toString()
        val video = VideoVariant(1L, 1L, "CVH", dubbing = "fixture", episode = "1", url = fileUrl,
            index = 0, durationSeconds = 180, views = 0L)
        val runtime = RuntimeFixture(video)
        try {
            runtime.action()
        } finally {
            compose.runOnIdle { runtime.visible.value = false }
            fixture.delete()
        }
    }

    private inner class RuntimeFixture(video: VideoVariant) {
        private val progress = mutableListOf<Long>()
        private val failures = mutableListOf<String>()
        private val current = mutableStateOf(localRuntimeBinding(
            video = video,
            animeTitle = "Fixture",
            playWhenReady = false,
            offlineMode = false,
            onPlaybackFailed = { _, positionMs, failure -> synchronized(failures) { failures += "$failure@$positionMs" } },
            onPlaybackProgress = { _, positionMs, _ -> synchronized(progress) { progress += positionMs } },
        ))
        val visible = mutableStateOf(true)
        private var session: NativeVideoPlayerRuntimeSession? = null
        private val probe = PlaybackToneProbe()
        private val decorate = probe::decorate

        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        fun verifyVoiceSwitches(alternate: String) {
            val first = current.value.currentVideo
            val second = first.copy(id = 3L, dubbing = "Second voice", url = alternate, durationSeconds = 60)
            current.value = current.value.copy(interactive = true, playWhenReady = true)
            showPlayer()
            compose.waitUntil(20_000) { onMain { session?.player?.isPlaying == true } }
            val player = onMain { requireNotNull(session).player as ExoPlayer }
            verifyAudio(player, 48_000, 1)
            for ((index, voice) in listOf(second, first, second).withIndex()) {
                val paused = index == 1
                val position = (index + 1) * 15_000L
                compose.runOnIdle {
                    if (paused) player.pause()
                    requireNotNull(session).playbackActions.pauseForSelection()
                    current.value = current.value.copy(playbackSelectionResolving = true, selectionPositionMs = position)
                }
                compose.runOnIdle {
                    val latest = current.value
                    current.value = latest.copy(
                        currentVideo = voice, selectedVideo = voice, startPositionMs = position,
                        playWhenReady = !paused, playbackSelectionResolving = false, selectionPositionMs = null,
                        stream = latest.stream.copy(url = voice.url, playbackGeneration = index + 1L),
                    )
                }
                compose.waitUntil(20_000) { onMain {
                    loadRequests(player) == index + 2L && player.playbackState == Player.STATE_READY
                } }
                if (paused) compose.runOnIdle {
                    assertTrue(!player.playWhenReady)
                    current.value = current.value.copy(playWhenReady = true)
                }
                if (voice == first) verifyAudio(player, 48_000, 1) else verifyAudio(player, 44_100, 2)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                interruptAudioFocus(player)
                verifyAudio(player, 44_100, 2)
            }
        }

        @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
        private fun interruptAudioFocus(player: Player) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val manager = requireNotNull(context.getSystemService(AudioManager::class.java))
            val interrupt = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setOnAudioFocusChangeListener { }
                .build()
            try {
                assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, manager.requestAudioFocus(interrupt))
                compose.waitUntil(5_000) { onMain {
                    player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                } }
                assertTrue(onMain { player.playWhenReady && !player.isPlaying })
                assertEquals(VideoPhase.Suppressed, onMain {
                    AndroidMedia3Engine(player).apply { refresh() }.state.value.phase
                })
            } finally {
                manager.abandonAudioFocusRequest(interrupt)
            }
        }

        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        private fun verifyAudio(player: ExoPlayer, rate: Int, channels: Int) {
            probe.reset()
            val before = onMain { player.audioDecoderCounters?.renderedOutputBufferCount ?: 0 }
            compose.waitUntil(10_000) { onMain {
                player.isPlaying && (player.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > before + 8
            } }
            val tone = if (channels == 1) 440 else 880
            compose.waitUntil("Missing ${tone}Hz signal on AudioTrack", 5_000) { probe.heard(tone) }
            compose.runOnIdle {
                val format = requireNotNull(player.audioFormat)
                assertEquals(rate, format.sampleRate)
                assertEquals(channels, format.channelCount)
                assertTrue(player.volume > 0f)
                assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_NONE, player.playbackSuppressionReason)
            }
            assertTrue("Unexpected playback failure: $failures", failures.isEmpty())
        }

        fun verifyLoadsAndRecreation() {
            current.value = current.value.copy(onPlaybackProgress = { _, positionMs, _ ->
                synchronized(progress) { progress += positionMs }
                current.value = current.value.copy(startPositionMs = positionMs)
            })
            showPlayer()
            compose.waitUntil(20_000) { onMain { loadRequests(session?.player) == 1L } }
            val initialPlayer = onMain { requireNotNull(session).player }
            val initialPlaybackPlayer = onMain { requireNotNull(session).playbackPlayer }
            assertTrue(onMain { !requireNotNull(session).castSession.isRemotePlayback.value })
            val resumeAtMs = playUntilProgress(initialPlayer)
            updateMetadata(resumeAtMs)
            assertSame(initialPlayer, onMain { requireNotNull(session).player })
            assertSame(initialPlaybackPlayer, onMain { requireNotNull(session).playbackPlayer })
            assertEquals(1L, onMain { loadRequests(initialPlayer) })
            reloadGeneration(initialPlayer, resumeAtMs)
            verifyPausedCheckpoint(initialPlaybackPlayer)
            verifyReloadDuringEpisodeChoice(resumeAtMs)
        }

        private fun showPlayer() {
            compose.setContent {
                val navigation = remember { AppNavigationController() }
                CompositionLocalProvider(
                    LocalAppNavigationController provides navigation,
                    LocalAudioOutputDecorator provides decorate,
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
        }

        private fun playUntilProgress(initialPlayer: Player): Long {
            compose.runOnIdle { current.value = current.value.copy(playWhenReady = true) }
            compose.waitUntil(40_000) { onMain { initialPlayer.isPlaying } &&
                synchronized(progress) { progress.any { it >= 10_000L } } }
            val resumeAtMs = synchronized(progress) { progress.last() }.coerceAtLeast(1L)
            assertTrue("runtime load failed: $failures", failures.isEmpty())
            return resumeAtMs
        }

        private fun updateMetadata(resumeAtMs: Long) {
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
        }

        private fun reloadGeneration(initialPlayer: Player, resumeAtMs: Long) {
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
        }

        private fun verifyReloadDuringEpisodeChoice(position: Long) {
            val player = onMain { requireNotNull(session).player }
            val before = onMain { loadRequests(player) }
            compose.runOnIdle {
                current.value = current.value.copy(episodeResumeChoicePending = true, playWhenReady = true)
            }
            var startedBehindChoice = false
            val listener = object : Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (playWhenReady) startedBehindChoice = true
                }
            }
            compose.runOnIdle {
                assertTrue(!player.playWhenReady)
                player.addListener(listener)
                val latest = current.value
                current.value = latest.copy(
                    stream = latest.stream.copy(playbackGeneration = 2L),
                    startPositionMs = position,
                )
            }
            compose.waitUntil(20_000) { onMain {
                loadRequests(player) == before + 1L && player.playbackState == Player.STATE_READY
            } }
            compose.runOnIdle {
                player.removeListener(listener)
                assertTrue("Reload must not play behind episode choice", !startedBehindChoice && !player.playWhenReady)
                assertTrue(kotlin.math.abs(player.currentPosition - position) <= 1_000L)
                current.value = current.value.copy(episodeResumeChoicePending = false)
            }
            compose.waitUntil(20_000) { onMain { player.isPlaying } }
            assertEquals(before + 1L, onMain { loadRequests(player) })
        }

        private fun verifyPausedCheckpoint(initialPlaybackPlayer: Player) {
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
            episodeResumeChoice = if (binding.episodeResumeChoicePending) {
                me.yummydroid.app.PlayerEpisodeResumeChoice(
                    binding.currentVideo.copy(id = 2L, episode = "2"), 21_000L, binding.playbackPreferredQuality,
                )
            } else null,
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
}
