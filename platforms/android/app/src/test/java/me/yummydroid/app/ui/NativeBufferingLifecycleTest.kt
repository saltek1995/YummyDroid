package me.yummydroid.app.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.PipPlayerHandle
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.TimeUnit

/** Exercises the production lifecycle listener without preparing media or using network traffic. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@androidx.annotation.OptIn(UnstableApi::class)
class NativeBufferingLifecycleTest {
    private lateinit var localPlayer: ExoPlayer
    private lateinit var player: ProbePlayer
    private lateinit var harness: LifecycleHarness

    @Before
    fun setUp() {
        localPlayer = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        player = ProbePlayer(localPlayer)
        harness = LifecycleHarness()
    }

    @After
    fun tearDown() {
        harness.close()
        localPlayer.release()
    }

    @Test
    fun onlyTheActiveSurfaceReportsOneErrorEvenWhenMirrorsArePresent() {
        val active = mutableStateOf(false)
        val failures = mutableListOf<Pair<Long, Int>>()
        val stream = ResolvedVideoStream("https://fixture.invalid/main.mp4", null, emptyMap(),
            alternatives = listOf(me.yummydroid.app.data.PlaybackStreamAlternative("https://a.test/p.mp4", null, emptyMap())))
        player.playWhenReadyValue = false
        harness.setContent {
            NativePlayerLifecycle(binding(mutableListOf(), stream = stream, acceptsFailures = active.value,
                onError = { position, error -> failures += position to error.errorCode }))
        }
        harness.flush()
        player.emitSourceError()
        assertEquals(0, failures.size)
        active.value = true
        harness.flush()
        repeat(2) { player.emitSourceError() }
        assertEquals(listOf(100_000L to PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED), failures)
    }

    @Test
    fun castReceiverAloneAdvancesTheEpisodeEvenForAZeroDelay() {
        var advances = 0
        var completions = 0
        player.remote = true
        harness.setContent {
            NativePlayerLifecycle(binding(
                mutableListOf(),
                settings = { AppSettings(autoplayNextEpisode = true, nextEpisodeDelaySeconds = 0) },
                onEnd = { completions++ },
                onAdvance = { advances++ },
            ))
        }
        harness.flush()
        player.playbackStateValue = Player.STATE_ENDED
        repeat(2) { player.emitPlaybackState() }
        assertEquals(1, completions)
        assertEquals(0, advances)
        player.remote = false
        player.playbackStateValue = Player.STATE_READY
        player.emitIsPlaying(true)
        player.playbackStateValue = Player.STATE_ENDED
        repeat(2) { player.emitPlaybackState() }
        assertEquals(2, completions)
        assertEquals(1, advances)
    }

    @Test
    fun delayedNextEpisodeSavesCompletionImmediatelyAndAdvancesOnlyOnceAfterTheDelay() {
        val events = mutableListOf<String>()
        harness.setContent {
            NativePlayerLifecycle(binding(
                mutableListOf(),
                settings = { AppSettings(nextEpisodeDelaySeconds = 3) },
                onSnapshot = { _, _ -> events += "progress" },
                onEnd = { events += "end" },
                onAdvance = { events += "next" },
            ))
        }
        harness.flush()
        player.playbackStateValue = Player.STATE_ENDED
        repeat(2) { player.emitPlaybackState() }
        assertEquals(listOf("progress", "end"), events)
        harness.advanceSeconds(2)
        assertEquals(listOf("progress", "end"), events)
        harness.advanceSecond()
        player.emitPlaybackState()
        harness.advanceSeconds(3)
        assertEquals(listOf("progress", "end", "next"), events)
    }

    @Test
    fun cancelledCountdownCanStartAgainOnlyAfterPlaybackActuallyResumes() {
        var completions = 0
        var advances = 0
        harness.setContent {
            NativePlayerLifecycle(binding(
                mutableListOf(),
                settings = { AppSettings(nextEpisodeDelaySeconds = 2) },
                onEnd = { completions++ },
                onAdvance = { advances++ },
            ))
        }
        harness.flush()
        player.playbackStateValue = Player.STATE_ENDED
        player.emitPlaybackState()
        harness.advanceSecond()
        player.emitPlayWhenReady(false)
        player.emitPlaybackState()
        harness.advanceSeconds(2)
        assertEquals(0, advances)

        // A paused preview can return to READY and render a frame without a replay.
        player.playbackStateValue = Player.STATE_READY
        player.emitPlaybackState()
        player.emitFirstFrame()
        player.playbackStateValue = Player.STATE_ENDED
        player.emitPlaybackState()
        harness.advanceSeconds(2)
        assertEquals(1, completions)
        assertEquals(0, advances)

        player.playbackStateValue = Player.STATE_READY
        player.emitPlaybackState()
        player.emitPlayWhenReady(true)
        player.emitIsPlaying(true)
        player.playbackStateValue = Player.STATE_ENDED
        player.emitIsPlaying(false)
        repeat(2) { player.emitPlaybackState() }
        harness.advanceSecond()
        assertEquals(0, advances)
        harness.advanceSecond()
        player.emitPlaybackState()
        harness.advanceSeconds(2)
        assertEquals(2, completions)
        assertEquals(1, advances)
    }

    @Test
    fun autoplayCanBeDisabledWhileWaitingAndStaleCallbacksCannotAdvance() {
        var enabled = true
        var advances = 0
        harness.setContent {
            NativePlayerLifecycle(binding(
                mutableListOf(),
                settings = { AppSettings(autoplayNextEpisode = enabled, nextEpisodeDelaySeconds = 2) },
                onAdvance = { advances++ },
            ))
        }
        harness.flush()
        player.playbackStateValue = Player.STATE_ENDED
        player.emitPlaybackState()
        harness.advanceSecond()
        enabled = false
        harness.advanceSeconds(3)
        assertEquals(0, advances)
    }

    @Test
    fun disposingTheEndedPlayerCancelsPendingNavigation() {
        var advances = 0
        harness.setContent {
            NativePlayerLifecycle(binding(
                mutableListOf(),
                settings = { AppSettings(nextEpisodeDelaySeconds = 2) },
                onAdvance = { advances++ },
            ))
        }
        harness.flush()
        player.playbackStateValue = Player.STATE_ENDED
        player.emitPlaybackState()
        harness.advanceSecond()
        harness.setContent {}
        harness.flush()
        harness.advanceSeconds(3)
        assertEquals(0, advances)
    }

    @Test
    fun completionIsSavedOnceBeforeNavigationAndNeverOverwrittenOnDisposal() {
        val events = mutableListOf<String>()
        harness.setContent {
            NativePlayerLifecycle(binding(mutableListOf(), onEnd = { events += "end" },
                onCheckpoint = { _, _ -> events += "checkpoint" },
                onSnapshot = { position, duration -> events += "$position/$duration" }))
        }
        harness.flush()
        player.positionMs = 599_934L
        player.playbackStateValue = Player.STATE_ENDED
        repeat(2) { player.emitPlaybackState() }
        harness.setContent {}
        harness.flush()
        assertEquals(listOf("600000/600000", "end"), events)
    }

    @Test
    fun disposalCapturesTheExactPausedSeekAndPlayingPositionOnlyWhenLeavingThePlayer() {
        val checkpoints = mutableListOf<Pair<Long, Boolean>>()
        for ((position, play) in listOf(83_123L to false, 0L to false, 92_345L to true)) {
            val count = checkpoints.size
            harness.setContent {
                NativePlayerLifecycle(binding(mutableListOf(), startPositionMs = 60_000L,
                    onCheckpoint = { positionMs, playWhenReady -> checkpoints += positionMs to playWhenReady }))
            }
            harness.flush()
            player.positionMs = position
            player.emitPlayWhenReady(play)
            player.playbackStateValue = if (position == 0L) Player.STATE_BUFFERING else Player.STATE_READY
            player.emitPlaybackState()
            harness.flush()
            assertEquals(count, checkpoints.size)
            harness.setContent {}
            harness.flush()
            assertEquals(count + 1, checkpoints.size)
            assertEquals(position to play, checkpoints.last())
        }
    }

    @Test
    fun leavingAnUnchangedPausedEpisodeDoesNotPromoteItInHistory() {
        val saved = mutableListOf<Long>()
        player.playWhenReadyValue = false
        harness.setContent {
            NativePlayerLifecycle(binding(mutableListOf(), startPositionMs = player.positionMs,
                onSnapshot = { position, _ -> saved += position }))
        }
        harness.flush()
        player.emitFirstFrame()
        harness.setContent {}
        harness.flush()
        assertEquals(emptyList<Long>(), saved)
    }

    @Test
    fun startupTimesOutOnceWithoutAFirstFrameEvenWhileBytesKeepArriving() {
        val timeouts = mutableListOf<Long>()
        var received = 0L
        player.playbackStateValue = Player.STATE_BUFFERING
        player.isLoadingValue = true
        player.positionMs = 42_000L
        mountBeforeFirstFrame(timeouts) { received }

        repeat(59) {
            received += 1_024
            harness.advanceSecond()
        }
        assertEquals(emptyList<Long>(), timeouts)
        received += 1_024
        harness.advanceSecond()
        assertEquals(listOf(42_000L), timeouts)
        player.emitPlaybackState()
        harness.advanceSeconds(60)
        assertEquals(listOf(42_000L), timeouts)
    }

    @Test
    fun pauseSuspendsStartupAndFirstFrameClearsTheDeadlineBeforePlayingIsReported() {
        val timeouts = mutableListOf<Long>()
        mountBeforeFirstFrame(timeouts)
        harness.advanceSeconds(9)
        player.emitPlayWhenReady(false)
        harness.advanceSeconds(60)
        assertEquals(emptyList<Long>(), timeouts)

        player.emitPlayWhenReady(true)
        harness.flush()
        harness.advanceSeconds(9)
        player.emitFirstFrame()
        harness.advanceSeconds(60)
        assertEquals(emptyList<Long>(), timeouts)
    }

    @Test
    fun retryingTheSameUrlGivesTheNewAttemptItsOwnStartupDeadline() {
        val original = mutableListOf<Long>()
        val retry = mutableListOf<Long>()
        val stream = ResolvedVideoStream("https://fixture.invalid/retry.mp4", null, emptyMap())
        val current = mutableStateOf(binding(original, stream = stream))
        harness.setContent { NativePlayerLifecycle(current.value) }
        harness.flush()
        harness.advanceSeconds(9)

        current.value = binding(retry, stream = stream.copy(playbackGeneration = 1))
        harness.flush()
        assertEquals(1, player.removeCount)
        assertEquals(2, player.addCount)
        harness.advanceSeconds(9)
        assertEquals(emptyList<Long>(), retry)
        harness.advanceSecond()
        assertEquals(emptyList<Long>(), original)
        assertEquals(listOf(100_000L), retry)
    }

    @Test
    fun readyWithAdvancingBufferForSeventySecondsDoesNotReportAZeroTimeout() {
        val timeouts = mutableListOf<Long>()
        mount(timeouts)
        repeat(70) {
            player.positionMs += 1_000L
            harness.advanceSecond()
        }

        assertEquals(emptyList<Long>(), timeouts)
    }

    @Test
    fun inactiveSurfaceSuspendsSamplingAndRestartsWithAFreshDeadline() {
        val active = mutableStateOf(true)
        val timeouts = mutableListOf<Long>()
        var samples = 0
        harness.setContent {
            NativePlayerLifecycle(binding(timeouts, acceptsFailures = active.value, receivedBytes = { samples++; 0L }))
        }
        harness.flush()
        player.emitIsPlaying(true)
        player.playbackStateValue = Player.STATE_BUFFERING
        player.isLoadingValue = false
        player.emitPlaybackState()
        harness.flush()
        harness.advanceSeconds(2)
        active.value = false
        harness.flush()
        val before = samples
        harness.advanceSeconds(60)
        assertEquals("inactive surface polled traffic", before, samples)
        active.value = true
        harness.flush()
        harness.advanceSeconds(2)
        assertEquals(emptyList<Long>(), timeouts)
        harness.advanceSecond()
        assertEquals(listOf(100_000L), timeouts)
        assertEquals(1, player.addCount)
    }

    @Test
    fun frozenBufferTimesOutOnceAfterThreeSecondsWhenNotLoading() {
        val timeouts = mutableListOf<Long>()
        mount(timeouts)

        player.playbackStateValue = Player.STATE_BUFFERING
        player.isLoadingValue = false
        player.emitPlaybackState()
        harness.flush()
        harness.advanceSeconds(2)
        assertEquals(emptyList<Long>(), timeouts)
        harness.advanceSecond()
        assertEquals(listOf(100_000L), timeouts)
        harness.advanceSeconds(60)
        player.emitPlaybackState()
        harness.advanceSeconds(3)
        assertEquals("a reported fallback must not be scheduled again", 1, timeouts.size)
    }

    @Test
    fun frozenBufferTimesOutOnceAfterSixtySecondsWhenLoading() {
        val timeouts = mutableListOf<Long>()
        mount(timeouts)

        player.playbackStateValue = Player.STATE_BUFFERING
        player.isLoadingValue = true
        player.emitPlaybackState()
        harness.flush()
        harness.advanceSeconds(59)
        assertEquals(emptyList<Long>(), timeouts)
        harness.advanceSecond()
        assertEquals(listOf(100_000L), timeouts)
        harness.advanceSeconds(60)
        player.emitPlaybackState()
        harness.advanceSecond()
        assertEquals("a loading timeout is also single-shot", 1, timeouts.size)
    }

    @Test
    fun advancingReceivedBytesRestartsTheFullLoadingInactivityWindow() {
        val timeouts = mutableListOf<Long>()
        val bytes = mutableStateOf(0L)
        mount(timeouts, receivedBytes = { bytes.value })
        player.playbackStateValue = Player.STATE_BUFFERING
        player.isLoadingValue = true
        player.emitPlaybackState()
        harness.flush()
        repeat(70) {
            bytes.value += 1L
            harness.advanceSecond()
        }

        assertEquals(emptyList<Long>(), timeouts)
        harness.advanceSeconds(59)
        assertEquals("a prior transfer must restart the full 60-second loading window", emptyList<Long>(), timeouts)
        harness.advanceSecond()
        assertEquals(listOf(100_000L), timeouts)
    }

    @Test
    fun metadataAndCallbackUpdatesKeepListenerAndUseLatestCallback() {
        val original = mutableListOf<Long>()
        val refreshed = mutableListOf<Long>()
        val current = mutableStateOf(binding(original, metadataDurationSeconds = 600))
        harness.setContent { NativePlayerLifecycle(current.value) }
        harness.flush()
        player.emitIsPlaying(true)
        harness.flush()
        assertEquals(1, player.addCount)

        current.value = binding(refreshed, metadataDurationSeconds = 601)
        harness.flush()
        harness.flush()
        assertEquals("metadata refresh must retain the listener", 1, player.addCount)
        assertEquals(0, player.removeCount)

        player.playbackStateValue = Player.STATE_BUFFERING
        player.emitPlaybackState()
        harness.flush()
        harness.advanceSeconds(3)
        assertEquals(emptyList<Long>(), original)
        assertEquals(listOf(100_000L), refreshed)
    }

    private fun mountBeforeFirstFrame(timeouts: MutableList<Long>, receivedBytes: () -> Long = { 0L }) {
        harness.setContent { NativePlayerLifecycle(binding(timeouts, receivedBytes = receivedBytes)) }
        harness.flush()
    }

    private fun mount(timeouts: MutableList<Long>, receivedBytes: () -> Long = { 0L }) {
        mountBeforeFirstFrame(timeouts, receivedBytes)
        player.emitIsPlaying(true)
        harness.flush()
    }

    private fun binding(
        timeouts: MutableList<Long>,
        metadataDurationSeconds: Int = 600,
        startPositionMs: Long = 0L,
        onEnd: () -> Unit = {},
        onSnapshot: (Long, Long) -> Unit = { _, _ -> },
        onCheckpoint: (Long, Boolean) -> Unit = { _, _ -> },
        receivedBytes: () -> Long = { 0L },
        settings: () -> AppSettings = { AppSettings() },
        onAdvance: () -> Unit = {},
        stream: ResolvedVideoStream = ResolvedVideoStream("https://fixture.invalid/paused.mp4", null, emptyMap()),
        acceptsFailures: Boolean = true,
        onError: (Long, PlaybackException) -> Unit = { _, _ -> },
    ) = NativePlayerLifecycleBinding(
        player = player,
        localPlayer = localPlayer,
        stream = stream,
        acceptsFailures = acceptsFailures,
        videoId = 1L,
        pipPlayerHandle = object : PipPlayerHandle {
            override val isPlaying = false
            override fun play() = Unit
            override fun pause() = Unit
        },
        metadataDurationSeconds = metadataDurationSeconds,
        startPositionMs = startPositionMs,
        state = NativePlayerEventState(
            settings = settings,
            qualityOptions = { emptyList() },
            selectedQualityKey = { null },
            playbackPreferredQuality = { PreferredQuality.Auto },
            streamSelectedQualityKey = { null },
            fallbackSuppressedUntilMs = { 0L },
            onFallbackSuppressedUntilChanged = {},
            onPlaybackReady = {},
            onTracksChanged = {},
            onSelectedSubtitleKeyChanged = {},
            onSelectedQualityKeyChanged = {},
        ),
        callbacks = NativePlayerEventCallbacks(
            onPlaybackStarted = {},
            onPlaybackEnded = onEnd,
            onBufferingTimeout = timeouts::add,
            onAutoAdvance = onAdvance,
            onPlaybackError = onError,
            onProgressSnapshot = onSnapshot,
            onCheckpoint = onCheckpoint,
            onDispose = {},
        ),
        receivedNetworkBytes = receivedBytes,
        showNextEpisodeCountdown = false,
    )

    private class ProbePlayer(local: ExoPlayer) : ForwardingPlayer(local) {
        private val listeners = linkedSetOf<Player.Listener>()
        var addCount = 0
            private set
        var removeCount = 0
            private set
        var playbackStateValue = Player.STATE_READY
        var positionMs = 100_000L
        var bufferedPositionMs = 170_000L
        var isLoadingValue = false
        var playWhenReadyValue = true

        override fun addListener(listener: Player.Listener) {
            addCount++
            listeners += listener
        }

        override fun removeListener(listener: Player.Listener) {
            removeCount++
            listeners -= listener
        }

        var remote = false
        override fun getDeviceInfo(): DeviceInfo =
            if (remote) DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build() else super.getDeviceInfo()
        override fun getPlaybackState() = playbackStateValue
        override fun getCurrentPosition() = positionMs
        override fun getBufferedPosition() = bufferedPositionMs
        override fun getDuration() = 600_000L
        override fun getContentDuration() = 600_000L
        override fun getPlayWhenReady() = playWhenReadyValue
        override fun isLoading() = isLoadingValue
        override fun getPlaybackSuppressionReason() = Player.PLAYBACK_SUPPRESSION_REASON_NONE

        fun emitPlaybackState() = listeners.toList().forEach { it.onPlaybackStateChanged(playbackStateValue) }
        fun emitSourceError() = listeners.toList().forEach {
            it.onPlayerError(PlaybackException("Source", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        }
        fun emitFirstFrame() = listeners.toList().forEach { it.onRenderedFirstFrame() }
        fun emitIsPlaying(isPlaying: Boolean) = listeners.toList().forEach { it.onIsPlayingChanged(isPlaying) }
        fun emitPlayWhenReady(ready: Boolean) {
            playWhenReadyValue = ready
            listeners.toList().forEach {
                it.onPlayWhenReadyChanged(ready, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            }
        }
    }

    private class LifecycleHarness {
        private val frameClock = BroadcastFrameClock()
        private val scope = CoroutineScope(Dispatchers.Main.immediate + frameClock)
        private val recomposer = Recomposer(scope.coroutineContext)
        private val composition = Composition(UnitApplier(), recomposer)
        private val recomposeJob: Job = scope.launch { recomposer.runRecomposeAndApplyChanges() }

        fun setContent(content: @androidx.compose.runtime.Composable () -> Unit) {
            composition.setContent(content)
        }

        fun advanceSecond() {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            flush()
        }

        fun advanceSeconds(seconds: Int) = repeat(seconds) { advanceSecond() }

        fun flush() = runBlocking {
            Snapshot.sendApplyNotifications()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            frameClock.sendFrame(System.nanoTime())
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }

        fun close() {
            composition.dispose()
            recomposer.cancel()
            recomposeJob.cancel()
            scope.cancel()
        }
    }

    private class UnitApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }
}
