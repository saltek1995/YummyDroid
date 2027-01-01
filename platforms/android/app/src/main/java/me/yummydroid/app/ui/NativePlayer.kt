package me.yummydroid.app.ui

import me.yummydroid.app.data.yummyAudioHost
import me.yummydroid.app.player.PLAYBACK_SEEK_BUFFER_GRACE_MS
import me.yummydroid.app.player.PlaybackStall
import me.yummydroid.app.player.PlaybackWait
import me.yummydroid.app.player.PlaybackSample
import me.yummydroid.app.player.PlaybackWatchdog
import me.yummydroid.app.player.resolvedPlaybackDurationMs
import androidx.compose.runtime.SideEffect

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import me.yummydroid.app.mediaMemoryBudget
import me.yummydroid.app.player.PlaybackChangeKind
import me.yummydroid.app.player.PlayerSelection
import me.yummydroid.app.player.playerSelection

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.DeviceInfo
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.R as Media3R
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import me.yummydroid.app.AppLog
import me.yummydroid.app.PipPlayerHandle
import me.yummydroid.app.PlaybackCheckpoint
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.PlaybackPosition
import me.yummydroid.app.PlayerPipController
import me.yummydroid.app.R
import me.yummydroid.app.createYummyCastPlaybackPayload
import me.yummydroid.app.data.isPlaybackOnlySource
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.defaultVideoPlaybackClient
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.playbackScreenHeightPx
import me.yummydroid.app.sourceSelectionKey

internal data class SubtitleRecovery(val failed: Boolean, val retry: () -> Unit)
internal val LocalSubtitleRecovery = staticCompositionLocalOf { SubtitleRecovery(false) {} }
internal val LocalPlayerCastEnabled = staticCompositionLocalOf { true }

@OptIn(UnstableApi::class)
internal val LocalAudioOutputDecorator = staticCompositionLocalOf<(AudioOutputProvider) -> AudioOutputProvider> { { it } }

private fun playerControllerState(
    binding: NativeVideoPlayerRuntimeBinding,
    session: NativeVideoPlayerRuntimeSession,
): PlayerControllerState {
    val selection = session.selection
    return PlayerControllerState(
        player = session.player,
        playbackPlayer = session.playbackPlayer,
        castSession = session.castSession,
        isRemotePlayback = session.castSession.isRemotePlayback.value,
        stream = binding.stream,
        animeTitle = binding.animeTitle,
        currentVideo = binding.currentVideo,
        selectedVideo = binding.selectedVideo,
        selectionPending = binding.selectionPositionMs != null,
        requestedQuality = binding.requestedQuality,
        offlineMode = binding.offlineMode,
        isLocalPlayback = binding.isLocalPlayback(),
        groups = binding.groups,
        voiceOptions = selection.voiceOptions,
        selectedKey = binding.selectedKey,
        sourceOptions = selection.playbackSourceOptions,
        selectedSourceKey = binding.selectedSourceKey,
        previousVideo = binding.previousVideo,
        nextVideo = binding.nextVideo,
        allowSubscription = binding.allowSubscription,
        subscriptionActive = binding.subscriptionActive,
        qualityOptions = selection.qualityOptions,
        selectedQualityKey = selection.selectedQualityKey,
        subtitleOptions = selection.subtitleOptions,
        subtitlesLoading = selection.subtitlesLoading,
        selectedSubtitleKey = selection.selectedSubtitleKey,
        canUsePictureInPicture = binding.canUsePictureInPicture,
        settings = binding.settings,
        texts = session.playerControlTexts,
    )
}

internal fun createNativeVideoPlayerControllerBinding(
    binding: NativeVideoPlayerRuntimeBinding,
    session: NativeVideoPlayerRuntimeSession,
    latestBinding: () -> NativeVideoPlayerRuntimeBinding = { binding },
    latestSession: () -> NativeVideoPlayerRuntimeSession = { session },
    retrySubtitles: (() -> Unit)? = null,
    state: PlayerControllerState = playerControllerState(binding, session),
): PlayerControllerBinding {
    return PlayerControllerBinding(
        state = state,
        onToggleSubscription = { latestBinding().onToggleSubscription() },
        onSelectedQualityKeyChange = { key -> latestSession().selection.onSelectedQualityKeyChanged(key) },
        retrySubtitles = retrySubtitles,
        onSelectedSubtitleKeyChange = session.selection.onControllerSelectedSubtitleKeyChanged,
        onCastSelection = { video, quality ->
            latestBinding().selectOnCast(latestSession(), state.selectedVideo, state.castSession, video, quality)
        },
        onEnterPictureInPicture = { latestBinding().onEnterPictureInPicture() },
        onSettingsChange = { settings -> latestBinding().onSettingsChange(settings) },
        onBack = { latestBinding().onBack() },
        onRequestPlay = { latestSession().playbackActions.requestStart() },
        onPausePlayback = { latestSession().playbackActions.pause() },
        onExternalOpened = {
            val current = latestSession()
            current.reportProgress()
            current.playbackActions.pause()
        },
        onPlayerControlSeek = { positionMs ->
            val current = latestBinding()
            current.onPlayerControlSeek(current.selectedVideo, positionMs)
        },
    )
}

private fun NativeVideoPlayerRuntimeBinding.selectOnCast(
    active: NativeVideoPlayerRuntimeSession,
    expectedVideo: VideoVariant,
    expectedSession: PlayerCastSession,
    video: VideoVariant,
    quality: PreferredQuality?,
) {
    if (episodeResumeChoicePending || selectedVideo != expectedVideo) return
    if (active.castSession !== expectedSession || !active.castSession.isRemotePlayback.value) return
    val change = selectedVideo.castPlaybackSelection(
        video, quality ?: requestedQuality,
        CastPlaybackReturnState(active.playbackPlayer.currentPosition, active.playbackPlayer.playWhenReady),
        selectionPositionMs, playWhenReady,
    )
    active.selectionLoading.value = true
    active.playbackActions.pauseForSelection()
    onCastSelection(if (quality != null) change.copy(kind = PlaybackChangeKind.Quality) else change)
}

private fun NativeVideoPlayerRuntimeBinding.isLocalPlayback(): Boolean =
    stream.url.startsWith("file:", ignoreCase = true) ||
        stream.url.startsWith("content:", ignoreCase = true) ||
        currentVideo.localPlaybackUrl.isNotBlank()

@Composable
private fun rememberNativeVideoPlayerControllerBinding(
    binding: NativeVideoPlayerRuntimeBinding,
    session: NativeVideoPlayerRuntimeSession,
): PlayerControllerBinding {
    val latestBinding = rememberUpdatedState(binding)
    val latestSession = rememberUpdatedState(session)
    val state = playerControllerState(binding, session)
    val metadata = LocalSubtitleRecovery.current
    val deferred = rememberDeferredSubtitleRetry(binding.stream, session.playbackPlayer, session.reusablePlayer)
    val retry = when {
        session.player is YummyPlayer -> null
        deferred != null -> deferred
        state.subtitleOptions.isNotEmpty() || binding.playbackMetadataLoading -> null
        metadata.failed || binding.stream.subtitleValidationFailed -> metadata.retry
        else -> null
    }
    return remember(state, retry) {
        createNativeVideoPlayerControllerBinding(
            binding = binding,
            session = session,
            latestBinding = { latestBinding.value },
            latestSession = { latestSession.value },
            retrySubtitles = retry,
            state = state,
        )
    }
}

@Composable
internal fun rememberDeferredSubtitleRetry(
    stream: ResolvedVideoStream, player: Player, reusable: ReusableVideoPlayer?,
): (() -> Unit)? {
    val deferred = remember(stream.subtitles) { stream.subtitles.mapNotNull { it.deferredLoad }.distinct() }
    // Read every status even when several tracks fail together.
    val failed = deferred.filter { it.failed.collectAsState().value }
    // A restart may reuse both the underlying player and URL. Cancel the previous
    // session's suspended update even if the media item would still match by URI.
    val scope = key(player, stream.playbackEventIdentity()) { rememberCoroutineScope() }
    if (failed.isEmpty()) return null
    var retrying by remember(scope) { mutableStateOf(false) }
    return remember(scope, stream, failed, reusable) {
        {
            if (!retrying) {
                retrying = true
                scope.launch {
                    try {
                        val session = reusable?.subtitleSession(stream)
                        val tracks = withContext(Dispatchers.IO) {
                            stream.subtitles.map { track ->
                                val loader = track.deferredLoad
                                val uri = if (loader != null && loader in failed) {
                                    loader.resolve(retryFailed = true, session = session)
                                } else null
                                if (uri == null) track else track.copy(uri = uri, deferredLoad = null)
                            }
                        }
                        if (tracks != stream.subtitles) {
                            player.updateResolvedSubtitleMediaItemWhenReady(
                                stream.copy(subtitles = tracks).toMediaItem(player.currentMediaItem?.mediaMetadata ?: MediaMetadata.EMPTY),
                            )
                        }
                    } finally {
                        retrying = false
                    }
                }
            }
        }
    }
}

// Snapshot the receiver before the temporary pause. While replacing a retained frame,
// the pending request already owns the position and intent, including any user edits.
internal fun VideoVariant.castPlaybackSelection(
    next: VideoVariant,
    quality: PreferredQuality,
    receiver: CastPlaybackReturnState,
    pendingPositionMs: Long?,
    pendingPlayWhenReady: Boolean,
): PlayerSelection = playerSelection(
    next, pendingPositionMs ?: receiver.positionMs, quality,
    if (pendingPositionMs == null) receiver.playWhenReady else pendingPlayWhenReady,
)

