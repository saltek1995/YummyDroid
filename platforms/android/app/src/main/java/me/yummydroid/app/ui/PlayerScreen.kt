package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import me.yummydroid.app.player.playbackTarget
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.InputAction
import me.yummydroid.app.NextTitleSuggestion
import me.yummydroid.app.LoadState
import me.yummydroid.app.PlaybackCheckpoint
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.PlayerEpisodeResumeChoice
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.PlayerSelection
import me.yummydroid.app.player.playerSelection
import me.yummydroid.app.data.matchingSourceKey
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.hasActiveVoiceSubscription
import me.yummydroid.app.sourceSelectionKey

// PlayerScreenRuntime
@Composable
internal fun PlayerScreen(
    state: PlayerScreenState,
    actions: PlayerScreenActions,
) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity) {
        onDispose { activity?.clearPreferredDisplayMode() }
    }
    val resumeChoicePosition = state.resumeChoicePositionMs?.takeIf { it > 0L }
    val retainedReadyPlayback = rememberRetainedReadyPlayback(state, resumeChoicePosition)
    val presentation = rememberPlayerScreenPresentation(state, retainedReadyPlayback, resumeChoicePosition)
    val dialogResumePosition = state.episodeResumeChoice?.positionMs ?: resumeChoicePosition
    PlayerDialogInputEffect(
        dialogResumePosition?.takeIf { state.interactive && !state.isInPictureInPicture },
        state.nextTitleSuggestion?.requestId?.takeIf { state.interactive },
        actions,
    )

    CompositionLocalProvider(LocalPlayerViewContent provides rememberPlayerViewContent()) {
        PlayerScreenContent(
            state = state,
            presentation = presentation,
            resumeChoicePositionMs = resumeChoicePosition,
            actions = actions,
        )
    }
}

@Composable
private fun rememberRetainedReadyPlayback(
    state: PlayerScreenState,
    resumeChoicePositionMs: Long?,
): RetainedReadyPlayback? = rememberReadyPlayback(
    state.video, state.startPositionMs, state.preferredQuality,
    (state.streamState as? LoadState.Ready)?.data,
    enabled = resumeChoicePositionMs == null,
)

@Composable
private fun rememberPlayerScreenPresentation(
    state: PlayerScreenState,
    retainedReadyPlayback: RetainedReadyPlayback?,
    resumeChoicePositionMs: Long?,
): PlayerScreenPresentation {
    val sourceSubtitleLabel = uiText(UiStringKey.HasSubtitles)
    return remember(
        state.video, state.startPositionMs, state.preferredQuality, state.allVideos,
        state.selectedGroup, state.streamState, state.forcedOfflineMode,
        retainedReadyPlayback, resumeChoicePositionMs, sourceSubtitleLabel,
    ) {
        buildPlayerScreenPresentation(
            video = state.video,
            startPositionMs = state.startPositionMs,
            preferredQuality = state.preferredQuality,
            allVideos = state.allVideos,
            selectedGroup = state.selectedGroup,
            streamState = state.streamState,
            retainedReadyPlayback = retainedReadyPlayback,
            resumeChoicePositionMs = resumeChoicePositionMs,
            forcedOfflineMode = state.forcedOfflineMode,
            sourceSubtitleLabel = sourceSubtitleLabel,
        )
    }
}

@Composable
private fun PlayerDialogInputEffect(
    resumeChoicePositionMs: Long?,
    nextTitleRequestId: Long?,
    actions: PlayerScreenActions,
) {
    val latestActions by rememberUpdatedState(actions)
    DisposableEffect(resumeChoicePositionMs, nextTitleRequestId, actions.onRegisterModalInputActionHandler) {
        if (resumeChoicePositionMs == null && nextTitleRequestId == null) {
            actions.onRegisterModalInputActionHandler(null)
        } else {
            actions.onRegisterModalInputActionHandler { action ->
                if (action != InputAction.Back) return@onRegisterModalInputActionHandler false
                if (nextTitleRequestId != null && resumeChoicePositionMs == null) latestActions.onDismissNextTitle(nextTitleRequestId)
                else latestActions.onBack()
                true
            }
        }
        onDispose { actions.onRegisterModalInputActionHandler(null) }
    }
}

// PlayerScreenModel
internal typealias RetainedReadyPlayback = me.yummydroid.app.player.ReadyPlayback<ResolvedVideoStream>

