package me.yummydroid.app.ui

import androidx.compose.runtime.SideEffect

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import me.yummydroid.app.mediaMemoryBudget
import me.yummydroid.app.data.withOfflineFile
import me.yummydroid.app.data.withoutLocalPlayback
import me.yummydroid.app.data.qualityHeight

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.DeviceInfo
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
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
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.PlayerPipController
import me.yummydroid.app.R
import me.yummydroid.app.createYummyCastPlaybackPayload
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.defaultVideoPlaybackClient
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.localizedString
import me.yummydroid.app.sourceSelectionKey

internal data class SubtitleRecovery(val failed: Boolean, val retry: () -> Unit)
internal val LocalSubtitleRecovery = staticCompositionLocalOf { SubtitleRecovery(false) {} }

// NativeVideoPlayerControllerBinding
internal fun createNativeVideoPlayerControllerBinding(
    binding: NativeVideoPlayerRuntimeBinding,
    session: NativeVideoPlayerRuntimeSession,
    latestBinding: () -> NativeVideoPlayerRuntimeBinding = { binding },
    latestSession: () -> NativeVideoPlayerRuntimeSession = { session },
    retrySubtitles: (() -> Unit)? = null,
): PlayerControllerBinding {
    val selection = session.selection
    return PlayerControllerBinding(
        player = session.player,
        playbackPlayer = session.playbackPlayer,
        castSession = session.castSession,
        isRemotePlayback = session.castSession.isRemotePlayback.value,
        stream = binding.stream,
        animeTitle = binding.animeTitle,
        currentVideo = binding.currentVideo,
        selectedVideo = binding.selectedVideo,
        selectionPending = binding.selectionPositionMs != null,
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
        onToggleSubscription = { latestBinding().onToggleSubscription() },
        qualityOptions = selection.qualityOptions,
        selectedQualityKey = selection.selectedQualityKey,
        onSelectedQualityKeyChange = { key -> latestSession().selection.onSelectedQualityKeyChanged(key) },
        retrySubtitles = retrySubtitles,
        subtitleOptions = selection.subtitleOptions,
        subtitlesLoading = selection.subtitlesLoading,
        selectedSubtitleKey = selection.selectedSubtitleKey,
        onSelectedSubtitleKeyChange = { key ->
            latestSession().selection.onControllerSelectedSubtitleKeyChanged(key)
        },
        onSelectLocalQuality = createLocalQualitySelectionHandler(latestBinding, latestSession),
        onSelectPreferredQuality = createPreferredQualitySelectionHandler(latestBinding, latestSession),
        onSelectGroup = createGroupSelectionHandler(latestBinding, latestSession),
        onSelectSource = createSourceSelectionHandler(latestBinding, latestSession),
        onPlayVideoAt = { video, positionMs -> latestBinding().onPlayVideoAt(video, positionMs) },
        canUsePictureInPicture = binding.canUsePictureInPicture,
        onEnterPictureInPicture = { latestBinding().onEnterPictureInPicture() },
        settings = binding.settings,
        skipControlsTimelineReady = session.skipControlsTimelineReady.value,
        texts = session.playerControlTexts,
        onSettingsChange = { settings -> latestBinding().onSettingsChange(settings) },
        onBack = { latestBinding().onBack() },
        onRequestPlay = { latestSession().playbackActions.requestStart() },
        onPausePlayback = { latestSession().playbackActions.pause() },
        onPauseForSelection = { latestSession().playbackActions.pauseForSelection() },
        onPlayerControlSeek = { positionMs ->
            val current = latestBinding()
            current.onPlayerControlSeek(current.selectedVideo, positionMs)
        },
        onPlaybackSelectionStarted = { latestSession().selectionLoading.value = true },
        onRememberPlayerControlFocus = { controlId -> latestBinding().onRememberPlayerControlFocus(controlId) },
    )
}

private fun NativeVideoPlayerRuntimeBinding.isLocalPlayback(): Boolean =
    stream.url.startsWith("file:", ignoreCase = true) ||
        stream.url.startsWith("content:", ignoreCase = true) ||
        currentVideo.localPlaybackUrl.isNotBlank()

private data class NativePlayerControllerIdentity(
    val player: ExoPlayer,
    val playbackPlayer: Player,
    val castSession: PlayerCastSession,
    val isRemotePlayback: Boolean,
    val stream: ResolvedVideoStream,
    val animeTitle: String,
    val currentVideo: VideoVariant,
    val selectedVideo: VideoVariant,
    val selectionPending: Boolean,
    val groups: Map<String, List<VideoVariant>>,
    val voiceOptions: List<PlayerVoiceSelectionOption>,
    val selectedKey: String?,
    val sourceOptions: List<SourceOption>,
    val selectedSourceKey: String?,
    val previousVideo: VideoVariant?,
    val nextVideo: VideoVariant?,
    val allowSubscription: Boolean,
    val subscriptionActive: Boolean,
    val qualityOptions: List<QualityOption>,
    val selectedQualityKey: String?,
    val subtitleOptions: List<SubtitleOption>,
    val subtitlesLoading: Boolean,
    val selectedSubtitleKey: String,
    val canUsePictureInPicture: Boolean,
    val settings: AppSettings,
    val skipControlsTimelineReady: Boolean,
    val texts: PlayerControlTexts,
)

@Composable
private fun rememberNativeVideoPlayerControllerBinding(
    binding: NativeVideoPlayerRuntimeBinding,
    session: NativeVideoPlayerRuntimeSession,
): PlayerControllerBinding {
    val latestBinding = rememberUpdatedState(binding)
    val latestSession = rememberUpdatedState(session)
    val selection = session.selection
    val identity = NativePlayerControllerIdentity(
        player = session.player,
        playbackPlayer = session.playbackPlayer,
        castSession = session.castSession,
        isRemotePlayback = session.castSession.isRemotePlayback.value,
        stream = binding.stream,
        animeTitle = binding.animeTitle,
        currentVideo = binding.currentVideo,
        selectedVideo = binding.selectedVideo,
        selectionPending = binding.selectionPositionMs != null,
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
        skipControlsTimelineReady = session.skipControlsTimelineReady.value,
        texts = session.playerControlTexts,
    )
    val metadata = LocalSubtitleRecovery.current
    val deferred = rememberDeferredSubtitleRetry(binding.stream, session.playbackPlayer)
    val retry = when {
        deferred != null -> deferred
        selection.subtitleOptions.isNotEmpty() || binding.playbackMetadataLoading -> null
        metadata.failed || binding.stream.subtitleValidationFailed -> metadata.retry
        else -> null
    }
    return remember(identity, retry) {
        createNativeVideoPlayerControllerBinding(
            binding = binding,
            session = session,
            latestBinding = { latestBinding.value },
            latestSession = { latestSession.value },
            retrySubtitles = retry,
        )
    }
}