// NativeVideoPlayerLifecycle
internal fun resolvePlaybackQualitySelection(
    resolvedSourceKey: String?,
    selectedQualityKey: String? = null,
    qualityOptions: List<QualityOption>,
    trackOptions: List<QualityOption>,
    playbackPreferredQuality: PreferredQuality,
    actualQualityKey: String?,
): String? {
    // In Auto this key is an observation, not a request to keep that height.
    val retainSelectedQuality = shouldRetainSelectedPlaybackQuality(
        playbackPreferredQuality,
        selectedQualityKey,
    )
    if (retainSelectedQuality && selectedQualityKey != null && qualityOptions.any { it.matchesSelectedQualityKey(selectedQualityKey) }) {
        return selectedQualityKey
    }
    val resolvedSourceQualityKey = resolvedSourceKey?.takeIf {
        shouldUseResolvedSourcePlaybackQuality(playbackPreferredQuality, actualQualityKey)
    }
    if (resolvedSourceQualityKey != null &&
        qualityOptions.any { it.matchesSelectedQualityKey(resolvedSourceQualityKey) }
    ) {
        return resolvedSourceQualityKey
    }
    val explicitPreferredQuality = playbackPreferredQuality.takeUnless { it == PreferredQuality.Auto }
    explicitPreferredQuality
        ?.let(qualityOptions::preferredOption)
        ?.let { preferredOption ->
            return preferredOption.qualityOptionIdentity()
        }
    val selectedKey = trackOptions
        .firstOrNull { it.matchesSelectedQualityKey(actualQualityKey) }
        ?.qualityOptionIdentity()
        ?: actualQualityKey?.qualityIdentityFromLabel()
        ?: actualQualityKey
    return selectedKey
}

private fun shouldRetainSelectedPlaybackQuality(
    playbackPreferredQuality: PreferredQuality,
    selectedQualityKey: String?,
): Boolean = playbackPreferredQuality != PreferredQuality.Auto || selectedQualityKey?.startsWith("local:") == true

private fun shouldUseResolvedSourcePlaybackQuality(
    playbackPreferredQuality: PreferredQuality,
    actualQualityKey: String?,
): Boolean = playbackPreferredQuality != PreferredQuality.Auto || actualQualityKey == null

internal class NativePlayerEventState(
    val settings: () -> AppSettings,
    val qualityOptions: () -> List<QualityOption>,
    val selectedQualityKey: () -> String?,
    val playbackPreferredQuality: () -> PreferredQuality,
    val streamSelectedQualityKey: () -> String?,
    val fallbackSuppressedUntilMs: () -> Long,
    val onFallbackSuppressedUntilChanged: (Long) -> Unit,
    val onPlaybackReady: () -> Unit,
    val onTracksChanged: (Tracks) -> Unit,
    val onSelectedSubtitleKeyChanged: (String) -> Unit,
    val onSelectedQualityKeyChanged: (String?) -> Unit,
)

internal class NativePlayerEventCallbacks(
    val onPlaybackStarted: () -> Unit,
    val onPlaybackEnded: () -> Unit,
    val onBufferingTimeout: (Long) -> Unit,
    val onAutoAdvance: () -> Unit,
    val onPlaybackError: (Long, PlaybackException) -> Unit,
    val onProgressSnapshot: (Long, Long) -> Unit,
    val onCheckpoint: (Long, Boolean) -> Unit = { _, _ -> },
    val onSeek: (Long) -> Unit = {},
    val onIntentChanged: (Boolean) -> Unit = {},
    val onDispose: () -> Unit = {},
)

private fun Player.historyDurationMs(metadataDurationSeconds: Int?, positionMs: Long): Long {
    // A short catalog estimate must not truncate a later frame and mark the episode complete.
    val estimate = metadataDurationSeconds?.takeIf { it * 1_000L >= positionMs }
    return resolvedPlaybackDurationMs(duration, contentDuration, estimate) ?: 0L
}

// A tick, opening an external player, pausing and disposing can all observe the same frame.
internal class NativeProgressSnapshots {
    private var last: PlaybackPosition? = null

    fun report(
        player: Player,
        metadataDurationSeconds: Int?,
        positionMs: Long = player.currentPosition,
        seek: Boolean = false,
        publish: (Long, Long) -> Unit,
    ) {
        val snapshot = PlaybackPosition.observed(
            positionMs, player.historyDurationMs(metadataDurationSeconds, positionMs), allowReset = seek,
        ) ?: return
        if (!seek && snapshot == last) return
        last = snapshot
        publish(snapshot.positionMs, snapshot.durationMs)
    }
}

internal class NativePlayerLifecycleBinding(
    val player: Player,
    val localPlayer: Player,
    val stream: ResolvedVideoStream,
    val videoId: Long,
    val pipPlayerHandle: PipPlayerHandle,
    val metadataDurationSeconds: Int?,
    val state: NativePlayerEventState,
    val callbacks: NativePlayerEventCallbacks,
    val receivedNetworkBytes: () -> Long = { 0L },
    val startPositionMs: Long = 0L,
    val canDelayNextEpisode: () -> Boolean = { true },
    val showNextEpisodeCountdown: Boolean = true,
    val acceptsFailures: Boolean = true,
    val progress: NativeProgressSnapshots = NativeProgressSnapshots(),
)

@Composable
internal fun NativePlayerLifecycle(binding: NativePlayerLifecycleBinding) {
    val fallbackScope = rememberCoroutineScope()
    // Each playback identity owns its holder: disposing A must never report A's progress as B.
    val currentBinding = remember(binding.player, binding.videoId, binding.stream.playbackEventIdentity()) {
        mutableStateOf(binding)
    }
    currentBinding.value = binding
    val countdown = rememberEpisodeAdvance(
        identity = currentBinding,
        settings = { currentBinding.value.state.settings() },
        available = {
            val latest = currentBinding.value
            latest.player.playbackState == Player.STATE_ENDED &&
                latest.player.deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE && latest.canDelayNextEpisode()
        },
        showDialog = binding.showNextEpisodeCountdown,
        onAdvance = { currentBinding.value.callbacks.onAutoAdvance() },
    )
    val listener = remember(currentBinding) {
        NativePlayerEventListener({ currentBinding.value }, fallbackScope, countdown)
    }
    LaunchedEffect(listener, binding.acceptsFailures) { listener.updatePlaybackWatchdog() }
    DisposableEffect(listener) {
        PlayerPipController.registerPlayer(binding.pipPlayerHandle)
        binding.player.addListener(listener)
        onDispose {
            listener.dispose()
            binding.player.removeListener(listener)
            PlayerPipController.unregisterPlayer(binding.pipPlayerHandle)
            currentBinding.value.callbacks.onDispose()
        }
    }
}