internal data class PlayerScreenPresentation(
    val playbackStream: ResolvedVideoStream?,
    val playbackVideo: VideoVariant,
    val selectedVideo: VideoVariant,
    val playbackStartPositionMs: Long,
    val playbackPreferredQuality: PreferredQuality,
    val videos: List<VideoVariant>,
    val groups: Map<String, List<VideoVariant>>,
    val selectedVoiceKey: String?,
    val sourceOptions: List<SourceOption>,
    val selectedSourceKey: String,
    val previousVideo: VideoVariant?,
    val nextVideo: VideoVariant?,
    val useRetainedPlayback: Boolean,
)

private data class PlayerSubtitleSources(
    val sourceKeys: Set<String>,
    val selectionKeys: Set<String>,
)

internal fun buildPlayerScreenPresentation(
    video: VideoVariant,
    startPositionMs: Long,
    preferredQuality: PreferredQuality,
    allVideos: List<VideoVariant>,
    selectedGroup: String?,
    streamState: LoadState<ResolvedVideoStream>,
    retainedReadyPlayback: RetainedReadyPlayback?,
    resumeChoicePositionMs: Long?,
    forcedOfflineMode: Boolean,
    sourceSubtitleLabel: String,
): PlayerScreenPresentation {
    val playback = playbackTarget(
        video, startPositionMs, preferredQuality, (streamState as? LoadState.Ready)?.data,
        retainedReadyPlayback, allowRetention = resumeChoicePositionMs == null,
    )
    val videos = resolvePlayerVideos(
        allVideos = allVideos,
        playbackVideo = playback.video,
        forcedOfflineMode = forcedOfflineMode,
    )
    val groups = videos.groupBy(VideoVariant::matchingVoiceKey)
    val selectedVoiceKey = resolvePlayerVoiceKey(videos, groups, selectedGroup, video)
    val subtitleSources = resolvePlayerSubtitleSources(playback.stream, playback.video)
    val sourceOptions = resolvePlayerSourceOptions(
        videos = videos,
        playbackVideo = video,
        selectedVoiceKey = selectedVoiceKey,
        subtitleSources = subtitleSources,
        sourceSubtitleLabel = sourceSubtitleLabel,
        forcedOfflineMode = forcedOfflineMode,
    )

    val adjacent = findAdjacentPlayerVideos(video, videos, video.groupKey)
    return PlayerScreenPresentation(
        playbackStream = playback.stream,
        playbackVideo = playback.video,
        selectedVideo = video,
        playbackStartPositionMs = playback.startPositionMs,
        playbackPreferredQuality = playback.preferredQuality,
        videos = videos,
        groups = groups,
        selectedVoiceKey = selectedVoiceKey,
        sourceOptions = sourceOptions,
        // Menus track the pending request even while the previous stream is retained.
        // Otherwise selecting that previous source is discarded as a no-op.
        selectedSourceKey = video.sourceSelectionKey,
        previousVideo = adjacent.first,
        nextVideo = adjacent.second,
        useRetainedPlayback = playback.retained,
    )
}

private fun resolvePlayerVideos(
    allVideos: List<VideoVariant>,
    playbackVideo: VideoVariant,
    forcedOfflineMode: Boolean,
): List<VideoVariant> {
    val sourceVideos = allVideos.ifEmpty { listOf(playbackVideo) }
    if (!forcedOfflineMode) return sourceVideos
    return sourceVideos.filter(VideoVariant::isOfflineAvailable)
        .ifEmpty { listOf(playbackVideo).filter(VideoVariant::isOfflineAvailable) }
}

private fun resolvePlayerVoiceKey(
    videos: List<VideoVariant>,
    groups: Map<String, List<VideoVariant>>,
    selectedGroup: String?,
    playbackVideo: VideoVariant,
): String? {
    val selectedVoice = selectedGroup
        ?.let { groupKey -> videos.firstOrNull { candidate -> candidate.groupKey == groupKey }?.matchingVoiceKey }
        ?.takeIf(groups::containsKey)
    return selectedVoice
        ?: playbackVideo.matchingVoiceKey.takeIf(groups::containsKey)
        ?: groups.keys.firstOrNull()
}