@Composable
private fun rememberDeferredSubtitleRetry(stream: ResolvedVideoStream, player: Player): (() -> Unit)? {
    val deferred = remember(stream.subtitles) { stream.subtitles.mapNotNull { it.deferredLoad }.distinct() }
    // Read every status even when several tracks fail together.
    val failed = deferred.filter { it.failed.collectAsState().value }
    val scope = rememberCoroutineScope()
    if (failed.isEmpty()) return null
    var retrying by remember { mutableStateOf(false) }
    return remember(player, stream, failed) {
        {
            if (!retrying) {
                retrying = true
                scope.launch {
                    try {
                        val tracks = withContext(Dispatchers.IO) {
                            stream.subtitles.map { track ->
                                val loader = track.deferredLoad
                                val uri = if (loader != null && loader in failed) loader.resolve(retryFailed = true) else null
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

private fun createLocalQualitySelectionHandler(
    latestBinding: () -> NativeVideoPlayerRuntimeBinding,
    latestSession: () -> NativeVideoPlayerRuntimeSession,
): (OfflineVideoFile) -> Unit = { localFile ->
    val binding = latestBinding()
    val session = latestSession()
    val positionMs = binding.selectionPositionMs ?: session.playbackPlayer.currentPosition.coerceAtLeast(0L)
    binding.onKeepControlsVisibleAfterReadyRequested()
    session.playbackActions.pauseForSelection()
    val matchingFile = binding.selectedVideo.offlineFiles.firstOrNull { it.playbackUrl == localFile.playbackUrl }
    val video = if (matchingFile != null) binding.selectedVideo.withOfflineFile(matchingFile)
        else binding.selectedVideo.withoutLocalPlayback()
    val preferredQuality = PreferredQuality.fromHeight(localFile.qualityHeight())
    if (preferredQuality == null) {
        binding.onPlayVideoAt(video, positionMs)
    } else {
        binding.onPlayVideoAtQuality(video, positionMs, preferredQuality)
    }
}

private fun createPreferredQualitySelectionHandler(
    latestBinding: () -> NativeVideoPlayerRuntimeBinding,
    latestSession: () -> NativeVideoPlayerRuntimeSession,
): (PreferredQuality) -> Unit = { preferredQuality ->
    val binding = latestBinding()
    val session = latestSession()
    val positionMs = binding.selectionPositionMs ?: session.playbackPlayer.currentPosition.coerceAtLeast(0L)
    binding.onKeepControlsVisibleAfterReadyRequested()
    session.playbackActions.pauseForSelection()
    binding.onPlayVideoAtQuality(
        binding.selectedVideo.withoutLocalPlayback(),
        positionMs,
        preferredQuality,
    )
}

private fun createGroupSelectionHandler(
    latestBinding: () -> NativeVideoPlayerRuntimeBinding,
    latestSession: () -> NativeVideoPlayerRuntimeSession,
): (String, VideoVariant?, Long) -> Unit = { groupKey, replacement, positionMs ->
    val binding = latestBinding()
    val session = latestSession()
    if (replacement != null) {
        session.selectionLoading.value = true
        binding.onKeepControlsVisibleAfterReadyRequested()
    }
    binding.onSelectGroup(groupKey, replacement, binding.selectionPositionMs ?: positionMs)
}

private fun createSourceSelectionHandler(
    latestBinding: () -> NativeVideoPlayerRuntimeBinding,
    latestSession: () -> NativeVideoPlayerRuntimeSession,
): (VideoVariant, Long) -> Unit = { source, positionMs ->
    val binding = latestBinding()
    val session = latestSession()
    if (source.sourceSelectionKey != binding.currentVideo.sourceSelectionKey) {
        session.selectionLoading.value = true
        binding.onKeepControlsVisibleAfterReadyRequested()
    }
    binding.onSelectSource(source, binding.selectionPositionMs ?: positionMs)
}

// NativeVideoPlayerFacade
@OptIn(UnstableApi::class)
@Composable
internal fun NativeVideoPlayer(
    stream: ResolvedVideoStream,
    animeTitle: String,
    currentVideo: VideoVariant,
    interactive: Boolean,
    settings: AppSettings,
    startPositionMs: Long,
    playbackPreferredQuality: PreferredQuality,
    playbackMetadataLoading: Boolean,
    playbackSelectionResolving: Boolean,
    playWhenReady: Boolean,
    groups: Map<String, List<VideoVariant>>,
    selectedKey: String?,
    sourceOptions: List<SourceOption>,
    selectedSourceKey: String?,
    previousVideo: VideoVariant?,
    nextVideo: VideoVariant?,
    allowSubscription: Boolean,
    subscriptionActive: Boolean,
    onToggleSubscription: () -> Unit,
    onSelectGroup: (String, VideoVariant?, Long) -> Unit,
    onSelectSource: (VideoVariant, Long) -> Unit,
    onPlayVideoAt: (VideoVariant, Long) -> Unit,
    onPlayVideoAtQuality: (VideoVariant, Long, PreferredQuality) -> Unit,
    onPlaybackFailed: (VideoVariant, Long, PlaybackFailure) -> Unit,
    onPlaybackStarted: (VideoVariant) -> Unit,
    onPlaybackEnded: (VideoVariant) -> Unit,
    onPlaybackProgress: (VideoVariant, Long, Long) -> Unit,
    modifier: Modifier = Modifier,
    onPlaybackSeek: (VideoVariant, Long) -> Unit = { _, _ -> },
    onPlaybackIntentChanged: (VideoVariant, Boolean) -> Unit = { _, _ -> },
    canUsePictureInPicture: Boolean,
    isInPictureInPicture: Boolean,
    onEnterPictureInPicture: () -> Unit,
    onSettingsChange: (AppSettings) -> Unit,
    onBack: () -> Unit,
    offlineMode: Boolean,
    playerControlFocusToRestoreId: Int? = null,
    keepControlsVisibleAfterReady: Boolean = false,
    onRememberPlayerControlFocus: (Int) -> Unit = {},
    onPlayerControlFocusRestored: () -> Unit = {},
    onKeepControlsVisibleAfterReadyRequested: () -> Unit = {},
    onControlsKeptVisibleAfterReady: () -> Unit = {},
    selectedVideo: VideoVariant = currentVideo,
    selectionPositionMs: Long? = null,
    episodeResumeChoicePending: Boolean = false,
    playbackError: String? = null,
    onRetry: () -> Unit = {},
    onPlayerControlIntentChanged: (VideoVariant, Boolean) -> Unit = { _, _ -> },
    onPlayerControlSeek: (VideoVariant, Long) -> Unit = { _, _ -> },
) {
    NativeVideoPlayerRuntime(
        NativeVideoPlayerRuntimeBinding(
            stream = stream,
            animeTitle = animeTitle,
            currentVideo = currentVideo,
            selectedVideo = selectedVideo,
            selectionPositionMs = selectionPositionMs,
            episodeResumeChoicePending = episodeResumeChoicePending,
            playbackError = playbackError,
            onRetry = onRetry,
            onPlayerControlIntentChanged = onPlayerControlIntentChanged,
            onPlayerControlSeek = onPlayerControlSeek,
            interactive = interactive,
            settings = settings,
            startPositionMs = startPositionMs,
            playbackPreferredQuality = playbackPreferredQuality,
            playbackMetadataLoading = playbackMetadataLoading,
            playbackSelectionResolving = playbackSelectionResolving,
            playWhenReady = playWhenReady,
            groups = groups,
            selectedKey = selectedKey,
            sourceOptions = sourceOptions,
            selectedSourceKey = selectedSourceKey,
            previousVideo = previousVideo,
            nextVideo = nextVideo,
            allowSubscription = allowSubscription,
            subscriptionActive = subscriptionActive,
            onToggleSubscription = onToggleSubscription,
            onSelectGroup = onSelectGroup,
            onSelectSource = onSelectSource,
            onPlayVideoAt = onPlayVideoAt,
            onPlayVideoAtQuality = onPlayVideoAtQuality,
            onPlaybackFailed = onPlaybackFailed,
            onPlaybackStarted = onPlaybackStarted,
            onPlaybackEnded = onPlaybackEnded,
            onPlaybackProgress = onPlaybackProgress,
            onPlaybackSeek = onPlaybackSeek,
            onPlaybackIntentChanged = onPlaybackIntentChanged,
            canUsePictureInPicture = canUsePictureInPicture,
            isInPictureInPicture = isInPictureInPicture,
            onEnterPictureInPicture = onEnterPictureInPicture,
            onSettingsChange = onSettingsChange,
            onBack = onBack,
            offlineMode = offlineMode,
            modifier = modifier,
            playerControlFocusToRestoreId = playerControlFocusToRestoreId,
            keepControlsVisibleAfterReady = keepControlsVisibleAfterReady,
            onRememberPlayerControlFocus = onRememberPlayerControlFocus,
            onPlayerControlFocusRestored = onPlayerControlFocusRestored,
            onKeepControlsVisibleAfterReadyRequested = onKeepControlsVisibleAfterReadyRequested,
            onControlsKeptVisibleAfterReady = onControlsKeptVisibleAfterReady,
        ),
    )
}

// NativeVideoPlayerLifecycle
internal data class PlaybackQualitySelection(
    val key: String?,
    val shouldUpdateDisplayMode: Boolean,
)

internal fun resolvePlaybackQualitySelection(
    resolvedSourceKey: String?,
    selectedQualityKey: String? = null,
    qualityOptions: List<QualityOption>,
    trackOptions: List<QualityOption>,
    playbackPreferredQuality: PreferredQuality,
    actualQualityKey: String?,
): PlaybackQualitySelection {
    // In Auto this key is an observation, not a request to keep that height.
    val retainSelectedQuality = shouldRetainSelectedPlaybackQuality(
        playbackPreferredQuality,
        selectedQualityKey,
    )
    if (retainSelectedQuality && selectedQualityKey != null && qualityOptions.any { it.matchesSelectedQualityKey(selectedQualityKey) }) {
        return PlaybackQualitySelection(selectedQualityKey, shouldUpdateDisplayMode = false)
    }
    val resolvedSourceQualityKey = resolvedSourceKey?.takeIf {
        shouldUseResolvedSourcePlaybackQuality(playbackPreferredQuality, actualQualityKey)
    }
    if (resolvedSourceQualityKey != null &&
        qualityOptions.any { it.matchesSelectedQualityKey(resolvedSourceQualityKey) }
    ) {
        return PlaybackQualitySelection(resolvedSourceQualityKey, shouldUpdateDisplayMode = false)
    }
    val explicitPreferredQuality = playbackPreferredQuality.takeUnless { it == PreferredQuality.Auto }
    explicitPreferredQuality
        ?.let(qualityOptions::preferredOption)
        ?.let { preferredOption ->
            return PlaybackQualitySelection(preferredOption.qualityOptionIdentity(), shouldUpdateDisplayMode = false)
        }
    val selectedKey = trackOptions
        .firstOrNull { it.matchesSelectedQualityKey(actualQualityKey) }
        ?.qualityOptionIdentity()
        ?: actualQualityKey?.qualityIdentityFromLabel()
        ?: actualQualityKey
    return PlaybackQualitySelection(selectedKey, shouldUpdateDisplayMode = true)
}

private fun shouldRetainSelectedPlaybackQuality(
    playbackPreferredQuality: PreferredQuality,
    selectedQualityKey: String?,
): Boolean = playbackPreferredQuality != PreferredQuality.Auto || selectedQualityKey?.startsWith("local:") == true

private fun shouldUseResolvedSourcePlaybackQuality(
    playbackPreferredQuality: PreferredQuality,
    actualQualityKey: String?,
): Boolean = playbackPreferredQuality != PreferredQuality.Auto || actualQualityKey == null

internal fun shouldAutoAdvanceEpisode(
    playbackState: Int,
    autoplayNextEpisode: Boolean,
    playbackType: Int,
    alreadyReported: Boolean,
): Boolean {
    return playbackState == Player.STATE_ENDED &&
        autoplayNextEpisode &&
        playbackType != DeviceInfo.PLAYBACK_TYPE_REMOTE &&
        !alreadyReported
}

internal class NativePlayerEventState(
    val playerView: () -> PlayerView?,
    val settings: () -> AppSettings,
    val qualityOptions: () -> List<QualityOption>,
    val selectedQualityKey: () -> String?,
    val playbackPreferredQuality: () -> PreferredQuality,
    val streamSelectedQualityKey: () -> String?,
    val fallbackSuppressedUntilMs: () -> Long,
    val onFallbackSuppressedUntilChanged: (Long) -> Unit,
    val skipControlsTimelineReady: () -> Boolean,
    val onSkipControlsTimelineReady: () -> Unit,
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
    val onSeek: (Long) -> Unit = {},
    val onIntentChanged: (Boolean) -> Unit = {},
    val onDisplayModeUpdate: (VideoSize?) -> Unit,
    val onDispose: () -> Unit,
)

internal class NativePlayerLifecycleBinding(
    val player: Player,
    val localPlayer: ExoPlayer,
    val stream: ResolvedVideoStream,
    val videoId: Long,
    val pipPlayerHandle: PipPlayerHandle,
    val metadataDurationSeconds: Int?,
    val state: NativePlayerEventState,
    val callbacks: NativePlayerEventCallbacks,
    val loadFallback: ((ResolvedVideoStream, Long, Boolean) -> Unit)? = null,
    val receivedNetworkBytes: () -> Long = { 0L },
)

@Composable
internal fun NativePlayerLifecycle(binding: NativePlayerLifecycleBinding) {
    val fallbackScope = rememberCoroutineScope()
    // Each playback identity owns its holder: disposing A must never report A's progress as B.
    val currentBinding = remember(binding.player, binding.videoId, binding.stream.playbackEventIdentity()) {
        mutableStateOf(binding)
    }
    currentBinding.value = binding
    DisposableEffect(binding.player, binding.videoId, binding.stream.playbackEventIdentity()) {
        val listener = NativePlayerEventListener({ currentBinding.value }, fallbackScope)
        PlayerPipController.registerPlayer(binding.pipPlayerHandle)
        binding.player.addListener(listener)
        listener.start()
        onDispose {
            listener.dispose()
            currentBinding.value.callbacks.onProgressSnapshot(
                binding.player.currentPosition.coerceAtLeast(0L),
                binding.player.duration.normalizedDurationMs(),
            )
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
) : Player.Listener {
    private val binding: NativePlayerLifecycleBinding get() = currentBinding()
    private var fallbackReported = false
    private var autoAdvanceReported = false
    private var playbackStartedReported = false
    private var playbackEndedReported = false
    private var startupFallbackJob: Job? = null
    private var bufferingFallbackJob: Job? = null
    private val attemptedPlaybackUrlIdentities = linkedSetOf(playbackFallbackUrlIdentity(binding.stream.url))
    private val remainingPlaybackFallbacks = limitedPlaybackAlternatives(binding.stream).toMutableList()

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_DEVICE_INFO_CHANGED)) {
            PlayerPipController.notifyPlayingChanged()
        }
        if (!binding.state.skipControlsTimelineReady() && player.hasReadyTimeline()) {
            binding.state.onSkipControlsTimelineReady()
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) reportPlaybackStarted()
        updateStartupFallback(binding.player.playbackState)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
            binding.callbacks.onIntentChanged(playWhenReady)
        }
        updateStartupFallback(binding.player.playbackState)
    }

    override fun onRenderedFirstFrame() {
        reportPlaybackStarted()
    }

    override fun onTracksChanged(currentTracks: Tracks) {
        if (binding.player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) return
        binding.state.onTracksChanged(currentTracks)
        val subtitleKey = currentTracks.currentSubtitleKey() ?: SUBTITLE_OFF_KEY
        binding.state.onSelectedSubtitleKeyChanged(subtitleKey)
        binding.state.playerView()
            ?.findViewById<android.view.View>(me.yummydroid.app.R.id.yummy_player_subtitles)
            ?.setTag(me.yummydroid.app.R.id.yummy_player_subtitles, subtitleKey)

        updateQualityDisplay()
    }

    private fun updateQualityDisplay(actualQualityKey: String? = binding.localPlayer.currentQualityKey()) {
        val selection = resolvePlaybackQualitySelection(
            resolvedSourceKey = binding.state.streamSelectedQualityKey(),
            selectedQualityKey = binding.state.selectedQualityKey(),
            qualityOptions = binding.state.qualityOptions(),
            trackOptions = binding.localPlayer.currentTracks.videoQualityOptions(),
            playbackPreferredQuality = binding.state.playbackPreferredQuality(),
            actualQualityKey = actualQualityKey,
        )
        binding.state.onSelectedQualityKeyChanged(selection.key)
        binding.state.playerView()
            ?.findViewById<android.view.View>(me.yummydroid.app.R.id.yummy_player_quality)
            ?.setTag(me.yummydroid.app.R.id.yummy_player_quality, selection.key)
        if (selection.shouldUpdateDisplayMode) {
            binding.callbacks.onDisplayModeUpdate(null)
        }
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (binding.player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) return
        updateQualityDisplay(videoSize.height.takeIf { it > 0 }?.let { "height:$it" }
            ?: binding.localPlayer.currentQualityKey())
        binding.callbacks.onDisplayModeUpdate(videoSize)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        updateStartupFallback(playbackState)
        updateBufferingFallback(playbackState)
        if (playbackState == Player.STATE_READY) binding.state.onPlaybackReady()
        if (playbackState == Player.STATE_ENDED && !playbackEndedReported) {
            playbackEndedReported = true
            binding.callbacks.onPlaybackEnded()
        }
        if (shouldAutoAdvanceEpisode(
                playbackState = playbackState,
                autoplayNextEpisode = binding.state.settings().autoplayNextEpisode,
                playbackType = binding.player.deviceInfo.playbackType,
                alreadyReported = autoAdvanceReported,
            )
        ) {
            autoAdvanceReported = true
            binding.callbacks.onAutoAdvance()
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
            val positionMs = newPosition.positionMs.coerceAtLeast(0L)
            binding.callbacks.onSeek(positionMs)
            binding.callbacks.onProgressSnapshot(positionMs, binding.player.duration.coerceAtLeast(0L))
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        binding.player.recordPlaybackTrigger(PlaybackTriggerReason.PlayerError, error)
        logPlaybackError(error)
        if (tryPlayNextStreamFallback(error)) {
            return
        }
        if (!fallbackReported) {
            startupFallbackJob?.cancel()
            startupFallbackJob = null
            bufferingFallbackJob?.cancel()
            bufferingFallbackJob = null
            fallbackReported = true
            binding.callbacks.onPlaybackError(
                binding.player.currentPosition.coerceAtLeast(0L),
                error,
            )
        }
    }

    private fun tryPlayNextStreamFallback(error: PlaybackException): Boolean {
        if (!error.isEligibleForStreamFallback()) return false
        while (remainingPlaybackFallbacks.isNotEmpty()) {
            val alternative = remainingPlaybackFallbacks.removeAt(0)
            val fallbackUrl = alternative.url
            if (!attemptedPlaybackUrlIdentities.add(playbackFallbackUrlIdentity(fallbackUrl))) continue
            if (fallbackUrl == binding.player.currentMediaItemUrl()) continue
            val shouldPlay = binding.player.playWhenReady
            val positionMs = binding.player.currentPosition.coerceAtLeast(0L)
            val fallbackStream = binding.stream.copy(
                url = fallbackUrl,
                mimeType = alternative.mimeType,
                headers = alternative.headers,
                selectedVideoHeight = alternative.videoHeight,
                providerAudioId = alternative.providerAudioId,
                maxVideoHeight = alternative.videoHeight ?: binding.stream.maxVideoHeight,
                fallbackUrls = emptyList(),
                alternatives = remainingPlaybackFallbacks.toList(),
            )
            AppLog.w("YummyDroidPlayer", "Retrying playback fallback URL: ${fallbackUrl.safePlaybackLogUrl()}")
            bufferingFallbackJob?.cancel()
            bufferingFallbackJob = null
            val load = binding.loadFallback
            if (load != null) load(fallbackStream, positionMs, shouldPlay)
            else binding.player.prepareMediaItemForPlayback(fallbackStream.toMediaItem(
                binding.player.currentMediaItem?.mediaMetadata ?: MediaMetadata.EMPTY,
                binding.player.currentMediaItem?.mediaId.orEmpty(),
            ), positionMs, shouldPlay)
            return true
        }
        if (binding.stream.fallbackUrls.isNotEmpty() || binding.stream.alternatives.isNotEmpty()) {
            AppLog.w(
                "YummyDroidPlayer",
                "Playback fallback URLs exhausted: attempted=${attemptedPlaybackUrlIdentities.size}",
            )
        }
        return false
    }

    fun dispose() {
        startupFallbackJob?.cancel()
        bufferingFallbackJob?.cancel()
    }

    private fun updateStartupFallback(playbackState: Int) {
        if (
            shouldSchedulePlaybackStartupFallback(
                playbackState = playbackState,
                playbackStartedReported = playbackStartedReported,
                fallbackReported = fallbackReported,
            )
        ) {
            if (startupFallbackJob?.isActive != true) {
                startupFallbackJob = fallbackScope.launch {
                    reportStartupTimeoutIfNeeded()
                }
            }
        } else {
            startupFallbackJob?.cancel()
            startupFallbackJob = null
        }
    }

    private fun updateBufferingFallback(playbackState: Int) {
        if (shouldSchedulePlaybackBufferingFallback(playbackState, fallbackReported)) {
            bufferingFallbackJob?.cancel()
            bufferingFallbackJob = fallbackScope.launch {
                reportBufferingTimeoutIfNeeded()
            }
        } else if (playbackState != Player.STATE_BUFFERING) {
            bufferingFallbackJob?.cancel()
            bufferingFallbackJob = null
        }
    }

    fun start() {
        updateStartupFallback(binding.player.playbackState)
        updateBufferingFallback(binding.player.playbackState)
    }

    private suspend fun reportStartupTimeoutIfNeeded() {
        val settings = binding.state.settings()
        val stall = awaitPlaybackStall(playbackStartupFallbackDelayMs(settings.playerBufferPreset), startup = true) ?: return
        if (
            !shouldReportPlaybackStartupFallback(
                playbackState = binding.player.playbackState,
                playbackStartedReported = playbackStartedReported,
                fallbackReported = fallbackReported,
                playWhenReady = binding.player.playWhenReady,
            )
        ) {
            return
        }
        startupFallbackJob = null
        fallbackReported = true
        bufferingFallbackJob?.cancel()
        bufferingFallbackJob = null
        AppLog.w(
            "YummyDroidPlayer",
            "Startup fallback timeout: state=${binding.player.playbackState} playWhenReady=${binding.player.playWhenReady}",
        )
        binding.player.recordPlaybackTrigger(PlaybackTriggerReason.StartupTimeout, timeoutMs = stall.first, inactivityMs = stall.second)
        binding.callbacks.onBufferingTimeout(binding.player.currentPosition.coerceAtLeast(0L))
    }

    private fun reportPlaybackStarted() {
        if (playbackStartedReported) return
        playbackStartedReported = true
        startupFallbackJob?.cancel()
        startupFallbackJob = null
        binding.callbacks.onPlaybackStarted()
    }

    private suspend fun reportBufferingTimeoutIfNeeded() {
        val settings = binding.state.settings()
        val delayMs = playbackBufferingFallbackDelayMs(
            playbackStartedReported = playbackStartedReported,
            playerBufferPreset = settings.playerBufferPreset,
            fallbackSuppressedUntilMs = binding.state.fallbackSuppressedUntilMs(),
            nowMs = SystemClock.elapsedRealtime(),
            playbackType = binding.player.deviceInfo.playbackType,
        )
        val stall = awaitPlaybackStall(delayMs, startup = false) ?: return
        if (SystemClock.elapsedRealtime() < binding.state.fallbackSuppressedUntilMs()) return
        if (binding.player.playbackState != Player.STATE_BUFFERING || fallbackReported) return
        if (
            isPlaybackEndCloseOrBuffered(
                positionMs = binding.player.currentPosition.coerceAtLeast(0L),
                bufferedPositionMs = binding.player.bufferedPosition.coerceAtLeast(0L),
                durationMs = resolvedPlaybackDurationMs(
                    playerDurationMs = binding.player.duration,
                    contentDurationMs = binding.player.contentDuration,
                    metadataDurationSeconds = binding.metadataDurationSeconds,
                ),
                switchFallbackThresholdMs = settings.playerBufferPreset.switchFallbackThresholdMs,
            )
        ) {
            return
        }
        fallbackReported = true
        binding.player.recordPlaybackTrigger(PlaybackTriggerReason.BufferingTimeout, timeoutMs = stall.first, inactivityMs = stall.second)
        binding.callbacks.onBufferingTimeout(binding.player.currentPosition.coerceAtLeast(0L))
    }

    private suspend fun awaitPlaybackStall(timeoutMs: Long, startup: Boolean): Pair<Long, Long>? {
        val tracker = PlaybackStallTracker(SystemClock.elapsedRealtime(),
            binding.player.currentPosition, binding.player.bufferedPosition, binding.receivedNetworkBytes())
        while (true) {
            delay(1_000L)
            val player = binding.player
            if (shouldStopAwaitingPlaybackStall(player, startup)) return null
            val now = SystemClock.elapsedRealtime()
            val effectiveTimeout = playbackNetworkStallTimeoutMs(
                timeoutMs, player.isLoading, player.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE,
            )
            if (tracker.isStalled(now, player.currentPosition, player.bufferedPosition,
                    playbackStallMonitoringEnabled(player.playWhenReady, player.playbackSuppressionReason) &&
                        now >= binding.state.fallbackSuppressedUntilMs(),
                    effectiveTimeout,
                    binding.receivedNetworkBytes())) return effectiveTimeout to tracker.inactivityMs(now)
        }
    }

    private fun shouldStopAwaitingPlaybackStall(player: Player, startup: Boolean): Boolean =
        fallbackReported || player.playbackState == Player.STATE_ENDED ||
            (startup && playbackStartedReported) ||
            (!startup && player.playbackState != Player.STATE_BUFFERING)

    private fun logPlaybackError(error: PlaybackException) {
        val httpError = error.cause as? HttpDataSource.InvalidResponseCodeException
        if (httpError != null) {
            val uri = httpError.dataSpec.uri
            AppLog.w(
                "YummyDroidPlayer",
                "Playback HTTP ${httpError.responseCode}: host=${uri.host}, file=${uri.lastPathSegment}, headers=${httpError.headerFields.keys}",
            )
        } else {
            AppLog.w("YummyDroidPlayer", "Playback failed: ${error.errorCodeName}", error)
        }
    }
}

private fun PlaybackException.isEligibleForStreamFallback(): Boolean =
    isSourcePlaybackFailure() && !isPlaybackHttpRestricted() && !isTerminalPlaybackSessionFailure()

private fun PlaybackException.isSourcePlaybackFailure(): Boolean {
    return isRecoverableSourceErrorCode(errorCode) || cause is HttpDataSource.InvalidResponseCodeException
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

private fun Player.currentMediaItemUrl(): String? {
    return currentMediaItem?.localConfiguration?.uri?.toString()
}

private fun String.safePlaybackLogUrl(): String {
    val normalized = substringBefore('?')
    return runCatching {
        val uri = normalized.toUri()
        listOfNotNull(uri.host, uri.lastPathSegment).joinToString("/")
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: normalized.take(96)
}

internal fun PlaybackException.playbackFailureMessage(): String {
    generateSequence<Throwable>(this) { it.cause }.take(16)
        .filterIsInstance<me.yummydroid.app.data.CvhMediaAccessException>()
        .firstOrNull()?.let { return it.message }
    val httpError = cause as? HttpDataSource.InvalidResponseCodeException
    if (httpError != null) return "HTTP ${httpError.responseCode}"
    return errorCodeName.takeIf { it.isNotBlank() }
        ?: localizedMessage?.takeIf { it.isNotBlank() }
        ?: message?.takeIf { it.isNotBlank() }
        ?: "playback error"
}

private fun PlaybackException.playbackFailureKind(): PlaybackFailureKind {
    return if (isSourcePlaybackFailure()) {
        PlaybackFailureKind.SourceUnavailable
    } else {
        PlaybackFailureKind.PlayerError
    }
}

internal fun limitedPlaybackFallbackUrls(
    primaryUrl: String,
    fallbackUrls: List<String>,
    limit: Int = PLAYBACK_STREAM_FALLBACK_URL_LIMIT,
): List<String> {
    val seen = linkedSetOf(playbackFallbackUrlIdentity(primaryUrl))
    return fallbackUrls.asSequence()
        .map(String::trim)
        .filter(String::isNotBlank)
        .filter { candidate -> seen.add(playbackFallbackUrlIdentity(candidate)) }
        .take(limit)
        .toList()
}

internal fun playbackFallbackUrlIdentity(url: String): String {
    val value = url.trim()
    val queryIndex = value.indexOf('?').takeIf { it >= 0 } ?: value.length
    val fragmentIndex = value.indexOf('#').takeIf { it >= 0 } ?: value.length
    return value.take(minOf(queryIndex, fragmentIndex))
}

internal const val PLAYBACK_STREAM_FALLBACK_URL_LIMIT = 3

/** An advancing buffer, pause or seek restarts the inactivity window. */
internal class PlaybackStallTracker(
    private var lastProgressAtMs: Long,
    private var positionMs: Long,
    private var bufferedPositionMs: Long,
    private var receivedBytes: Long = 0L,
) {
    fun inactivityMs(nowMs: Long): Long = (nowMs - lastProgressAtMs).coerceAtLeast(0L)
    fun isStalled(nowMs: Long, positionMs: Long, bufferedPositionMs: Long, enabled: Boolean, timeoutMs: Long,
                  receivedBytes: Long = 0L): Boolean {
        if (!enabled || positionMs != this.positionMs || bufferedPositionMs > this.bufferedPositionMs ||
            receivedBytes != this.receivedBytes) {
            lastProgressAtMs = nowMs
        }
        this.positionMs = positionMs
        this.bufferedPositionMs = bufferedPositionMs
        this.receivedBytes = receivedBytes
        return enabled && nowMs - lastProgressAtMs >= timeoutMs.coerceAtLeast(0L)
    }
}

// RemoteCastPlayer reports no local loading even while the receiver is filling its buffer.
internal fun playbackNetworkStallTimeoutMs(baseMs: Long, isLoading: Boolean, remote: Boolean = false): Long =
    if (isLoading || remote) maxOf(baseMs, 60_000L) else baseMs

internal fun playbackStallMonitoringEnabled(playWhenReady: Boolean, suppressionReason: Int): Boolean =
    playWhenReady && suppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE

internal fun limitedPlaybackAlternatives(stream: ResolvedVideoStream): List<me.yummydroid.app.data.PlaybackStreamAlternative> {
    val typed = stream.alternatives + stream.fallbackUrls.map { url ->
        me.yummydroid.app.data.PlaybackStreamAlternative(url, stream.mimeType, stream.headers, stream.selectedVideoHeight)
    }
    val seen = linkedSetOf(playbackFallbackUrlIdentity(stream.url))
    return typed.filter { it.url.isNotBlank() && seen.add(playbackFallbackUrlIdentity(it.url)) }
        .take(PLAYBACK_STREAM_FALLBACK_URL_LIMIT)
}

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
    playerView: () -> PlayerView?,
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
                trackOptions = onlineQualityOptions,
                sourceOptions = sourceQualityOptions,
            ),
            localOptions = localQualityOptions,
            offlineMode = offlineMode || currentVideo.isOfflineAvailable,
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
        playerView = playerView,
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
    playerView: () -> PlayerView?,
    streamUrl: String,
    qualityOptions: List<QualityOption>,
    trackOptions: List<QualityOption>,
    streamSelectedQualityKey: String?,
    playbackPreferredQuality: PreferredQuality,
    selectedQualityKey: String?,
    onSelectedQualityKeyChanged: (String?) -> Unit,
) {
    val currentPlayerView = rememberUpdatedState(playerView)
    val currentOnSelectionChanged = rememberUpdatedState(onSelectedQualityKeyChanged)
    LaunchedEffect(player, streamUrl, qualityOptions, trackOptions, streamSelectedQualityKey, playbackPreferredQuality, selectedQualityKey) {
        val selectedKey = resolvePlaybackQualitySelection(
            resolvedSourceKey = streamSelectedQualityKey,
            selectedQualityKey = selectedQualityKey,
            qualityOptions = qualityOptions,
            trackOptions = trackOptions,
            playbackPreferredQuality = playbackPreferredQuality,
            actualQualityKey = player.currentQualityKey(),
        ).key
        // Menu options may come from source metadata without a playable group.
        // Enforce intent against the actual player tracks, never the display key.
        player.applyPlaybackQualityPreference(playbackPreferredQuality, trackOptions)
        if (selectedKey != selectedQualityKey) currentOnSelectionChanged.value(selectedKey)
        currentPlayerView.value()?.setSelectedQualityTag(selectedKey)
    }
}

private fun PlayerView.setSelectedQualityTag(key: String?) {
    findViewById<View>(R.id.yummy_player_quality)
        ?.setTag(R.id.yummy_player_quality, key)
}

internal data class NativeStreamSelection(val stream: ResolvedVideoStream, val positionMs: Long, val playWhenReady: Boolean)

internal fun ResolvedVideoStream.withLatestPlaybackMetadata(metadata: ResolvedVideoStream): ResolvedVideoStream = copy(
    subtitles = metadata.subtitles,
    embeddedSubtitles = metadata.embeddedSubtitles,
    hasEmbeddedSubtitles = metadata.hasEmbeddedSubtitles,
    sourceSubtitleSourceKeys = metadata.sourceSubtitleSourceKeys,
    runtimeMetadataResolved = metadata.runtimeMetadataResolved,
)

// NativeVideoPlayerRuntime
@OptIn(UnstableApi::class)
@Composable
internal fun NativeVideoPlayerRuntime(incomingBinding: NativeVideoPlayerRuntimeBinding) {
    var alternative by remember(incomingBinding.currentVideo.id, incomingBinding.stream.playbackLoadIdentity()) {
        mutableStateOf<NativeStreamSelection?>(null)
    }
    val binding = incomingBinding.copy(
        stream = alternative?.stream?.withLatestPlaybackMetadata(incomingBinding.stream) ?: incomingBinding.stream,
        startPositionMs = alternative?.positionMs ?: incomingBinding.startPositionMs,
        playWhenReady = alternative?.playWhenReady ?: incomingBinding.playWhenReady,
        onRuntimeAlternative = { stream, positionMs, playWhenReady ->
            alternative = NativeStreamSelection(stream, positionMs, playWhenReady)
        },
    )
    val retryFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val statusFocus = remember(retryFocus) { PlayerShellFocusBridge(retryFocus) }
    val session = rememberNativeVideoPlayerRuntimeSession(binding.copy(statusFocus = statusFocus.takeIf { binding.playbackError != null }))
    val isRemotePlayback = session.castSession.isRemotePlayback.value
    val controllerBinding = rememberNativeVideoPlayerControllerBinding(binding, session)
    val loadingIndicatorAnchor = rememberNativePlayerLoadingIndicatorAnchor(session.playerView.value)
    val loadingVisible = rememberNativePlayerLoadingVisible(
        player = session.playbackPlayer,
        resolving = binding.playbackSelectionResolving,
        selectionPending = session.selectionLoading.value,
        castConnectionPending = session.castSession.connectionPending.value,
        isRemotePlayback = isRemotePlayback,
    )
    BindNativeVideoPlayerRuntimeEffects(binding, session)
    val presentationToken = session.displayModePlayer.presentationToken
    Box(modifier = binding.modifier.nativeVideoPresentation(session)) {
        NativePlayerView(
            player = selectNativePlayerViewPlayer(
                localPlayer = session.displayModePlayer,
                playbackPlayer = session.playbackPlayer,
                isRemotePlayback = isRemotePlayback,
            ),
            binding = binding,
            preparingDisplay = session.displayModePlayer.preparingDisplay,
            controllerBinding = controllerBinding,
            onPlayerViewChanged = { session.playerView.value = it },
            modifier = Modifier.fillMaxSize(),
        )
        binding.playbackError?.takeUnless { binding.isInPictureInPicture }?.let { message ->
            PlayerShellStatus(
                message = message,
                retryFocusRequester = retryFocus,
                statusFocus = statusFocus,
                controlInsets = rememberPlayerControlInsets(session.playerView.value),
                onRetry = binding.onRetry,
            )
        }
        NativePlayerBufferingOverlay(
            visible = (loadingVisible && presentationToken == null) || session.displayModePlayer.preparingDisplay,
            anchor = loadingIndicatorAnchor,
        )
    }
}

/** A decoded frame is released only after the host has drawn it without the preparation mask. */
internal fun Modifier.nativeVideoPresentation(session: NativeVideoPlayerRuntimeSession): Modifier {
    val token = session.displayModePlayer.presentationToken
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

@Composable
private fun rememberNativePlayerLoadingVisible(
    player: Player,
    resolving: Boolean,
    selectionPending: Boolean,
    castConnectionPending: Boolean,
    isRemotePlayback: Boolean,
): Boolean {
    var buffering by remember(player) { mutableStateOf(player.shouldShowNativePlayerBuffering()) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                buffering = player.shouldShowNativePlayerBuffering()
            }
        }
        player.addListener(listener)
        buffering = player.shouldShowNativePlayerBuffering()
        onDispose { player.removeListener(listener) }
    }
    return shouldShowNativePlayerLoading(
        resolving = resolving,
        selectionPending = selectionPending,
        buffering = buffering,
        castConnectionPending = castConnectionPending,
        isRemotePlayback = isRemotePlayback,
    )
}

internal fun shouldShowNativePlayerLoading(
    resolving: Boolean,
    selectionPending: Boolean,
    buffering: Boolean,
    castConnectionPending: Boolean = false,
    isRemotePlayback: Boolean = false,
): Boolean {
    return resolving || selectionPending || castConnectionPending || (buffering && !isRemotePlayback)
}

private fun Player.shouldShowNativePlayerBuffering(): Boolean {
    return playbackState == Player.STATE_BUFFERING && !isPlaying
}

internal fun nativePlayerLoadingIndicatorSizePx(width: Int, height: Int): Int {
    return maxOf(width, height).coerceAtLeast(0)
}

internal data class NativePlayerLoadingIndicatorAnchor(
    val centerX: Int,
    val centerY: Int,
    val diameter: Int,
)

internal fun nativePlayerLoadingIndicatorAnchorPx(
    playerOrigin: IntOffset,
    buttonOrigin: IntOffset,
    buttonSize: IntSize,
): NativePlayerLoadingIndicatorAnchor? {
    if (buttonSize.width <= 0 || buttonSize.height <= 0) return null
    val relative = buttonOrigin - playerOrigin
    return NativePlayerLoadingIndicatorAnchor(
        centerX = relative.x + buttonSize.width / 2,
        centerY = relative.y + buttonSize.height / 2,
        diameter = nativePlayerLoadingIndicatorSizePx(buttonSize.width, buttonSize.height),
    )
}

@Composable
private fun rememberNativePlayerLoadingIndicatorAnchor(playerView: PlayerView?): NativePlayerLoadingIndicatorAnchor? {
    var anchor by remember(playerView) { mutableStateOf<NativePlayerLoadingIndicatorAnchor?>(null) }
    DisposableEffect(playerView) {
        val playPause = playerView?.findViewById<View>(Media3R.id.exo_play_pause)
        if (playPause == null) return@DisposableEffect onDispose { }
        val playerLocation = IntArray(2)
        val playPauseLocation = IntArray(2)
        val updateAnchor = {
            playerView.getLocationOnScreen(playerLocation)
            playPause.getLocationOnScreen(playPauseLocation)
            anchor = nativePlayerLoadingIndicatorAnchorPx(
                playerOrigin = IntOffset(playerLocation[0], playerLocation[1]),
                buttonOrigin = IntOffset(playPauseLocation[0], playPauseLocation[1]),
                buttonSize = IntSize(playPause.width, playPause.height),
            )
        }
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateAnchor()
        }
        updateAnchor()
        playerView.addOnLayoutChangeListener(listener)
        playPause.addOnLayoutChangeListener(listener)
        playPause.post { updateAnchor() }
        onDispose {
            playerView.removeOnLayoutChangeListener(listener)
            playPause.removeOnLayoutChangeListener(listener)
        }
    }
    return anchor
}

@Composable
private fun NativePlayerBufferingOverlay(visible: Boolean, anchor: NativePlayerLoadingIndicatorAnchor?) {
    if (!visible || anchor == null) return
    val density = LocalDensity.current
    val diameter = with(density) { anchor.diameter.toDp() }
    Box(modifier = Modifier.fillMaxSize()) {
        CircularProgressIndicator(
            modifier = Modifier
                .offset {
                    IntOffset(
                        x = anchor.centerX - anchor.diameter / 2,
                        y = anchor.centerY - anchor.diameter / 2,
                    )
                }
                .size(diameter),
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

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
    val onSelectGroup: (String, VideoVariant?, Long) -> Unit,
    val onSelectSource: (VideoVariant, Long) -> Unit,
    val onPlayVideoAt: (VideoVariant, Long) -> Unit,
    val onPlayVideoAtQuality: (VideoVariant, Long, PreferredQuality) -> Unit,
    val onPlaybackFailed: (VideoVariant, Long, PlaybackFailure) -> Unit,
    val onPlaybackStarted: (VideoVariant) -> Unit,
    val onPlaybackEnded: (VideoVariant) -> Unit,
    val onPlaybackProgress: (VideoVariant, Long, Long) -> Unit,
    val onPlaybackSeek: (VideoVariant, Long) -> Unit = { _, _ -> },
    val onPlaybackIntentChanged: (VideoVariant, Boolean) -> Unit = { _, _ -> },
    val canUsePictureInPicture: Boolean,
    val isInPictureInPicture: Boolean,
    val onEnterPictureInPicture: () -> Unit,
    val onSettingsChange: (AppSettings) -> Unit,
    val onBack: () -> Unit,
    val offlineMode: Boolean,
    val modifier: Modifier,
    val playerControlFocusToRestoreId: Int?,
    val keepControlsVisibleAfterReady: Boolean,
    val onRememberPlayerControlFocus: (Int) -> Unit,
    val onPlayerControlFocusRestored: () -> Unit,
    val onKeepControlsVisibleAfterReadyRequested: () -> Unit,
    val onControlsKeptVisibleAfterReady: () -> Unit,
    val onRuntimeAlternative: ((ResolvedVideoStream, Long, Boolean) -> Unit)? = null,
    val selectedVideo: VideoVariant = currentVideo,
    val selectionPositionMs: Long? = null,
    val episodeResumeChoicePending: Boolean = false,
    val playbackError: String? = null,
    val onRetry: () -> Unit = {},
    val onPlayerControlIntentChanged: (VideoVariant, Boolean) -> Unit = { _, _ -> },
    val onPlayerControlSeek: (VideoVariant, Long) -> Unit = { _, _ -> },
    val statusFocus: PlayerShellFocusBridge? = null,
)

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
    ) {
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
    LaunchedEffect(player, binding.currentVideo.id, binding.stream.playbackEventIdentity()) {
        player.awaitNativePlaybackReadyOrTerminal()
        if (player.playbackState == Player.STATE_READY) {
            if (binding.keepControlsVisibleAfterReady) {
                session.playerView.value?.showPlayerControls()
            } else {
                session.playerView.value?.autoHidePlayerControls()
            }
            if (binding.keepControlsVisibleAfterReady) {
                binding.onControlsKeptVisibleAfterReady()
            }
        }
    }
    LaunchedEffect(session.displayModePlayer, binding.settings.matchDisplayModeToVideo) {
        session.displayModePlayer.updateDisplayMatching()
    }
    LaunchedEffect(player, binding.currentVideo.id) {
        while (true) {
            delay(PLAYBACK_PROGRESS_SAVE_INTERVAL_MS)
            if (player.playbackState != Player.STATE_IDLE) {
                session.currentProgressCallback.value(
                    session.currentProgressVideo.value,
                    player.currentPosition.coerceAtLeast(0L),
                    player.duration.normalizedDurationMs(),
                )
            }
        }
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
    val fallbackUrls: List<String>,
    val alternatives: List<me.yummydroid.app.data.PlaybackStreamAlternative>,
    val playbackGeneration: Long,
)

internal fun ResolvedVideoStream.playbackEventIdentity(): NativePlaybackEventIdentity {
    return NativePlaybackEventIdentity(
        url = url,
        fallbackUrls = fallbackUrls,
        alternatives = alternatives,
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
        state = createNativePlayerEventState(session),
        callbacks = createNativePlayerEventCallbacks(binding, session),
        receivedNetworkBytes = { session.reusablePlayer.networkProgress.receivedBytes },
        loadFallback = { stream, positionMs, playWhenReady ->
            val select = binding.onRuntimeAlternative
            if (select != null) select(stream, positionMs, playWhenReady)
            else session.reusablePlayer.load(session.playbackPlayer, stream,
                session.playbackPlayer.currentMediaItem?.mediaMetadata ?: MediaMetadata.EMPTY,
                session.playbackPlayer.currentMediaItem?.mediaId.orEmpty(), positionMs, playWhenReady)
        },
    )
}

private fun createNativePlayerEventState(
    session: NativeVideoPlayerRuntimeSession,
): NativePlayerEventState {
    return NativePlayerEventState(
        playerView = { session.playerView.value },
        settings = { session.currentSettings.value },
        qualityOptions = { session.latestQualityOptions.value },
        selectedQualityKey = { session.latestSelectedQualityKey.value },
        playbackPreferredQuality = { session.latestPlaybackPreferredQuality.value },
        streamSelectedQualityKey = { session.latestStreamSelectedQualityKey.value },
        fallbackSuppressedUntilMs = { session.fallbackSuppressedUntilMs.longValue },
        onFallbackSuppressedUntilChanged = { session.fallbackSuppressedUntilMs.longValue = it },
        skipControlsTimelineReady = { session.skipControlsTimelineReady.value },
        onSkipControlsTimelineReady = { session.skipControlsTimelineReady.value = true },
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
                    playWhenReady = session.playbackPlayer.playWhenReady,
                    message = session.context.localizedString(
                        R.string.ui_playback_buffer_not_filling,
                        session.currentSettings.value.contentLanguage,
                    ),
                ),
            )
        },
        onAutoAdvance = {
            binding.nextVideo?.let { next ->
                showVoiceFallbackToast(session.context, binding.currentVideo, next)
                session.playerView.value?.hidePlayerControls()
                binding.onPlayVideoAt(next, 0L)
            }
        },
        onPlaybackError = { positionMs, error ->
            val http = error.playbackHttpDetails()
            binding.onPlaybackFailed(
                binding.currentVideo,
                positionMs,
                PlaybackFailure(
                    kind = error.playbackFailureKind(),
                    message = error.playbackFailureMessage(),
                    httpStatusCode = http?.statusCode,
                    retryAtEpochMs = http?.retryAtEpochMs,
                    playWhenReady = session.playbackPlayer.playWhenReady,
                ),
            )
        },
        onSeek = { positionMs -> binding.onPlaybackSeek(binding.currentVideo, positionMs) },
        onIntentChanged = { binding.onPlaybackIntentChanged(binding.currentVideo, it) },
        onProgressSnapshot = { positionMs, durationMs ->
            session.currentProgressCallback.value(
                binding.currentVideo,
                positionMs,
                durationMs,
            )
        },
        onDisplayModeUpdate = {
            (session.playerView.value as? YummyPlayerView)?.updateControllerViewport()
        },
        onDispose = {
            session.playerView.value?.clearTimelineScrubState()
            // Skip controls belong to the shared view; it may already display the next stream.
            // Its binding/release paths clean up the listener, not this old playback effect.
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
    val reusablePlayer: ReusableVideoPlayer,
    val context: Context,
    val activity: Activity?,
    val player: ExoPlayer,
    val displayModePlayer: DisplayModePlayer,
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
    val skipControlsTimelineReady: MutableState<Boolean>,
    val selectionLoading: MutableState<Boolean>,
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
    val replacementMemory = remember { NativePlayerReplacementMemory() }
    val reusablePlayer = rememberNativeRuntimePlayer(binding, context, replacementMemory)
    DisposeNativeRuntimeProviderSession(reusablePlayer)
    val player = reusablePlayer.player
    val displayModePlayer = rememberDisplayModePlayer(player, activity, currentSettings)
    val replacementResume = rememberReplacementResume(reusablePlayer, replacementMemory, binding)
    val mediaMetadata = rememberNativeRuntimeMediaMetadata(binding)
    val castSession = rememberNativeCastSession(
        binding, context, displayModePlayer, reusablePlayer, fallbackSuppressedUntilMs,
    )
    val playbackPlayer = castSession.playbackPlayer
    val remote = castSession.isRemotePlayback.value
    MaintainNativeRuntimeProviderSession(reusablePlayer, castIsRemotePlayback = remote)
    replacementMemory.playbackPlayer = playbackPlayer
    NativeRuntimePlaybackLoadingEffect(
        reusablePlayer = reusablePlayer,
        playbackPlayer = playbackPlayer,
        binding = binding,
        castSession = castSession,
        mediaMetadata = mediaMetadata,
        replacementResume = replacementResume,
    )
    val skipControlsTimelineReady = remember(playbackPlayer) {
        mutableStateOf(playbackPlayer.hasReadyTimeline())
    }
    val selectionLoading = remember(playbackPlayer) { mutableStateOf(false) }
    val playbackActions = rememberNativePlayerPlaybackActions(
        playbackPlayer,
        beforeStart = {
            if (binding.playbackError == null) false else { binding.onRetry(); true }
        },
    ) { shouldPlay -> binding.onPlayerControlIntentChanged(binding.selectedVideo, shouldPlay) }
    val playerView = remember { mutableStateOf<PlayerView?>(null) }
    val controls = rememberNativeRuntimeControlSelection(binding, player, playerView, displayModePlayer)
    val latestQualityOptions = rememberUpdatedState(controls.selection.qualityOptions)
    val latestSelectedQualityKey = rememberUpdatedState(controls.selection.selectedQualityKey)
    val latestPlaybackPreferredQuality = rememberUpdatedState(binding.playbackPreferredQuality)
    val latestStreamSelectedQualityKey = rememberUpdatedState(
        controls.selection.streamSelectedQualityKey,
    )

    RegisterNativePlayerInputController(
        player = playbackPlayer,
        playerView = { playerView.value },
        isInPictureInPicture = binding.isInPictureInPicture,
        playbackActions = playbackActions,
        statusFocus = binding.statusFocus,
    )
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
        latestQualityOptions = latestQualityOptions,
        latestSelectedQualityKey = latestSelectedQualityKey,
        latestPlaybackPreferredQuality = latestPlaybackPreferredQuality,
        latestStreamSelectedQualityKey = latestStreamSelectedQualityKey,
        fallbackSuppressedUntilMs = fallbackSuppressedUntilMs,
        skipControlsTimelineReady = skipControlsTimelineReady,
        selectionLoading = selectionLoading,
    )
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

@Composable
private fun rememberNativeCastSession(
    binding: NativeVideoPlayerRuntimeBinding,
    context: Context,
    displayModePlayer: DisplayModePlayer,
    reusablePlayer: ReusableVideoPlayer,
    fallbackSuppressedUntilMs: MutableLongState,
): PlayerCastSession {
    val castPayload = remember(
        binding.animeTitle,
        binding.currentVideo,
        binding.settings.skipOpeningsAndEndings,
        binding.settings.autoplayNextEpisode,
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
    castSession: PlayerCastSession,
    mediaMetadata: MediaMetadata,
    replacementResume: Pair<Long, Boolean>?,
) {
    LaunchedEffect(
        reusablePlayer,
        playbackPlayer,
        binding.stream.playbackLoadIdentity(),
        mediaMetadata,
        binding.currentVideo.id,
    ) {
        val shouldPlay = castSession.consumeSelectionPlayWhenReady(replacementResume?.second ?: binding.playWhenReady)
        AppLog.d(
            "YummyDroidCast",
            "Loading media into active playback route: video=${binding.currentVideo.id}, play=$shouldPlay",
        )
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
    val renderersFactory = remember(context, decoderMode) {
        YummyRenderersFactory(context, decoderMode)
    }
    val reusablePlayer = remember(
        httpClient,
        renderersFactory,
        bufferPreset,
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
    playerView: State<PlayerView?>,
    mediaItemPlayer: Player,
): NativePlayerControlSelection {
    val texts = rememberPlayerControlTexts()
    val selection = rememberNativePlayerSelection(
        stream = binding.stream,
        currentVideo = binding.currentVideo,
        selectedVideo = binding.selectedVideo,
        player = player,
        mediaItemPlayer = mediaItemPlayer,
        playerView = { playerView.value },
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
        ).key
}

@Composable
internal fun rememberNativePlayerSelection(
    stream: ResolvedVideoStream,
    currentVideo: VideoVariant,
    player: ExoPlayer,
    playerView: () -> PlayerView?,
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
        playerView = playerView,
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
        playerView = playerView,
        subtitleOptions = subtitles.options,
    )
    val voiceOptions = remember(groups, selectedVideo, playerControlTexts) {
        playerVoiceSelectionOptions(
            groups = groups,
            preferredGroupKey = selectedVideo.groupKey,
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
internal fun RegisterNativePlayerInputController(
    player: Player,
    playerView: () -> PlayerView?,
    isInPictureInPicture: Boolean,
    playbackActions: NativePlayerPlaybackActions,
    statusFocus: PlayerShellFocusBridge? = null,
) {
    val latestStatus = rememberUpdatedState(statusFocus)
    RegisterPlayerInputAdapter(player, isInPictureInPicture, playbackActions) {
        val native = createPlayerInputController(
            playerView = playerView,
            isInPictureInPicture = isInPictureInPicture,
            onRequestPlay = playbackActions::requestStart,
            onPausePlayback = playbackActions::pause,
            canInitializeFocus = { latestStatus.value?.let { !it.retryFocused && !it.messageFocused } != false },
        )
        PlayerInputController(native::hasVisibleControls, native::hideVisibleControls) { event ->
            latestStatus.value?.handle(playerView(), event) == true || native.handleInput(event)
        }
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
    val latestCurrentVideo = rememberUpdatedState(currentVideo)
    val latestPreviousVideo = rememberUpdatedState(previousVideo)
    val latestNextVideo = rememberUpdatedState(nextVideo)
    val latestPlayVideoAt = rememberUpdatedState(onPlayVideoAt)
    return remember(player) {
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
                    showVoiceFallbackToast(context, latestCurrentVideo.value, previous)
                    playbackActions.pause()
                    latestPlayVideoAt.value(previous, 0L)
                }
            }

            override fun playNextEpisode() {
                latestNextVideo.value?.let { next ->
                    showVoiceFallbackToast(context, latestCurrentVideo.value, next)
                    playbackActions.pause()
                    latestPlayVideoAt.value(next, 0L)
                }
            }

            override fun setPictureInPictureMode(enabled: Boolean) {
                playerView()?.applyPictureInPictureControllerMode(enabled)
            }

            override fun hideAppControls() {
                playerView()?.hidePlayerControls()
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
    playerView: () -> PlayerView?,
    subtitleOptions: List<SubtitleOption>,
): NativePlayerSubtitleSelection {
    var selectedSubtitleKey by remember(currentVideo.id, streamUrl) {
        mutableStateOf(SUBTITLE_OFF_KEY)
    }
    var subtitleSelectionTouched by remember(currentVideo.id, streamUrl) {
        mutableStateOf(false)
    }
    NativePlayerSubtitleSelectionEffect(
        player = player,
        playerView = playerView,
        subtitleOptions = subtitleOptions,
        selectedSubtitleKey = selectedSubtitleKey,
        subtitleSelectionTouched = subtitleSelectionTouched,
        onSelectedSubtitleKeyChanged = { selectedSubtitleKey = it },
    )
    return NativePlayerSubtitleSelection(
        selectedKey = selectedSubtitleKey,
        onSelectedKeyChanged = { selectedSubtitleKey = it },
        onControllerSelectedKeyChanged = {
            subtitleSelectionTouched = true
            selectedSubtitleKey = it
        },
    )
}

@Composable
private fun NativePlayerSubtitleSelectionEffect(
    player: ExoPlayer,
    playerView: () -> PlayerView?,
    subtitleOptions: List<SubtitleOption>,
    selectedSubtitleKey: String,
    subtitleSelectionTouched: Boolean,
    onSelectedSubtitleKeyChanged: (String) -> Unit,
) {
    LaunchedEffect(player, subtitleOptions, selectedSubtitleKey, subtitleSelectionTouched) {
        val selectedSubtitleIsAvailable = subtitleOptions.any {
            it.matchesSelectedSubtitleKey(selectedSubtitleKey)
        }
        if (!subtitleSelectionTouched && (selectedSubtitleKey == SUBTITLE_OFF_KEY || !selectedSubtitleIsAvailable)) {
            val defaultOption = subtitleOptions.defaultSubtitleOption() ?: run {
                if (selectedSubtitleKey != SUBTITLE_OFF_KEY) {
                    onSelectedSubtitleKeyChanged(SUBTITLE_OFF_KEY)
                    player.disableSubtitles()
                    playerView()?.setSelectedSubtitleTag(SUBTITLE_OFF_KEY)
                }
                return@LaunchedEffect
            }
            player.selectSubtitle(defaultOption)
            val stableKey = defaultOption.subtitleOptionIdentity()
            onSelectedSubtitleKeyChanged(stableKey)
            playerView()?.setSelectedSubtitleTag(stableKey)
            return@LaunchedEffect
        }
        if (selectedSubtitleKey == SUBTITLE_OFF_KEY) return@LaunchedEffect
        if (!selectedSubtitleIsAvailable) {
            onSelectedSubtitleKeyChanged(SUBTITLE_OFF_KEY)
            player.disableSubtitles()
            playerView()?.setSelectedSubtitleTag(SUBTITLE_OFF_KEY)
        }
    }
}

private fun PlayerView.setSelectedSubtitleTag(key: String) {
    findViewById<View>(R.id.yummy_player_subtitles)
        ?.setTag(R.id.yummy_player_subtitles, key)
}

// NativeVideoPlayerView
@OptIn(UnstableApi::class)
@Composable
private fun NativePlayerView(
    player: Player,
    binding: NativeVideoPlayerRuntimeBinding,
    controllerBinding: PlayerControllerBinding,
    preparingDisplay: Boolean,
    onPlayerViewChanged: (PlayerView) -> Unit,
    modifier: Modifier,
) {
    LocalPlayerViewContent.current(modifier) { view ->
        onPlayerViewChanged(view)
        view.setVideoPreparationMaskVisible(preparingDisplay)
        view.bindPlayer(player, binding, controllerBinding)
    }
}

private fun PlayerView.bindPlayer(
    player: Player,
    binding: NativeVideoPlayerRuntimeBinding,
    controllerBinding: PlayerControllerBinding,
) {
    attachPlayer(player)
    configurePlayerView("${binding.currentVideo.id}:${binding.stream.url}")
    keepScreenOn = !controllerBinding.isRemotePlayback
    touchGestures?.enabled = binding.interactive && !binding.isInPictureInPicture
    requestInitialPlayerFocus(binding.interactive, binding.playerControlFocusToRestoreId)
    val restore = updatePictureInPictureMode(binding.isInPictureInPicture)
    bindPlayerInteraction(binding, controllerBinding, restore)
}

private fun PlayerView.attachPlayer(player: Player) {
    if (this.player === player) return
    touchGestures?.cancel()
    unbindSkipControls()
    clearTagValue(R.id.yummy_player_shell_binding)
    this.player = player
}

@OptIn(UnstableApi::class)
private fun PlayerView.configurePlayerView(videoToken: String) {
    if (tagValue<Boolean>(R.id.yummy_player_view_configured) != true) {
        controllerAutoShow = false
        setControllerAnimationEnabled(false)
        setControllerShowTimeoutMs(0)
        installPlayerControlsVisibilitySync()
        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        applyYummySubtitleStyle()
        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        setTag(R.id.yummy_player_view_configured, true)
    }
    if (this is YummyPlayerView) {
        updateControllerViewport()
        installVideoZoomGestures(token = videoToken)
    }
}

private fun PlayerView.requestInitialPlayerFocus(
    interactive: Boolean,
    playerControlFocusToRestoreId: Int?,
) {
    if (!interactive) return
    if (isInTouchMode) return
    if (playerControlFocusToRestoreId != null) return
    if (hasFocusedPlayerControl()) return
    requestFocus()
}

private fun PlayerView.updatePictureInPictureMode(isInPictureInPicture: Boolean): Boolean {
    val previousPictureInPictureMode = tagValue<Boolean>(R.id.yummy_player_view)
    if (previousPictureInPictureMode != isInPictureInPicture) {
        setTag(R.id.yummy_player_view, isInPictureInPicture)
        applyPictureInPictureControllerMode(isInPictureInPicture)
    }
    return shouldRestoreControllerAfterPictureInPicture(
        previous = previousPictureInPictureMode,
        current = isInPictureInPicture,
    )
}

internal fun shouldRestoreControllerAfterPictureInPicture(
    previous: Boolean?,
    current: Boolean,
): Boolean = previous == true && !current

private fun PlayerView.bindPlayerInteraction(
    binding: NativeVideoPlayerRuntimeBinding,
    controllerBinding: PlayerControllerBinding,
    restoreAfterPictureInPicture: Boolean,
) {
    when {
        !binding.interactive -> {
            unbindSkipControls()
            clearTagValue(R.id.yummy_player_controller_binding)
            hidePlayerControls()
            clearFocus()
        }

        binding.isInPictureInPicture -> hidePlayerControls()
        else -> bindInteractiveController(
            controllerBinding = controllerBinding,
            playerControlFocusToRestoreId = binding.playerControlFocusToRestoreId,
            onPlayerControlFocusRestored = binding.onPlayerControlFocusRestored,
            restoreAfterPictureInPicture = restoreAfterPictureInPicture,
        )
    }
}

private fun PlayerView.bindInteractiveController(
    controllerBinding: PlayerControllerBinding,
    playerControlFocusToRestoreId: Int?,
    onPlayerControlFocusRestored: () -> Unit,
    restoreAfterPictureInPicture: Boolean,
) {
    bindYummyController(binding = controllerBinding)
    restorePlayerControlFocusWhenReady(
        controlId = playerControlFocusToRestoreId,
        onRestored = onPlayerControlFocusRestored,
    )
    if (restoreAfterPictureInPicture) {
        restoreControllerAfterPictureInPicture()
    }
}

@OptIn(UnstableApi::class)
private fun PlayerView.applyYummySubtitleStyle() {
    subtitleView?.apply {
        setApplyEmbeddedStyles(true)
        setApplyEmbeddedFontSizes(true)
        setStyle(
            CaptionStyleCompat(
                Color.WHITE,
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK,
                Typeface.DEFAULT_BOLD,
            ),
        )
    }
}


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