@OptIn(UnstableApi::class)
private class NativePlayerEventListener(
    private val currentBinding: () -> NativePlayerLifecycleBinding,
    private val fallbackScope: CoroutineScope,
    private val countdown: NextEpisodeCountdown,
) : Player.Listener {
    private val binding: NativePlayerLifecycleBinding get() = currentBinding()
    private val progress = binding.progress
    private var playedSincePause = binding.player.isPlaying
    private var fallbackReported = false
    private var playbackStartedReported = false
    private var playbackEndedReported = false
    private var watchdogJob: Job? = null

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_DEVICE_INFO_CHANGED)) {
            PlayerPipController.notifyPlayingChanged()
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) {
            playedSincePause = true
            playbackEndedReported = false
            reportPlaybackStarted()
        }
        updatePlaybackWatchdog()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) {
            countdown.cancel()
            reportPause()
        }
        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
            binding.callbacks.onIntentChanged(playWhenReady)
        }
        updatePlaybackWatchdog()
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        // Transient audio focus loss stops playback without changing the viewer's intent.
        if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) reportPause()
    }

    private fun reportPause() {
        if (!playedSincePause) return
        playedSincePause = false
        if (playbackEndedReported || fallbackReported || !binding.acceptsFailures) return
        if (binding.player.playbackState == Player.STATE_READY) reportIfMoved(binding.player.currentPosition)
    }

    private fun reportIfMoved(positionMs: Long) {
        // A paused preview can render its first frame without advancing playback.
        if (positionMs == binding.startPositionMs) return
        progress.report(
            binding.player, binding.metadataDurationSeconds, positionMs, publish = binding.callbacks.onProgressSnapshot,
        )
    }

    override fun onRenderedFirstFrame() {
        reportPlaybackStarted()
        updatePlaybackWatchdog()
    }

    override fun onTracksChanged(currentTracks: Tracks) {
        if (binding.player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) return
        binding.state.onTracksChanged(currentTracks)
        val subtitleKey = currentTracks.currentSubtitleKey() ?: SUBTITLE_OFF_KEY
        binding.state.onSelectedSubtitleKeyChanged(subtitleKey)

        updateQualityDisplay()
    }

    private fun updateQualityDisplay(actualQualityKey: String? = binding.localPlayer.currentQualityKey()) {
        val selectedKey = resolvePlaybackQualitySelection(
            resolvedSourceKey = binding.state.streamSelectedQualityKey(),
            selectedQualityKey = binding.state.selectedQualityKey(),
            qualityOptions = binding.state.qualityOptions(),
            trackOptions = binding.localPlayer.currentTracks.videoQualityOptions(),
            playbackPreferredQuality = binding.state.playbackPreferredQuality(),
            actualQualityKey = actualQualityKey,
        )
        binding.state.onSelectedQualityKeyChanged(selectedKey)
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (binding.player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) return
        updateQualityDisplay(videoSize.height.takeIf { it > 0 }?.let { "height:$it" }
            ?: binding.localPlayer.currentQualityKey())
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState != Player.STATE_ENDED) countdown.cancel()
        updatePlaybackWatchdog()
        if (playbackState == Player.STATE_READY) binding.state.onPlaybackReady()
        if (playbackState == Player.STATE_ENDED && !playbackEndedReported) {
            playbackEndedReported = true
            val player = binding.player
            val position = player.currentPosition
            // Metadata alone cannot establish completion on an empty timeline.
            val duration = if (position > 0L) {
                player.historyDurationMs(binding.metadataDurationSeconds, position)
            } else player.duration
            me.yummydroid.app.finishPlayback(
                position, duration,
                binding.callbacks.onProgressSnapshot, binding.callbacks.onPlaybackEnded,
            )
            countdown.start()
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        binding.state.onFallbackSuppressedUntilChanged(
            SystemClock.elapsedRealtime() + PLAYBACK_SEEK_BUFFER_GRACE_MS,
        )
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            countdown.cancel()
            val positionMs = newPosition.positionMs.coerceAtLeast(0L)
            binding.callbacks.onSeek(positionMs)
            progress.report(
                binding.player, binding.metadataDurationSeconds, positionMs, seek = true,
                publish = binding.callbacks.onProgressSnapshot,
            )
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        if (fallbackReported || !binding.acceptsFailures) return
        binding.player.recordPlaybackTrigger(PlaybackTriggerReason.PlayerError, error)
        logPlaybackError(error)
        watchdogJob?.cancel()
        watchdogJob = null
        fallbackReported = true
        binding.callbacks.onPlaybackError(
            binding.player.currentPosition.takeIf { it >= 0L } ?: binding.startPositionMs,
            error,
        )
    }

    fun dispose() {
        val failedBeforeStart = fallbackReported && !playbackStartedReported
        fallbackReported = true
        countdown.cancel()
        watchdogJob?.cancel()
        val position = binding.player.currentPosition
        // Capture the final intent and position together before the Cast wrapper releases
        // and pauses its local player. Periodic history writes must not drive the route.
        val player = binding.player
        if (!playbackEndedReported && player.canCheckpointOnDispose()) {
            binding.callbacks.onCheckpoint(position, player.playWhenReady)
        }
        if (!playbackEndedReported && !failedBeforeStart) reportIfMoved(position)
    }

    private fun Player.canCheckpointOnDispose(): Boolean =
        deviceInfo.playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE &&
            (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING)

    private fun reportPlaybackStarted() {
        if (playbackStartedReported) return
        playbackStartedReported = true
        binding.callbacks.onPlaybackStarted()
    }

    private fun playbackWait(): PlaybackWait? {
        if (!binding.acceptsFailures || !binding.player.playWhenReady) return null
        return media3PlaybackWait(binding.player.playbackState, playbackStartedReported, fallbackReported)
    }

    fun updatePlaybackWatchdog() {
        if (playbackWait() == null) {
            watchdogJob?.cancel()
            watchdogJob = null
        } else if (watchdogJob?.isActive != true) {
            watchdogJob = fallbackScope.launch { monitorPlayback() }
        }
    }

    private suspend fun monitorPlayback() {
        val watchdog = PlaybackWatchdog()
        while (true) {
            val wait = playbackWait() ?: return
            val current = binding
            val stall = current.observePlaybackStall(watchdog, wait)
            if (stall != null) {
                fallbackReported = true
                val reason = if (stall.wait == PlaybackWait.Startup) PlaybackTriggerReason.StartupTimeout
                    else PlaybackTriggerReason.BufferingTimeout
                current.player.recordPlaybackTrigger(reason, timeoutMs = stall.timeoutMs, inactivityMs = stall.inactivityMs)
                current.callbacks.onBufferingTimeout(current.player.currentPosition.coerceAtLeast(0L))
                return
            }
            delay(1_000L)
        }
    }

    private fun NativePlayerLifecycleBinding.observePlaybackStall(
        watchdog: PlaybackWatchdog,
        wait: PlaybackWait,
    ): PlaybackStall? {
        val now = SystemClock.elapsedRealtime()
        return watchdog.observe(
            nowMs = now,
            wait = wait,
            preset = state.settings().playerBufferPreset,
            enabled = playbackStallMonitoringEnabled(player.playWhenReady, player.playbackSuppressionReason) &&
                !(player is YummyPlayer && player.waitingForAd(now)),
            suppressedUntilMs = state.fallbackSuppressedUntilMs(),
            sample = PlaybackSample(
                positionMs = player.currentPosition,
                bufferedPositionMs = player.bufferedPosition,
                durationMs = resolvedPlaybackDurationMs(player.duration, player.contentDuration, metadataDurationSeconds),
                receivedBytes = receivedNetworkBytes(),
                isLoading = player.isLoading,
                remote = player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE,
            ),
        )
    }

    private fun logPlaybackError(error: PlaybackException) {
        val status = error.playbackHttpDetails()?.statusCode
        AppLog.w("YummyDroidPlayer", "Playback failed: ${error.errorCodeName}, HTTP $status")
    }
}

internal fun isRecoverableSourceErrorCode(errorCode: Int): Boolean {
    return errorCode in recoverableSourceErrorCodes
}

private val recoverableSourceErrorCodes = setOf(
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
)

internal fun PlaybackException.asPlaybackFailure(): PlaybackFailure {
    val source = media3SourceFailure()
    if (source?.kind == PlaybackFailureKind.VideoUnavailable) return source
    val kind = if (isRecoverableSourceErrorCode(errorCode)) PlaybackFailureKind.SourceUnavailable
        else PlaybackFailureKind.PlayerError
    return source?.copy(kind = kind) ?: PlaybackFailure(kind)
}

internal fun playbackStallMonitoringEnabled(playWhenReady: Boolean, suppressionReason: Int): Boolean =
    playWhenReady && suppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE

// NativeVideoPlayerQualitySelection
internal data class NativePlayerQualitySelection(
    val options: List<QualityOption>,
    val selectedKey: String?,
    val streamSelectedKey: String?,
    val onSelectedKeyChanged: (String?) -> Unit,
)

@Composable
internal fun rememberNativePlayerQualitySelection(
    stream: ResolvedVideoStream,
    currentVideo: VideoVariant,
    player: ExoPlayer,
    playerControlTexts: PlayerControlTexts,
    groups: Map<String, List<VideoVariant>>,
    selectedKey: String?,
    playbackPreferredQuality: PreferredQuality,
    offlineMode: Boolean,
    tracks: Tracks,
): NativePlayerQualitySelection {
    val onlineQualityOptions = remember(tracks) { tracks.videoQualityOptions() }
    val sourceQualityOptions = remember(
        groups,
        selectedKey,
        currentVideo.sourceSelectionKey,
        currentVideo.matchingEpisodeKey,
        currentVideo.matchingVoiceKey,
    ) {
        val sourceVideos = groups[selectedKey].orEmpty()
            .ifEmpty { groups[currentVideo.matchingVoiceKey].orEmpty() }
        sourceVideos.sourceQualityOptionsFor(currentVideo)
    }
    val streamQualityOptions = remember(stream.availableQualities) {
        stream.availableQualities.sourceQualityOptions()
    }
    val localQualityOptions = remember(
        currentVideo.matchingEpisodeKey,
        currentVideo.matchingVoiceKey,
        currentVideo.localPlaybackUrl,
        currentVideo.localFiles,
    ) {
        currentVideo.localQualityOptions()
    }
    val qualityOptions = remember(
        onlineQualityOptions,
        sourceQualityOptions,
        streamQualityOptions,
        localQualityOptions,
        offlineMode,
        currentVideo.isOfflineAvailable,
        playerControlTexts.downloaded,
    ) {
        mergeVideoQualityOptions(
            onlineOptions = resolvedOnlineQualityOptions(
                streamOptions = streamQualityOptions,
                trackOptions = if (currentVideo.isOfflineAvailable) emptyList() else onlineQualityOptions,
                sourceOptions = sourceQualityOptions,
            ),
            localOptions = localQualityOptions,
            offlineMode = offlineMode,
            downloadedLabel = playerControlTexts.downloaded,
        )
    }
    val streamSelectedQualityKey = remember(currentVideo.id, stream.url, stream.selectedVideoHeight) {
        stream.selectedVideoHeight
            ?.takeIf { it > 0 }
            ?.let { "height:$it" }
    }
    var selectedQualityKey by remember(currentVideo.id, stream.url, stream.selectedVideoHeight, playbackPreferredQuality) {
        mutableStateOf(
            resolveInitialNativeQualityKey(
                selectedLocalQualityKey = currentVideo.selectedLocalQualityKey(stream.url),
                streamSelectedQualityKey = streamSelectedQualityKey,
                qualityOptions = qualityOptions,
                playbackPreferredQuality = playbackPreferredQuality,
            ),
        )
    }
    NativePlayerQualitySelectionEffects(
        player = player,
        streamUrl = stream.url,
        qualityOptions = qualityOptions,
        trackOptions = onlineQualityOptions,
        streamSelectedQualityKey = streamSelectedQualityKey,
        playbackPreferredQuality = playbackPreferredQuality,
        selectedQualityKey = selectedQualityKey,
        onSelectedQualityKeyChanged = { selectedQualityKey = it },
    )
    return NativePlayerQualitySelection(
        options = qualityOptions,
        selectedKey = selectedQualityKey,
        streamSelectedKey = streamSelectedQualityKey,
        onSelectedKeyChanged = { selectedQualityKey = it },
    )
}