private fun resolvePlayerSubtitleSources(
    stream: ResolvedVideoStream?,
    playbackVideo: VideoVariant,
): PlayerSubtitleSources {
    if (stream == null) return PlayerSubtitleSources(emptySet(), emptySet())
    val sourceKey = playbackVideo.matchingSourceKey.takeIf {
        it.isNotBlank() && stream.hasResolvedSubtitles
    }
    val selectionKey = playbackVideo.sourceSelectionKey.takeIf {
        it.isNotBlank() && stream.hasResolvedSubtitles
    }
    val sourceKeys = stream.sourceSubtitleSourceKeys.let { keys ->
        if (stream.hasResolvedSubtitles) {
            keys
        } else {
            keys - playbackVideo.matchingSourceKey
        }
    }
    return PlayerSubtitleSources(
        sourceKeys = sourceKeys + listOfNotNull(sourceKey),
        selectionKeys = setOfNotNull(selectionKey),
    )
}

private fun resolvePlayerSourceOptions(
    videos: List<VideoVariant>,
    playbackVideo: VideoVariant,
    selectedVoiceKey: String?,
    subtitleSources: PlayerSubtitleSources,
    sourceSubtitleLabel: String,
    forcedOfflineMode: Boolean,
): List<SourceOption> {
    val availableVideos = if (forcedOfflineMode) videos.filter(VideoVariant::isOfflineAvailable) else videos
    return availableVideos.sourceOptionsFor(
        currentVideo = playbackVideo,
        selectedVoiceKey = selectedVoiceKey,
        sourceSubtitleSourceKeys = subtitleSources.sourceKeys,
        sourceSubtitleSelectionKeys = subtitleSources.selectionKeys,
        sourceSubtitleLabel = sourceSubtitleLabel,
    ).filter { !forcedOfflineMode || it.video.isOfflineAvailable }
}

// PlayerScreenContent
internal data class PlayerScreenState(
    val animeTitle: String,
    val video: VideoVariant,
    val interactive: Boolean,
    val settings: AppSettings,
    val startPositionMs: Long,
    val preferredQuality: PreferredQuality,
    val allVideos: List<VideoVariant>,
    val selectedGroup: String?,
    val streamState: LoadState<ResolvedVideoStream>,
    val playbackMetadataLoading: Boolean,
    val resumeChoicePositionMs: Long?,
    val playWhenReady: Boolean,
    val isInPictureInPicture: Boolean,
    val forcedOfflineMode: Boolean,
    val allowSubscriptions: Boolean,
    val canUsePictureInPicture: Boolean,
    val nextTitleSuggestion: NextTitleSuggestion? = null,
    val episodeResumeChoice: PlayerEpisodeResumeChoice? = null,
)

internal data class PlayerScreenActions(
    val onSelectGroup: (String) -> Unit,
    val onSelection: (PlayerSelection) -> Unit,
    val onChooseResumePosition: (Long) -> Unit,
    val onToggleVideoSubscription: (VideoVariant) -> Unit,
    val onRetry: () -> Unit,
    val onPlaybackFailed: (VideoVariant, Long, PlaybackFailure) -> Unit,
    val onPlaybackStarted: (VideoVariant) -> Unit,
    val onPlaybackEnded: (VideoVariant) -> Unit,
    val onPlaybackProgress: (VideoVariant, Long, Long) -> Unit,
    val onPlaybackCheckpoint: (PlaybackCheckpoint) -> Unit = {},
    val onPlaybackSeek: (VideoVariant, Long) -> Unit = { _, _ -> },
    val onPlaybackIntentChanged: (VideoVariant, Boolean) -> Unit = { _, _ -> },
    val onPlayerControlIntentChanged: (VideoVariant, Boolean) -> Unit = { _, _ -> },
    val onPlayerControlSeek: (VideoVariant, Long) -> Unit = { _, _ -> },
    val onConfirmNextTitle: (Long) -> Unit = {},
    val onDismissNextTitle: (Long) -> Unit = {},
    val onEnterPictureInPicture: () -> Unit,
    val onSettingsChange: (AppSettings) -> Unit,
    val onBack: () -> Unit,
    val onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
)