@Composable
private fun NativePlayerQualitySelectionEffects(
    player: ExoPlayer,
    streamUrl: String,
    qualityOptions: List<QualityOption>,
    trackOptions: List<QualityOption>,
    streamSelectedQualityKey: String?,
    playbackPreferredQuality: PreferredQuality,
    selectedQualityKey: String?,
    onSelectedQualityKeyChanged: (String?) -> Unit,
) {
    val currentOnSelectionChanged = rememberUpdatedState(onSelectedQualityKeyChanged)
    LaunchedEffect(player, streamUrl, qualityOptions, trackOptions, streamSelectedQualityKey, playbackPreferredQuality, selectedQualityKey) {
        val selectedKey = resolvePlaybackQualitySelection(
            resolvedSourceKey = streamSelectedQualityKey,
            selectedQualityKey = selectedQualityKey,
            qualityOptions = qualityOptions,
            trackOptions = trackOptions,
            playbackPreferredQuality = playbackPreferredQuality,
            actualQualityKey = player.currentQualityKey(),
        )
        // Menu options may come from source metadata without a playable group.
        // Enforce intent against the actual player tracks, never the display key.
        player.applyPlaybackQualityPreference(playbackPreferredQuality, trackOptions)
        if (selectedKey != selectedQualityKey) currentOnSelectionChanged.value(selectedKey)
    }
}

// NativeVideoPlayerRuntime
@OptIn(UnstableApi::class)
@Composable
internal fun NativeVideoPlayerRuntime(
    binding: NativeVideoPlayerRuntimeBinding,
    clientSurface: @Composable (NativeVideoPlayerRuntimeSession, PlayerControllerBinding) -> Unit,
) {
    val session = rememberNativeVideoPlayerRuntimeSession(binding)
    val controllerInput = (session.playbackPlayer as? YummyPlayer)?.let { player ->
        binding.copy(currentVideo = player.controllerVideo(binding.currentVideo))
    } ?: binding
    val controllerBinding = rememberNativeVideoPlayerControllerBinding(controllerInput, session)
    BindNativeVideoPlayerRuntimeEffects(binding, session)
    clientSurface(session, controllerBinding)
}

/** A decoded frame is released only after the host has drawn it without the preparation mask. */
internal fun Modifier.nativeVideoPresentation(session: NativeVideoPlayerRuntimeSession): Modifier {
    val token = session.displayModePlayer?.presentationToken
    return drawWithContent {
        drawContent()
        if (token != null) session.playerView.value?.post {
            session.displayModePlayer.acknowledgeVideoPresentation(token)
        }
    }
}

internal fun selectNativePlayerViewPlayer(
    localPlayer: Player,
    playbackPlayer: Player,
    isRemotePlayback: Boolean,
): Player = if (isRemotePlayback) playbackPlayer else localPlayer

// Only asynchronous handoffs belong here. The engine publishes buffering on every refresh.
internal fun shouldShowNativePlayerLoading(
    resolving: Boolean,
    selectionPending: Boolean,
    castConnectionPending: Boolean = false,
): Boolean = resolving || selectionPending || castConnectionPending

internal fun shouldUpdateCurrentMediaItemForResolvedSubtitles(
    isPlaying: Boolean,
    playWhenReady: Boolean,
    playbackState: Int,
): Boolean {
    return !isPlaying && !playWhenReady && playbackState != Player.STATE_BUFFERING
}

internal fun Player.updateCurrentMediaItemIfSameVideo(mediaItem: MediaItem): Boolean {
    if (
        !shouldUpdateCurrentMediaItemForResolvedSubtitles(
            isPlaying = isPlaying,
            playWhenReady = playWhenReady,
            playbackState = playbackState,
        )
    ) {
        return false
    }
    val currentUri = currentMediaItem?.localConfiguration?.uri ?: return false
    val replacementUri = mediaItem.localConfiguration?.uri ?: return false
    if (currentUri != replacementUri) return false
    val itemIndex = currentMediaItemIndex.takeIf { it >= 0 } ?: return false
    replaceMediaItem(itemIndex, mediaItem)
    return true
}

internal suspend fun Player.updateResolvedSubtitleMediaItemWhenReady(mediaItem: MediaItem): Boolean {
    awaitNativePlaybackReadyOrTerminal()
    return updateCurrentMediaItemIfSameVideo(mediaItem)
}

// NativeVideoPlayerRuntimeBinding
internal data class NativeVideoPlayerRuntimeBinding(
    val stream: ResolvedVideoStream,
    val animeTitle: String,
    val currentVideo: VideoVariant,
    val interactive: Boolean,
    val settings: AppSettings,
    val startPositionMs: Long,
    val playbackPreferredQuality: PreferredQuality,
    val playbackMetadataLoading: Boolean,
    val playbackSelectionResolving: Boolean,
    val playWhenReady: Boolean,
    val groups: Map<String, List<VideoVariant>>,
    val selectedKey: String?,
    val sourceOptions: List<SourceOption>,
    val selectedSourceKey: String?,
    val previousVideo: VideoVariant?,
    val nextVideo: VideoVariant?,
    val allowSubscription: Boolean,
    val subscriptionActive: Boolean,
    val onToggleSubscription: () -> Unit,
    val onCastSelection: (PlayerSelection) -> Unit,
    val onPlayVideoAt: (VideoVariant, Long) -> Unit,
    val onPlaybackFailed: (VideoVariant, Long, PlaybackFailure) -> Unit,
    val onPlaybackStarted: (VideoVariant) -> Unit,
    val onPlaybackEnded: (VideoVariant) -> Unit,
    val onPlaybackProgress: (VideoVariant, Long, Long) -> Unit,
    val onPlaybackCheckpoint: (PlaybackCheckpoint) -> Unit = {},
    val onPlaybackSeek: (VideoVariant, Long) -> Unit = { _, _ -> },
    val onPlaybackIntentChanged: (VideoVariant, Boolean) -> Unit = { _, _ -> },
    val canUsePictureInPicture: Boolean,
    val isInPictureInPicture: Boolean,
    val onEnterPictureInPicture: () -> Unit,
    val onSettingsChange: (AppSettings) -> Unit,
    val onBack: () -> Unit,
    val offlineMode: Boolean,
    val modifier: Modifier,
    val selectedVideo: VideoVariant = currentVideo,
    val requestedQuality: PreferredQuality = playbackPreferredQuality,
    val selectionPositionMs: Long? = null,
    val episodeResumeChoicePending: Boolean = false,
    val playbackError: String? = null,
    val onRetry: () -> Unit = {},
    val onPlayerControlIntentChanged: (VideoVariant, Boolean) -> Unit = { _, _ -> },
    val onPlayerControlSeek: (VideoVariant, Long) -> Unit = { _, _ -> },
)

internal fun NativeVideoPlayerRuntimeSession.reportProgress() {
    val video = currentProgressVideo.value
    progress.report(playbackPlayer, video.durationSeconds) { positionMs, durationMs ->
        currentProgressCallback.value(video, positionMs, durationMs)
    }
}

internal fun NativeVideoPlayerRuntimeBinding.shouldPlayOnLoad(replacedIntent: Boolean? = null): Boolean =
    !episodeResumeChoicePending && (replacedIntent ?: playWhenReady)

// NativeVideoPlayerRuntimeEffects
@Composable
internal fun BindNativeVideoPlayerRuntimeEffects(
    binding: NativeVideoPlayerRuntimeBinding,
    session: NativeVideoPlayerRuntimeSession,
) {
    val player = session.playbackPlayer
    DisposableEffect(session.castSession) {
        session.castSession.startObserving()
        onDispose { session.castSession.release() }
    }
    LaunchedEffect(binding.previousVideo?.id, binding.nextVideo?.id, player) {
        PlayerPipController.notifyPlayingChanged()
    }
    LaunchedEffect(player, binding.settings.playerSpeed) {
        player.setPlaybackSpeed(binding.settings.playerSpeed.value)
    }
    LaunchedEffect(player, binding.episodeResumeChoicePending) {
        if (binding.episodeResumeChoicePending) {
            session.selectionLoading.value = false
            session.playbackActions.pauseForSelection()
        }
    }
    LaunchedEffect(
        binding.playWhenReady,
        binding.currentVideo.id,
        binding.stream.playbackGeneration,
        binding.episodeResumeChoicePending,
    ) {
        if (binding.episodeResumeChoicePending || binding.selectionPositionMs != null) return@LaunchedEffect
        when (
            playerPlaybackIntentAction(
                requestedPlayWhenReady = binding.playWhenReady,
                playerPlayWhenReady = player.playWhenReady,
                playbackState = player.playbackState,
            )
        ) {
            PlayerPlaybackIntentAction.Play -> player.play()
            PlayerPlaybackIntentAction.Pause -> player.pause()
            PlayerPlaybackIntentAction.None -> Unit
        }
    }
    LaunchedEffect(session.displayModePlayer, binding.settings.matchDisplayModeToVideo) {
        session.displayModePlayer?.updateDisplayMatching()
    }
    NativePlayerLifecycle(createNativePlayerLifecycleBinding(binding, session))
}

internal enum class PlayerPlaybackIntentAction {
    Play,
    Pause,
    None,
}

internal fun playerPlaybackIntentAction(
    requestedPlayWhenReady: Boolean,
    playerPlayWhenReady: Boolean,
    playbackState: Int,
): PlayerPlaybackIntentAction {
    return when {
        requestedPlayWhenReady && playbackState != Player.STATE_ENDED && !playerPlayWhenReady ->
            PlayerPlaybackIntentAction.Play
        !requestedPlayWhenReady && playerPlayWhenReady ->
            PlayerPlaybackIntentAction.Pause
        else ->
            PlayerPlaybackIntentAction.None
    }
}

internal fun shouldWaitForNativePlaybackReady(playbackState: Int): Boolean {
    return playbackState != Player.STATE_READY &&
        playbackState != Player.STATE_ENDED &&
        playbackState != Player.STATE_IDLE
}

internal suspend fun Player.awaitNativePlaybackReadyOrTerminal() {
    if (!shouldWaitForNativePlaybackReady(playbackState)) return
    suspendCancellableCoroutine { continuation ->
        lateinit var listener: Player.Listener
        fun completeIfReady() {
            if (shouldWaitForNativePlaybackReady(playbackState)) return
            removeListener(listener)
            if (continuation.isActive) continuation.resume(Unit)
        }
        listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                completeIfReady()
            }
        }
        addListener(listener)
        continuation.removePlayerListenerOnCancellation(this@awaitNativePlaybackReadyOrTerminal, listener)
        completeIfReady()
    }
}

internal data class NativePlaybackLoadIdentity(
    val url: String,
    val mimeType: String?,
    val headers: Map<String, String>,
    val sessionDescriptor: me.yummydroid.app.data.PlaybackSessionDescriptor? = null,
    val playbackGeneration: Long = 0L,
)

internal fun ResolvedVideoStream.playbackLoadIdentity(): NativePlaybackLoadIdentity {
    return NativePlaybackLoadIdentity(
        url = url,
        mimeType = mimeType,
        headers = headers,
        sessionDescriptor = sessionDescriptor,
        playbackGeneration = playbackGeneration,
    )
}

internal data class NativePlaybackEventIdentity(
    val url: String,
    val playbackGeneration: Long,
)

internal fun ResolvedVideoStream.playbackEventIdentity(): NativePlaybackEventIdentity {
    return NativePlaybackEventIdentity(
        url = url,
        playbackGeneration = playbackGeneration,
    )
}

private fun createNativePlayerLifecycleBinding(
    binding: NativeVideoPlayerRuntimeBinding,
    session: NativeVideoPlayerRuntimeSession,
): NativePlayerLifecycleBinding {
    return NativePlayerLifecycleBinding(
        player = session.playbackPlayer,
        localPlayer = session.player,
        stream = binding.stream,
        videoId = binding.currentVideo.id,
        pipPlayerHandle = session.pipPlayerHandle,
        metadataDurationSeconds = binding.currentVideo.durationSeconds,
        startPositionMs = binding.startPositionMs,
        state = createNativePlayerEventState(session),
        canDelayNextEpisode = { binding.canDelayNextEpisode(session) },
        showNextEpisodeCountdown = binding.interactive && !binding.isInPictureInPicture,
        acceptsFailures = !binding.playbackSelectionResolving && binding.playbackError == null &&
            binding.selectionPositionMs == null,
        progress = session.progress,
        callbacks = createNativePlayerEventCallbacks(binding, session),
        receivedNetworkBytes = { session.reusablePlayer?.networkProgress?.receivedBytes ?: 0L },
    )
}

private fun NativeVideoPlayerRuntimeBinding.canDelayNextEpisode(session: NativeVideoPlayerRuntimeSession): Boolean {
    if (nextVideo == null || playbackSelectionResolving || episodeResumeChoicePending) return false
    if (session.selectionLoading.value || playbackError != null) return false
    return interactive || isInPictureInPicture
}

private fun createNativePlayerEventState(
    session: NativeVideoPlayerRuntimeSession,
): NativePlayerEventState {
    return NativePlayerEventState(
        settings = { session.currentSettings.value },
        qualityOptions = { session.latestQualityOptions.value },
        selectedQualityKey = { session.latestSelectedQualityKey.value },
        playbackPreferredQuality = { session.latestPlaybackPreferredQuality.value },
        streamSelectedQualityKey = { session.latestStreamSelectedQualityKey.value },
        fallbackSuppressedUntilMs = { session.fallbackSuppressedUntilMs.longValue },
        onFallbackSuppressedUntilChanged = { session.fallbackSuppressedUntilMs.longValue = it },
        onPlaybackReady = { session.selectionLoading.value = false },
        onTracksChanged = { tracks ->
            session.selectionLoading.value = false
            session.selection.onTracksChanged(tracks)
        },
        onSelectedSubtitleKeyChanged = session.selection.onSelectedSubtitleKeyChanged,
        onSelectedQualityKeyChanged = session.selection.onSelectedQualityKeyChanged,
    )
}

private fun createNativePlayerEventCallbacks(
    binding: NativeVideoPlayerRuntimeBinding,
    session: NativeVideoPlayerRuntimeSession,
): NativePlayerEventCallbacks {
    return NativePlayerEventCallbacks(
        onPlaybackStarted = { binding.onPlaybackStarted(binding.currentVideo) },
        onPlaybackEnded = { binding.onPlaybackEnded(binding.currentVideo) },
        onBufferingTimeout = { positionMs ->
            binding.onPlaybackFailed(
                binding.currentVideo,
                positionMs,
                PlaybackFailure(
                    kind = PlaybackFailureKind.BufferingTimeout,
                    playbackGeneration = binding.stream.playbackGeneration,
                    playWhenReady = session.playbackPlayer.playWhenReady,
                ),
            )
        },
        onAutoAdvance = {
            binding.nextVideo?.let { next ->
                binding.onPlayVideoAt(next, 0L)
            }
        },
        onPlaybackError = { positionMs, error ->
            binding.onPlaybackFailed(
                binding.currentVideo,
                positionMs,
                error.asPlaybackFailure().copy(
                    playbackGeneration = binding.stream.playbackGeneration,
                    playWhenReady = session.playbackPlayer.playWhenReady,
                ),
            )
        },
        onSeek = { positionMs -> binding.onPlaybackSeek(binding.currentVideo, positionMs) },
        onIntentChanged = { binding.onPlaybackIntentChanged(binding.currentVideo, it) },
        onCheckpoint = { positionMs, playWhenReady ->
            if (!session.castSession.isRemotePlayback.value && !session.castSession.connectionPending.value) {
                binding.onPlaybackCheckpoint(
                    PlaybackCheckpoint(binding.currentVideo, binding.stream.playbackGeneration, positionMs, playWhenReady),
                )
            }
        },
        onProgressSnapshot = { positionMs, durationMs ->
            session.currentProgressCallback.value(
                binding.currentVideo,
                positionMs,
                durationMs,
            )
        },
    )
}

// NativeVideoPlayerRuntimeSession
private class NativePlayerReplacementMemory {
    var localPlayer: Player? = null
    var playbackPlayer: Player? = null
    var identity: NativePlaybackLoadIdentity? = null
}

internal class NativeVideoPlayerRuntimeSession(
    val reusablePlayer: ReusableVideoPlayer?,
    val context: Context,
    val activity: Activity?,
    val player: Player,
    val displayModePlayer: DisplayModePlayer?,
    val playbackPlayer: Player,
    val castSession: PlayerCastSession,
    val playbackActions: NativePlayerPlaybackActions,
    val playerView: MutableState<PlayerView?>,
    val playerControlTexts: PlayerControlTexts,
    val selection: NativePlayerSelectionSnapshot,
    val pipPlayerHandle: PipPlayerHandle,
    val currentSettings: State<AppSettings>,
    val currentProgressCallback: State<(VideoVariant, Long, Long) -> Unit>,
    val currentProgressVideo: State<VideoVariant>,
    val latestQualityOptions: State<List<QualityOption>>,
    val latestSelectedQualityKey: State<String?>,
    val latestPlaybackPreferredQuality: State<PreferredQuality>,
    val latestStreamSelectedQualityKey: State<String?>,
    val fallbackSuppressedUntilMs: MutableLongState,
    val selectionLoading: MutableState<Boolean>,
    val progress: NativeProgressSnapshots = NativeProgressSnapshots(),
)

private data class NativePlayerControlSelection(
    val texts: PlayerControlTexts,
    val selection: NativePlayerSelectionSnapshot,
)