@Composable
internal fun PlayerScreenContent(
    state: PlayerScreenState,
    presentation: PlayerScreenPresentation,
    resumeChoicePositionMs: Long?,
    actions: PlayerScreenActions,
) = MediaAppearanceTheme {
    val dialogPosition = state.episodeResumeChoice?.positionMs ?: resumeChoicePositionMs
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (presentation.playbackStream != null && resumeChoicePositionMs == null) {
            Media3PlayerContent(state, presentation, actions)
        } else {
            AndroidClientPlayer(state, presentation, actions)
        }

        if (!state.interactive || state.isInPictureInPicture) return@Box
        if (dialogPosition != null) {
            PlayerResumeChoiceDialog(
                video = state.episodeResumeChoice?.video ?: state.video,
                positionMs = dialogPosition,
                onStartOver = { actions.onChooseResumePosition(0L) },
                onResume = { actions.onChooseResumePosition(dialogPosition) },
                onDismiss = actions.onBack,
            )
        } else {
            state.nextTitleSuggestion?.let { suggestion ->
                PlayerNextTitleDialog(
                    suggestion,
                    onConfirm = { actions.onConfirmNextTitle(suggestion.requestId) },
                    onDismiss = { actions.onDismissNextTitle(suggestion.requestId) },
                )
            }
        }
    }
}
@Composable
private fun Media3PlayerContent(
    state: PlayerScreenState,
    presentation: PlayerScreenPresentation,
    actions: PlayerScreenActions,
) {
    val stream = presentation.playbackStream ?: return
    fun choose(next: VideoVariant, positionMs: Long, quality: PreferredQuality = state.preferredQuality) {
        val change = presentation.selectedVideo.playerSelection(
            next, if (presentation.useRetainedPlayback) state.startPositionMs else positionMs, quality, state.playWhenReady,
        )
        actions.onSelection(change)
    }
    val binding = NativeVideoPlayerRuntimeBinding(
        stream = stream,
        animeTitle = state.animeTitle,
        currentVideo = presentation.playbackVideo,
        selectedVideo = presentation.selectedVideo,
        selectionPositionMs = state.startPositionMs.takeIf { presentation.useRetainedPlayback },
        episodeResumeChoicePending = state.episodeResumeChoice != null,
        playbackError = (state.streamState as? LoadState.Error)?.message,
        onRetry = actions.onRetry,
        onPlayerControlIntentChanged = actions.onPlayerControlIntentChanged,
        onPlayerControlSeek = actions.onPlayerControlSeek,
        interactive = state.interactive,
        settings = state.settings,
        startPositionMs = presentation.playbackStartPositionMs,
        playbackPreferredQuality = presentation.playbackPreferredQuality,
        playbackMetadataLoading = state.playbackMetadataLoading,
        playbackSelectionResolving = state.streamState == LoadState.Loading,
        playWhenReady = state.playWhenReady,
        groups = presentation.groups,
        selectedKey = presentation.selectedVoiceKey,
        sourceOptions = presentation.sourceOptions,
        selectedSourceKey = presentation.selectedSourceKey,
        previousVideo = presentation.previousVideo,
        nextVideo = presentation.nextVideo,
        allowSubscription = state.allowSubscriptions,
        subscriptionActive = presentation.hasActiveSubscription(),
        onToggleSubscription = { actions.onToggleVideoSubscription(presentation.playbackVideo) },
        onSelectGroup = { groupKey, replacement, positionMs ->
            if (replacement == null) actions.onSelectGroup(groupKey) else choose(replacement, positionMs)
        },
        onSelectSource = { source, positionMs -> choose(source, positionMs) },
        onPlayVideoAt = { next, positionMs -> choose(next, positionMs) },
        onPlayVideoAtQuality = ::choose,
        onPlaybackFailed = actions.onPlaybackFailed,
        onPlaybackStarted = actions.onPlaybackStarted,
        onPlaybackEnded = actions.onPlaybackEnded,
        onPlaybackProgress = actions.onPlaybackProgress,
        onPlaybackCheckpoint = actions.onPlaybackCheckpoint,
        onPlaybackSeek = actions.onPlaybackSeek,
        onPlaybackIntentChanged = actions.onPlaybackIntentChanged,
        canUsePictureInPicture = state.canUsePictureInPicture,
        isInPictureInPicture = state.isInPictureInPicture,
        onEnterPictureInPicture = actions.onEnterPictureInPicture,
        onSettingsChange = actions.onSettingsChange,
        onBack = actions.onBack,
        offlineMode = state.forcedOfflineMode,
        modifier = Modifier.fillMaxSize(),
    )
    NativeVideoPlayerRuntime(binding) { session, controller ->
        AndroidClientPlayer(state, presentation, actions, session, controller)
    }
}

private fun PlayerScreenPresentation.hasActiveSubscription(): Boolean =
    playbackVideo.hasActiveVoiceSubscription(videos)

// PlayerScreenSupport
internal const val SUBTITLE_OFF_KEY = "off"