@Composable
internal fun rememberNativeVideoPlayerRuntimeSession(
    binding: NativeVideoPlayerRuntimeBinding,
): NativeVideoPlayerRuntimeSession {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val currentSettings = rememberUpdatedState(binding.settings)
    val currentProgressCallback = rememberUpdatedState(binding.onPlaybackProgress)
    val currentProgressVideo = rememberUpdatedState(binding.currentVideo)
    val fallbackSuppressedUntilMs = remember(binding.stream.url, binding.currentVideo.id) {
        mutableLongStateOf(SystemClock.elapsedRealtime() + PLAYBACK_SEEK_BUFFER_GRACE_MS)
    }
    val embedded = binding.stream.isYummyFrame
    val replacementMemory = remember(embedded) { NativePlayerReplacementMemory() }
    val reusablePlayer = if (embedded) null else rememberNativeRuntimePlayer(binding, context, replacementMemory)
    val displayModePlayer = reusablePlayer?.let { rememberDisplayModePlayer(it.player, activity, currentSettings) }
    val playerView = remember { mutableStateOf<PlayerView?>(null) }
    val controls: NativePlayerControlSelection
    val castSession = if (reusablePlayer != null && displayModePlayer != null) {
        controls = rememberNativeRuntimeControlSelection(binding, reusablePlayer.player, displayModePlayer)
        rememberMedia3PlaybackSession(
            binding, context, displayModePlayer, reusablePlayer, replacementMemory, fallbackSuppressedUntilMs,
        )
    } else {
        // Only a confirmed in-place selection keeps the load generation. Retries open a new frame.
        val load = binding.stream.playbackLoadIdentity()
        val host = remember(load) { if (load.playbackGeneration > 0) yummyAudioHost(load.url) else null }
        val identity = if (host != null) load.copy(url = host) else load
        val player = remember(binding.currentVideo.animeId, host ?: binding.currentVideo.id, identity) { YummyPlayer(binding) }
        val texts = rememberPlayerControlTexts()
        controls = NativePlayerControlSelection(texts, player.selection(binding, texts))
        remember(player) { PlayerCastSession.localOnly(player) }
    }
    val playbackPlayer = castSession.playbackPlayer
    val player = reusablePlayer?.player ?: playbackPlayer
    val selectionLoading = remember(playbackPlayer) { mutableStateOf(false) }
    val playbackActions = rememberNativePlayerPlaybackActions(
        playbackPlayer,
        beforeStart = {
            if (binding.playbackError == null) false else { binding.onRetry(); true }
        },
    ) { shouldPlay -> binding.onPlayerControlIntentChanged(binding.selectedVideo, shouldPlay) }
    val pipPlayerHandle = rememberNativePipPlayerHandle(
        context = context,
        player = playbackPlayer,
        playerView = { playerView.value },
        playbackActions = playbackActions,
        currentVideo = binding.currentVideo,
        previousVideo = binding.previousVideo,
        nextVideo = binding.nextVideo,
        onPlayVideoAt = binding.onPlayVideoAt,
    )
    return NativeVideoPlayerRuntimeSession(
        reusablePlayer = reusablePlayer,
        context = context,
        activity = activity,
        player = player,
        displayModePlayer = displayModePlayer,
        playbackPlayer = playbackPlayer,
        castSession = castSession,
        playbackActions = playbackActions,
        playerView = playerView,
        playerControlTexts = controls.texts,
        selection = controls.selection,
        pipPlayerHandle = pipPlayerHandle,
        currentSettings = currentSettings,
        currentProgressCallback = currentProgressCallback,
        currentProgressVideo = currentProgressVideo,
        progress = remember(playbackPlayer, binding.currentVideo.id, binding.stream.playbackEventIdentity()) {
            NativeProgressSnapshots()
        },
        latestQualityOptions = rememberUpdatedState(controls.selection.qualityOptions),
        latestSelectedQualityKey = rememberUpdatedState(controls.selection.selectedQualityKey),
        latestPlaybackPreferredQuality = rememberUpdatedState(binding.playbackPreferredQuality),
        latestStreamSelectedQualityKey = rememberUpdatedState(controls.selection.streamSelectedQualityKey),
        fallbackSuppressedUntilMs = fallbackSuppressedUntilMs,
        selectionLoading = selectionLoading,
    )
}

@Composable
private fun rememberMedia3PlaybackSession(
    binding: NativeVideoPlayerRuntimeBinding,
    context: Context,
    displayModePlayer: DisplayModePlayer,
    reusablePlayer: ReusableVideoPlayer,
    replacementMemory: NativePlayerReplacementMemory,
    fallbackSuppressedUntilMs: MutableLongState,
): PlayerCastSession {
    DisposeNativeRuntimeProviderSession(reusablePlayer)
    val replacementResume = rememberReplacementResume(reusablePlayer, replacementMemory, binding)
    val session = rememberNativeCastSession(
        binding, context, displayModePlayer, reusablePlayer, fallbackSuppressedUntilMs,
    )
    MaintainNativeRuntimeProviderSession(reusablePlayer, castIsRemotePlayback = session.isRemotePlayback.value)
    replacementMemory.playbackPlayer = session.playbackPlayer
    NativeRuntimePlaybackLoadingEffect(
        reusablePlayer, session.playbackPlayer, binding,
        rememberNativeRuntimeMediaMetadata(binding), replacementResume,
    )
    return session
}

@Composable
private fun rememberDisplayModePlayer(player: ExoPlayer, activity: Activity?, currentSettings: State<AppSettings>): DisplayModePlayer {
    val playerActionScope = rememberCoroutineScope()
    return remember(player, activity) {
        DisplayModePlayer(
            localPlayer = player,
            scope = playerActionScope,
            matchingEnabled = {
                currentSettings.value.matchDisplayModeToVideo && activity?.supportsDisplayModeMatching() == true
            },
            matchDisplay = { activity?.prepareVideoDisplayMode(it) },
        )
    }
}

@Composable
private fun rememberReplacementResume(
    reusablePlayer: ReusableVideoPlayer,
    replacementMemory: NativePlayerReplacementMemory,
    binding: NativeVideoPlayerRuntimeBinding,
): Pair<Long, Boolean>? {
    val player = reusablePlayer.player
    return remember(reusablePlayer, binding.stream.playbackLoadIdentity()) {
        val previous = replacementMemory.playbackPlayer
        val resume = previous?.takeIf {
            replacementMemory.localPlayer !== player && replacementMemory.identity == binding.stream.playbackLoadIdentity()
        }?.let { it.currentPosition.coerceAtLeast(0L) to it.playWhenReady }
        replacementMemory.localPlayer = player
        replacementMemory.identity = binding.stream.playbackLoadIdentity()
        resume
    }
}

private fun NativeVideoPlayerRuntimeBinding.requiresLocalPlayback(): Boolean =
    !stream.canPlayOnCast() || currentVideo.isPlaybackOnlySource || selectedVideo.isPlaybackOnlySource

@Composable
private fun rememberNativeCastSession(
    binding: NativeVideoPlayerRuntimeBinding,
    context: Context,
    displayModePlayer: DisplayModePlayer,
    reusablePlayer: ReusableVideoPlayer,
    fallbackSuppressedUntilMs: MutableLongState,
): PlayerCastSession {
    if (!LocalPlayerCastEnabled.current || binding.requiresLocalPlayback()) {
        return remember(displayModePlayer) { PlayerCastSession.localOnly(displayModePlayer) }
    }
    val castPayload = remember(
        binding.animeTitle,
        binding.currentVideo,
        binding.settings.skipOpeningsAndEndings,
        binding.settings.autoplayNextEpisode,
        binding.settings.seekSeconds,
        binding.previousVideo?.id,
        binding.nextVideo?.id,
    ) {
        createYummyCastPlaybackPayload(
            animeTitle = binding.animeTitle,
            currentVideo = binding.currentVideo,
            skipOpeningsAndEndings = binding.settings.skipOpeningsAndEndings,
            autoplayNextEpisode = binding.settings.autoplayNextEpisode,
            hasPreviousEpisode = binding.previousVideo != null,
            hasNextEpisode = binding.nextVideo != null,
            seekSeconds = binding.settings.seekSeconds,
        )
    }
    return rememberPlayerCastSession(
        context = context,
        localPlayer = displayModePlayer,
        payload = castPayload,
        beforeLocalTransfer = reusablePlayer::prepareLocalProviderSession,
        onLocalPlaybackRestored = { restoredAtMs ->
            fallbackSuppressedUntilMs.longValue = maxOf(
                fallbackSuppressedUntilMs.longValue,
                restoredAtMs + PLAYBACK_SEEK_BUFFER_GRACE_MS,
            )
        },
    )
}

@Composable
private fun DisposeNativeRuntimeProviderSession(reusablePlayer: ReusableVideoPlayer) {
    DisposableEffect(reusablePlayer) {
        onDispose { reusablePlayer.closeProviderSession() }
    }
}

@Composable
private fun MaintainNativeRuntimeProviderSession(
    reusablePlayer: ReusableVideoPlayer,
    castIsRemotePlayback: Boolean,
) {
    LaunchedEffect(reusablePlayer, castIsRemotePlayback) {
        if (castIsRemotePlayback) {
            // The receiver reads the media directly. A transfer back opens a fresh local lease.
            reusablePlayer.closeProviderSession()
        } else {
            while (true) {
                reusablePlayer.updateProviderState()
                delay(reusablePlayer.providerStateUpdateIntervalMs)
            }
        }
    }
}

@Composable
private fun NativeRuntimePlaybackLoadingEffect(
    reusablePlayer: ReusableVideoPlayer,
    playbackPlayer: Player,
    binding: NativeVideoPlayerRuntimeBinding,
    mediaMetadata: MediaMetadata,
    replacementResume: Pair<Long, Boolean>?,
) {
    val context = LocalContext.current
    LaunchedEffect(
        reusablePlayer,
        playbackPlayer,
        binding.stream.playbackLoadIdentity(),
        mediaMetadata,
        binding.currentVideo.id,
    ) {
        val shouldPlay = binding.shouldPlayOnLoad(replacementResume?.second)
        AppLog.d(
            "YummyDroidCast",
            "Loading media into active playback route: video=${binding.currentVideo.id}, play=$shouldPlay",
        )
        // Reset the previous episode's overrides before preparing a reused player.
        val autoHeight = playbackScreenHeightPx(context).takeIf {
            it > 0 && binding.playbackPreferredQuality == PreferredQuality.Auto
        }
        reusablePlayer.player.run {
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_VIDEO)
                .setMaxVideoSize(Int.MAX_VALUE, autoHeight ?: Int.MAX_VALUE)
                .build()
        }
        reusablePlayer.load(
            targetPlayer = playbackPlayer,
            stream = binding.stream,
            mediaMetadata = mediaMetadata,
            mediaId = "video:${binding.currentVideo.id}",
            startPositionMs = replacementResume?.first ?: binding.startPositionMs,
            playWhenReady = shouldPlay,
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun rememberNativeRuntimePlayer(
    binding: NativeVideoPlayerRuntimeBinding,
    context: Context,
    replacement: NativePlayerReplacementMemory,
): ReusableVideoPlayer {
    // Replacing the inactive decoder would also release its live Cast session.
    val previous = remember { mutableStateOf(binding.settings.decoderMode to binding.settings.playerBufferPreset) }
    val remote = replacement.playbackPlayer?.deviceInfo?.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
    val settings = if (remote) previous.value else binding.settings.decoderMode to binding.settings.playerBufferPreset
    SideEffect { previous.value = settings }
    val (decoderMode, bufferPreset) = settings
    val httpClient = remember { defaultVideoPlaybackClient() }
    val decorateOutput = LocalAudioOutputDecorator.current
    val renderersFactory = remember(context, decoderMode, decorateOutput) {
        YummyRenderersFactory(context, decoderMode, decorateOutput)
    }
    val reusablePlayer = remember(
        httpClient,
        renderersFactory,
        bufferPreset,
        // CastPlayer owns and releases its local player. Do not reuse it across route changes.
        LocalPlayerCastEnabled.current && !binding.requiresLocalPlayback(),
    ) {
        createVideoPlayer(
            context = context,
            stream = binding.stream,
            httpClient = httpClient,
            renderersFactory = renderersFactory,
            loadControl = bufferPreset.toLoadControl(context.mediaMemoryBudget().videoTargetBytes),
        )
    }
    return reusablePlayer
}

@Composable
private fun rememberNativeRuntimeMediaMetadata(
    binding: NativeVideoPlayerRuntimeBinding,
): MediaMetadata {
    return remember(binding.animeTitle, binding.currentVideo.id) {
        val subtitle = listOf(binding.currentVideo.dubbing, binding.currentVideo.episode)
            .map(String::trim)
            .filter(String::isNotBlank)
            .joinToString(" • ")
        MediaMetadata.Builder()
            .setMediaType(MediaMetadata.MEDIA_TYPE_TV_SHOW)
            .setTitle(binding.animeTitle)
            .setSubtitle(subtitle.takeIf(String::isNotBlank))
            .build()
    }
}

@Composable
private fun rememberNativeRuntimeControlSelection(
    binding: NativeVideoPlayerRuntimeBinding,
    player: ExoPlayer,
    mediaItemPlayer: Player,
): NativePlayerControlSelection {
    val texts = rememberPlayerControlTexts()
    val selection = rememberNativePlayerSelection(
        stream = binding.stream,
        currentVideo = binding.currentVideo,
        selectedVideo = binding.selectedVideo,
        player = player,
        mediaItemPlayer = mediaItemPlayer,
        playerControlTexts = texts,
        sourceSubtitleLabel = uiText(UiStringKey.HasSubtitles),
        playbackMetadataLoading = binding.playbackMetadataLoading,
        groups = binding.groups,
        selectedKey = binding.selectedKey,
        sourceOptions = binding.sourceOptions,
        playbackPreferredQuality = binding.playbackPreferredQuality,
        settings = binding.settings,
        offlineMode = binding.offlineMode,
    )
    return NativePlayerControlSelection(texts, selection)
}

// NativeVideoPlayerSelection
internal data class NativePlayerSelectionSnapshot(
    val tracks: Tracks,
    val playbackSourceOptions: List<SourceOption>,
    val subtitleOptions: List<SubtitleOption>,
    val subtitlesLoading: Boolean,
    val voiceOptions: List<PlayerVoiceSelectionOption>,
    val qualityOptions: List<QualityOption>,
    val selectedQualityKey: String?,
    val selectedSubtitleKey: String,
    val streamSelectedQualityKey: String?,
    val onTracksChanged: (Tracks) -> Unit,
    val onSelectedQualityKeyChanged: (String?) -> Unit,
    val onSelectedSubtitleKeyChanged: (String) -> Unit,
    val onControllerSelectedSubtitleKeyChanged: (String) -> Unit,
)

internal fun resolveInitialNativeQualityKey(
    selectedLocalQualityKey: String?,
    streamSelectedQualityKey: String?,
    qualityOptions: List<QualityOption>,
    playbackPreferredQuality: PreferredQuality,
): String? {
    return selectedLocalQualityKey
        ?: resolvePlaybackQualitySelection(
            resolvedSourceKey = streamSelectedQualityKey,
            qualityOptions = qualityOptions,
            trackOptions = emptyList(),
            playbackPreferredQuality = playbackPreferredQuality,
            actualQualityKey = null,
        )
}

@Composable
internal fun rememberNativePlayerSelection(
    stream: ResolvedVideoStream,
    currentVideo: VideoVariant,
    player: ExoPlayer,
    playerControlTexts: PlayerControlTexts,
    sourceSubtitleLabel: String,
    playbackMetadataLoading: Boolean,
    groups: Map<String, List<VideoVariant>>,
    selectedKey: String?,
    sourceOptions: List<SourceOption>,
    playbackPreferredQuality: PreferredQuality,
    settings: AppSettings,
    offlineMode: Boolean,
    mediaItemPlayer: Player = player,
    selectedVideo: VideoVariant = currentVideo,
): NativePlayerSelectionSnapshot {
    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    var tracksOptionsIdentity by remember(player) {
        mutableIntStateOf(player.currentTracks.playerOptionsIdentity())
    }
    val subtitles = rememberNativePlayerSubtitlePresentation(
        stream = stream,
        currentVideo = currentVideo,
        player = player,
        mediaItemPlayer = mediaItemPlayer,
        playerControlTexts = playerControlTexts,
        sourceSubtitleLabel = sourceSubtitleLabel,
        playbackMetadataLoading = playbackMetadataLoading,
        sourceOptions = sourceOptions,
        tracks = tracks,
    )
    val quality = rememberNativePlayerQualitySelection(
        stream = stream,
        currentVideo = currentVideo,
        player = player,
        playerControlTexts = playerControlTexts,
        groups = groups,
        selectedKey = selectedKey,
        playbackPreferredQuality = playbackPreferredQuality,
        offlineMode = offlineMode,
        tracks = tracks,
    )
    val subtitleSelection = rememberNativePlayerSubtitleSelection(
        currentVideo = currentVideo,
        streamUrl = stream.url,
        player = player,
        subtitleOptions = subtitles.options,
    )
    val voiceOptions = remember(groups, selectedVideo, playerControlTexts) {
        playerVoiceSelectionOptions(
            groups = groups,
            currentVideo = selectedVideo,
            texts = playerControlTexts,
        )
    }
    return NativePlayerSelectionSnapshot(
        tracks = tracks,
        playbackSourceOptions = subtitles.playbackSourceOptions,
        subtitleOptions = subtitles.options,
        subtitlesLoading = subtitles.loading,
        voiceOptions = voiceOptions,
        qualityOptions = quality.options,
        selectedQualityKey = quality.selectedKey,
        selectedSubtitleKey = subtitleSelection.selectedKey,
        streamSelectedQualityKey = quality.streamSelectedKey,
        onTracksChanged = { nextTracks ->
            val nextOptionsIdentity = nextTracks.playerOptionsIdentity()
            if (shouldUpdateNativeTracksState(tracksOptionsIdentity, nextOptionsIdentity)) {
                tracksOptionsIdentity = nextOptionsIdentity
                tracks = nextTracks
            }
        },
        onSelectedQualityKeyChanged = quality.onSelectedKeyChanged,
        onSelectedSubtitleKeyChanged = subtitleSelection.onSelectedKeyChanged,
        onControllerSelectedSubtitleKeyChanged = subtitleSelection.onControllerSelectedKeyChanged,
    )
}

internal fun shouldUpdateNativeTracksState(
    currentOptionsIdentity: Int,
    nextOptionsIdentity: Int,
): Boolean = currentOptionsIdentity != nextOptionsIdentity

// NativeVideoPlayerSession
internal class NativePlayerPlaybackActions(
    private val player: Player,
    private val uiControls: AppNavigationController,
    private val onControlIntent: (Boolean) -> Unit = {},
    private val beforeStart: () -> Boolean = { false },
) {
    fun pause() {
        onControlIntent(false)
        pauseForSelection()
    }

    fun pauseForSelection() {
        uiControls.cancel(this, UiControlOperation.PlaybackLatest)
        player.pause()
    }

    fun requestStart() {
        onControlIntent(true)
        if (beforeStart()) return
        uiControls.cancel(this, UiControlOperation.PlaybackLatest)
        // Replay remains available after dismissing the next-title suggestion.
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekToDefaultPosition()
            player.play()
        } else if (player.playbackState != Player.STATE_IDLE && !player.playWhenReady) player.play()
    }
}

@Composable
internal fun rememberNativePlayerPlaybackActions(
    player: Player,
    beforeStart: () -> Boolean = { false },
    onControlIntent: (Boolean) -> Unit = {},
): NativePlayerPlaybackActions {
    val uiControls = LocalAppNavigationController.current
    val latestIntent = rememberUpdatedState(onControlIntent)
    val latestStart = rememberUpdatedState(beforeStart)
    return remember(player, uiControls) {
        NativePlayerPlaybackActions(player, uiControls, { latestIntent.value(it) }, { latestStart.value() })
    }
}

@Composable
internal fun rememberNativePipPlayerHandle(
    context: Context,
    player: Player,
    playerView: () -> PlayerView?,
    playbackActions: NativePlayerPlaybackActions,
    currentVideo: VideoVariant,
    previousVideo: VideoVariant?,
    nextVideo: VideoVariant?,
    onPlayVideoAt: (VideoVariant, Long) -> Unit,
): PipPlayerHandle {
    val navigation = LocalAppNavigationController.current
    val latestCurrentVideo = rememberUpdatedState(currentVideo)
    val latestPreviousVideo = rememberUpdatedState(previousVideo)
    val latestNextVideo = rememberUpdatedState(nextVideo)
    val latestPlayVideoAt = rememberUpdatedState(onPlayVideoAt)
    return remember(player, navigation) {
        object : PipPlayerHandle {
            override val isRemotePlayback: Boolean
                get() = player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE

            override val isPlaying: Boolean
                get() = player.isPlaying

            override val showPause: Boolean
                get() = player.hasActivePlaybackIntent()

            override val canPlayPreviousEpisode: Boolean
                get() = latestPreviousVideo.value != null

            override val canPlayNextEpisode: Boolean
                get() = latestNextVideo.value != null

            override fun play() = playbackActions.requestStart()

            override fun pause() = playbackActions.pause()

            override fun playPreviousEpisode() {
                latestPreviousVideo.value?.let { previous ->
                    playbackActions.pause()
                    latestPlayVideoAt.value(previous, 0L)
                }
            }

            override fun playNextEpisode() {
                latestNextVideo.value?.let { next ->
                    playbackActions.pause()
                    latestPlayVideoAt.value(next, 0L)
                }
            }

            override fun setPictureInPictureMode(enabled: Boolean) {
                playerView()?.applyPictureInPictureControllerMode(enabled)
            }

            override fun hideAppControls() {
                navigation.playerInputController?.hideVisibleControls()
            }
        }
    }
}

// NativeVideoPlayerSubtitleSelection
internal data class NativePlayerSubtitlePresentation(
    val options: List<SubtitleOption>,
    val playbackSourceOptions: List<SourceOption>,
    val loading: Boolean,
)

internal data class NativePlayerSubtitleSelection(
    val selectedKey: String,
    val onSelectedKeyChanged: (String) -> Unit,
    val onControllerSelectedKeyChanged: (String) -> Unit,
)

private data class MaterializedStreamSubtitles(
    val tracks: List<me.yummydroid.app.data.ResolvedSubtitleTrack>,
    val hasPendingCandidates: Boolean,
)

internal data class NativePlayerSubtitleAvailability(
    val currentSourceHasUsableSubtitles: Boolean,
    val subtitlesLoading: Boolean,
)

internal fun nativePlayerSubtitleAvailability(
    subtitleOptionCount: Int,
    playbackMetadataLoading: Boolean,
    hasPendingSubtitleCandidates: Boolean,
): NativePlayerSubtitleAvailability {
    val hasUsableOptions = subtitleOptionCount > 0
    return NativePlayerSubtitleAvailability(
        currentSourceHasUsableSubtitles = hasUsableOptions,
        subtitlesLoading = playbackMetadataLoading && hasPendingSubtitleCandidates && !hasUsableOptions,
    )
}

@Composable
internal fun rememberNativePlayerSubtitlePresentation(
    stream: ResolvedVideoStream,
    currentVideo: VideoVariant,
    player: ExoPlayer,
    playerControlTexts: PlayerControlTexts,
    sourceSubtitleLabel: String,
    playbackMetadataLoading: Boolean,
    sourceOptions: List<SourceOption>,
    tracks: Tracks,
    mediaItemPlayer: Player = player,
): NativePlayerSubtitlePresentation {
    val materialized = rememberMaterializedStreamSubtitles(stream, mediaItemPlayer)
    val resolvedSubtitles = remember(stream.subtitles, stream.embeddedSubtitles) {
        (
            stream.subtitles.mapIndexedNotNull { index, subtitle ->
                subtitle.toSubtitleDisplayReference(index)
            } +
                stream.embeddedSubtitles.mapIndexedNotNull { index, subtitle ->
                    subtitle.toSubtitleDisplayReference(stream.subtitles.size + index)
                }
            ).distinctBy { subtitle ->
                listOf(
                    subtitle.media3Id,
                    subtitle.sourceIndex?.toString().orEmpty(),
                    subtitle.label,
                ).joinToString(":")
            }
    }
    val subtitleOptions = remember(tracks, playerControlTexts, resolvedSubtitles) {
        tracks.subtitleOptions(playerControlTexts, resolvedSubtitles)
    }
    val availability = remember(subtitleOptions.size, playbackMetadataLoading, materialized.hasPendingCandidates) {
        nativePlayerSubtitleAvailability(
            subtitleOptionCount = subtitleOptions.size,
            playbackMetadataLoading = playbackMetadataLoading,
            hasPendingSubtitleCandidates = materialized.hasPendingCandidates,
        )
    }
    val playbackSourceOptions = remember(
        sourceOptions,
        currentVideo,
        availability.currentSourceHasUsableSubtitles,
        sourceSubtitleLabel,
    ) {
        sourceOptions.withCurrentSubtitleMarker(
            currentVideo = currentVideo,
            hasSubtitles = availability.currentSourceHasUsableSubtitles,
            sourceSubtitleLabel = sourceSubtitleLabel,
        )
    }
    return NativePlayerSubtitlePresentation(
        options = subtitleOptions,
        playbackSourceOptions = playbackSourceOptions,
        loading = availability.subtitlesLoading,
    )
}

@Composable
private fun rememberMaterializedStreamSubtitles(
    stream: ResolvedVideoStream,
    player: Player,
): MaterializedStreamSubtitles {
    val materializedSubtitles = remember(stream.subtitles) {
        stream.subtitles.filter { subtitle -> subtitle.isPreparedSubtitleTrack() }
    }
    val pendingSubtitleCandidates = remember(stream.subtitles) {
        stream.subtitles.any { subtitle -> !subtitle.isPreparedSubtitleTrack() }
    }
    val streamSubtitleSignature = remember(stream.url, materializedSubtitles) {
        materializedSubtitles.joinToString("|") { subtitle ->
            listOf(
                subtitle.uri,
                subtitle.label,
                subtitle.language.orEmpty(),
                subtitle.mimeType.orEmpty(),
            ).joinToString(":")
        }
    }
    var appliedSubtitleSignature by remember(player) { mutableStateOf(streamSubtitleSignature) }
    LaunchedEffect(player, stream.url, streamSubtitleSignature) {
        if (appliedSubtitleSignature == streamSubtitleSignature) return@LaunchedEffect
        if (
            player.updateResolvedSubtitleMediaItemWhenReady(
                stream.toMediaItem(player.currentMediaItem?.mediaMetadata ?: MediaMetadata.EMPTY),
            )
        ) {
            appliedSubtitleSignature = streamSubtitleSignature
        } else {
            AppLog.w("YummyDroidPlayer", "Skipped subtitle media item update because the current video changed")
        }
    }
    return MaterializedStreamSubtitles(materializedSubtitles, pendingSubtitleCandidates)
}

@Composable
internal fun rememberNativePlayerSubtitleSelection(
    currentVideo: VideoVariant,
    streamUrl: String,
    player: ExoPlayer,
    subtitleOptions: List<SubtitleOption>,
): NativePlayerSubtitleSelection {
    // Media3 can report no tracks, then a different default, while changing sources.
    // Keep that observation separate from the user's choice for this video.
    val reported = remember(currentVideo.animeId, currentVideo.matchingEpisodeKey, currentVideo.id, player, streamUrl) {
        mutableStateOf(SUBTITLE_OFF_KEY)
    }
    val currentReport by rememberUpdatedState(reported)
    val currentOptions by rememberUpdatedState(subtitleOptions)
    val reportedKey = reported.value
    var requested by rememberSubtitleEpisode(currentVideo) {
        mutableStateOf<SubtitleChoice?>(null)
    }
    val preference = requested
    val option = if (preference == null) {
        subtitleOptions.firstOrNull { it.matchesSelectedSubtitleKey(reportedKey) }
            ?: subtitleOptions.defaultSubtitleOption()
    } else {
        resolveSubtitleTrack(preference, subtitleOptions) { it.trackIdentity() }
    }
    val selectedKey = option?.subtitleOptionIdentity() ?: SUBTITLE_OFF_KEY
    LaunchedEffect(reported, option, reportedKey, preference) {
        player.applySubtitleSelection(option, reportedKey, preference)
    }
    return NativePlayerSubtitleSelection(
        selectedKey = selectedKey,
        onSelectedKeyChanged = { reported.value = it },
        onControllerSelectedKeyChanged = select@{ key ->
            if (reported !== currentReport) return@select
            requested = if (key == SUBTITLE_OFF_KEY) SubtitleChoice.Off else {
                currentOptions.firstOrNull { it.matchesSelectedSubtitleKey(key) }?.trackIdentity() ?: return@select
            }
        },
    )
}

private fun Player.applySubtitleSelection(option: SubtitleOption?, reportedKey: String, preference: SubtitleChoice?) {
    // Explicit choices must be applied even if Media3 reports a matching default.
    if (preference == null) {
        val alreadySelected = option?.matchesSelectedSubtitleKey(reportedKey) ?: (reportedKey == SUBTITLE_OFF_KEY)
        if (alreadySelected) return
    }
    if (option == null) disableSubtitles() else selectSubtitle(option)
}

private fun SubtitleOption.trackIdentity() = SubtitleTrackIdentity(
    subtitleOptionIdentity(), language, label, external = key.contains("external-subtitle:"),
)

internal fun shouldRestoreControllerAfterPictureInPicture(
    previous: Boolean?,
    current: Boolean,
): Boolean = previous == true && !current

/** Content-only mask: controller, popups, and focus stay outside the media preparation layer. */
internal fun PlayerView.setVideoPreparationMaskVisible(visible: Boolean) {
    val content = findViewById<android.view.ViewGroup>(Media3R.id.exo_content_frame) ?: return
    var mask = content.findViewById<View>(R.id.yummy_player_video_preparation_mask)
    if (mask == null && visible) {
        mask = View(context).apply {
            id = R.id.yummy_player_video_preparation_mask
            setBackgroundColor(Color.BLACK)
            isClickable = false
            isFocusable = false
        }
        content.addView(mask, android.view.ViewGroup.LayoutParams(-1, -1))
    }
    mask?.visibility = if (visible) View.VISIBLE else View.GONE
}
