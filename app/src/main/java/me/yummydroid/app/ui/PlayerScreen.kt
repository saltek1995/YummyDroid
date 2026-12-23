package me.yummydroid.app.ui

import android.view.View
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import me.yummydroid.app.InputAction
import me.yummydroid.app.NextTitleSuggestion
import me.yummydroid.app.LoadState
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.PlayerEpisodeResumeChoice
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoSkipSegment
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.isSameSubscriptionTargetAs
import me.yummydroid.app.data.isSameEpisodeAs
import me.yummydroid.app.data.matchingSourceKey
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.normalizedSkipSegments
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.sourceSelectionKey
import me.yummydroid.app.ui.theme.YummySpacing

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
    val controlFocus = rememberPlayerControlFocusBinding(presentation.useRetainedPlayback)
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
            controlFocus = controlFocus,
        )
    }
}

@Composable
private fun rememberRetainedReadyPlayback(
    state: PlayerScreenState,
    resumeChoicePositionMs: Long?,
): RetainedReadyPlayback? {
    val readyStream = (state.streamState as? LoadState.Ready<ResolvedVideoStream>)?.data
    var retained by remember { mutableStateOf<RetainedReadyPlayback?>(null) }
    LaunchedEffect(
        readyStream,
        state.video,
        state.startPositionMs,
        state.preferredQuality,
        resumeChoicePositionMs,
    ) {
        if (readyStream != null && resumeChoicePositionMs == null) {
            retained = RetainedReadyPlayback(
                stream = readyStream,
                video = state.video,
                startPositionMs = state.startPositionMs,
                preferredQuality = state.preferredQuality,
            )
        }
    }
    return retained
}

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
private fun rememberPlayerControlFocusBinding(useRetainedPlayback: Boolean): PlayerControlFocusBinding {
    val focusState = remember { PlayerControlFocusState() }
    return PlayerControlFocusBinding(
        restoreId = focusState.restoreId,
        keepVisibleAfterReady = focusState.keepVisibleAfterReady,
        onRemember = focusState::remember,
        onRestored = focusState::restored,
        onKeepVisibleRequested = focusState::requestKeepVisibleAfterReady,
        onKeptVisible = { focusState.controlsKeptVisible(useRetainedPlayback) },
    )
}

internal class PlayerControlFocusState {
    var restoreId by mutableStateOf<Int?>(null)
        private set
    var keepVisibleAfterReady by mutableStateOf(false)
        private set

    fun remember(controlId: Int) {
        restoreId = controlId
    }

    fun restored() {
        restoreId = null
    }

    fun requestKeepVisibleAfterReady() {
        keepVisibleAfterReady = true
    }

    fun controlsKeptVisible(useRetainedPlayback: Boolean) {
        if (!useRetainedPlayback) keepVisibleAfterReady = false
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

// PlayerShellPane
internal data class PlayerShellModel(
    val animeTitle: String,
    val currentVideo: VideoVariant,
    val settings: AppSettings,
    val groups: Map<String, List<VideoVariant>>,
    val selectedKey: String?,
    val sourceOptions: List<SourceOption>,
    val selectedSourceKey: String?,
    val previousVideo: VideoVariant?,
    val nextVideo: VideoVariant?,
    val allowSubscription: Boolean,
    val subscriptionActive: Boolean,
    val canUsePictureInPicture: Boolean,
)

internal data class PlayerShellActions(
    val onToggleSubscription: () -> Unit,
    val onSelectGroup: (String, VideoVariant?) -> Unit,
    val onSelectSource: (VideoVariant) -> Unit,
    val onPlayVideo: (VideoVariant) -> Unit,
    val onRetry: () -> Unit,
    val onBack: () -> Unit,
)

@Composable
@OptIn(UnstableApi::class)
internal fun PlayerShellPane(
    model: PlayerShellModel,
    actions: PlayerShellActions,
    modifier: Modifier = Modifier,
    playerControlFocusToRestoreId: Int? = null,
    onRememberPlayerControlFocus: (Int) -> Unit = {},
    onPlayerControlFocusRestored: () -> Unit = {},
    message: String? = null,
) {
    val playerControlTexts = rememberPlayerControlTexts()
    val retryFocusRequester = rememberPlayerShellRetryFocus(message)
    val statusFocus = remember(retryFocusRequester) { PlayerShellFocusBridge(retryFocusRequester) }
    val playerView = remember { mutableStateOf<PlayerView?>(null) }
    RegisterPlayerShellInputController(
        playerView = { playerView.value },
        canInitializeFocus = message == null,
        statusFocus = statusFocus.takeIf { message != null },
    )
    Box(modifier = modifier.background(Color.Black)) {
        PlayerShellAndroidView(
            model = model,
            actions = actions,
            texts = playerControlTexts,
            showCenterControls = message == null,
            playerControlFocusToRestoreId = playerControlFocusToRestoreId,
            onRememberPlayerControlFocus = onRememberPlayerControlFocus,
            onPlayerControlFocusRestored = onPlayerControlFocusRestored,
            onPlayerViewChanged = { playerView.value = it },
        )
        PlayerShellStatus(
            message = message,
            retryFocusRequester = retryFocusRequester,
            statusFocus = statusFocus,
            controlInsets = rememberPlayerControlInsets(playerView.value),
            onRetry = actions.onRetry,
        )
    }
}

@Composable
@OptIn(UnstableApi::class)
internal fun rememberPlayerControlInsets(player: PlayerView?): Pair<Dp, Dp>? {
    var measured by remember(player) { mutableStateOf<Pair<Int, Int>?>(null) }
    val density = LocalDensity.current
    DisposableEffect(player) {
        val header = player?.findViewById<View>(R.id.yummy_player_top_bar)
        val footer = player?.findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)
        val viewport = player?.findViewById<View>(R.id.yummy_player_controls_viewport)
        fun update() {
            if (header != null && footer != null && header.measuredHeight > 0 && footer.measuredHeight > 0) {
                measured = (header.measuredHeight + (viewport?.paddingTop ?: 0)) to
                    (footer.measuredHeight + (viewport?.paddingBottom ?: 0))
            }
        }
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> update() }
        header?.addOnLayoutChangeListener(listener)
        footer?.addOnLayoutChangeListener(listener)
        update()
        onDispose {
            header?.removeOnLayoutChangeListener(listener)
            footer?.removeOnLayoutChangeListener(listener)
        }
    }
    return measured?.let { with(density) { it.first.toDp() to it.second.toDp() } }
}

@Composable
private fun RegisterPlayerShellInputController(
    playerView: () -> PlayerView?,
    canInitializeFocus: Boolean,
    statusFocus: PlayerShellFocusBridge?,
) {
    RegisterPlayerInputAdapter(canInitializeFocus, statusFocus) {
        val native = createPlayerInputController(playerView = playerView, canInitializeFocus = { canInitializeFocus })
        PlayerInputController(
            controlsVisible = native::hasVisibleControls,
            hideControls = native::hideVisibleControls,
            handle = { event ->
                statusFocus?.handle(playerView(), event) == true || native.handleInput(event)
            },
        )
    }
}

@Composable
private fun rememberPlayerShellRetryFocus(message: String?): FocusRequester {
    val focusRequester = remember { FocusRequester() }
    val inputModeManager = LocalInputModeManager.current
    UiControlEffect(
        message,
        inputModeManager.inputMode,
        operation = UiControlOperation.RestoreFocus,
        enabled = message != null && inputModeManager.inputMode != InputMode.Touch,
    ) {
        repeat(4) {
            withFrameNanos { }
            if (focusRequester.requestFocusSafely()) return@UiControlEffect
        }
    }
    return focusRequester
}

@Composable
@OptIn(UnstableApi::class)
private fun PlayerShellAndroidView(
    model: PlayerShellModel,
    actions: PlayerShellActions,
    texts: PlayerControlTexts,
    showCenterControls: Boolean,
    playerControlFocusToRestoreId: Int?,
    onRememberPlayerControlFocus: (Int) -> Unit,
    onPlayerControlFocusRestored: () -> Unit,
    onPlayerViewChanged: (PlayerView) -> Unit,
) {
    val latestActions = rememberUpdatedState(actions)
    val latestOnRememberPlayerControlFocus = rememberUpdatedState(onRememberPlayerControlFocus)
    val bindingToken = remember(model, texts, showCenterControls) { Any() }
    LocalPlayerViewContent.current(
        Modifier.fillMaxSize(),
        { view ->
            onPlayerViewChanged(view)
            if (view.tagValue<Any>(R.id.yummy_player_shell_binding) !== bindingToken) {
                view.configureShellPlayerView()
            }
            view.bindYummyShellController(
                bindingToken = bindingToken,
                animeTitle = model.animeTitle,
                currentVideo = model.currentVideo,
                settings = model.settings,
                groups = model.groups,
                selectedKey = model.selectedKey,
                sourceOptions = model.sourceOptions,
                selectedSourceKey = model.selectedSourceKey,
                previousVideo = model.previousVideo,
                nextVideo = model.nextVideo,
                allowSubscription = model.allowSubscription,
                subscriptionActive = model.subscriptionActive,
                canUsePictureInPicture = model.canUsePictureInPicture,
                showCenterControls = showCenterControls,
                texts = texts,
                onToggleSubscription = { latestActions.value.onToggleSubscription() },
                onSelectGroup = { groupKey, replacement ->
                    latestActions.value.onSelectGroup(groupKey, replacement)
                },
                onSelectSource = { source -> latestActions.value.onSelectSource(source) },
                onPlayVideo = { video -> latestActions.value.onPlayVideo(video) },
                onBack = { latestActions.value.onBack() },
                onRememberPlayerControlFocus = { controlId ->
                    latestOnRememberPlayerControlFocus.value(controlId)
                },
            )
            view.restorePlayerControlFocusWhenReady(
                controlId = playerControlFocusToRestoreId,
                onRestored = onPlayerControlFocusRestored,
            )
        },
    )
}

@OptIn(UnstableApi::class)
private fun PlayerView.configureShellPlayerView() {
    touchGestures?.cancel()
    unbindSkipControls()
    player = null
    clearTagValue(R.id.yummy_player_view_configured)
    clearTagValue(R.id.yummy_player_controller_binding)
    clearTagValue(R.id.yummy_player_view)
    useController = true
    controllerAutoShow = false
    setControllerAnimationEnabled(false)
    setControllerShowTimeoutMs(0)
    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    keepScreenOn = true
    installPlayerControlsVisibilitySync()
    showPlayerControls()
}

@Composable
internal fun BoxScope.PlayerLoadingIndicator() {
    LoadingIndicator(Modifier.align(Alignment.Center))
}

internal const val PLAYER_SHELL_ERROR_MESSAGE_TAG = "player-shell-error-message"
internal const val PLAYER_SHELL_ERROR_RETRY_TAG = "player-shell-error-retry"

@Composable
internal fun BoxScope.PlayerShellStatus(
    message: String?,
    retryFocusRequester: FocusRequester,
    statusFocus: PlayerShellFocusBridge? = null,
    controlInsets: Pair<Dp, Dp>? = null,
    onRetry: () -> Unit,
) {
    if (message == null) {
        PlayerLoadingIndicator()
        return
    }
    val messageScrollState = rememberScrollState()
    val messageScrollable = messageScrollState.canScrollBackward || messageScrollState.canScrollForward
    statusFocus?.apply {
        this.messageScrollable = messageScrollable
        canScroll = { direction ->
            when (direction) {
                PlayerFocusDirection.Up -> messageScrollState.canScrollBackward
                PlayerFocusDirection.Down -> messageScrollState.canScrollForward
                else -> false
            }
        }
    }
    Layout(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = YummySpacing.lg)
            .padding(
                top = (controlInsets?.first ?: dimensionResource(R.dimen.yummy_player_top_bar_height)) + 8.dp,
                bottom = (controlInsets?.second ?: dimensionResource(R.dimen.yummy_player_bottom_bar_height)) + 8.dp,
            ),
        content = {
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth()
                    .shellStatusFocusTarget(statusFocus, message = true)
                    .navigationScrollRegion(messageScrollState)
                    .navigationFocusTarget(enabled = messageScrollable)
                    .focusable(enabled = messageScrollable)
                    .testTag(PLAYER_SHELL_ERROR_MESSAGE_TAG),
            ) {
                val typography = MaterialTheme.typography
                val twoLines = with(LocalDensity.current) { typography.titleMedium.lineHeight.toDp() * 2 }
                Text(
                    text = message,
                    style = if (maxHeight < twoLines) typography.bodySmall else typography.titleMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().verticalScroll(messageScrollState),
                )
            }
            DialogActionButton(
                text = uiText(UiStringKey.Retry),
                primary = true,
                modifier = Modifier.shellStatusFocusTarget(statusFocus, message = false)
                    .focusRequester(retryFocusRequester).testTag(PLAYER_SHELL_ERROR_RETRY_TAG),
                onClick = onRetry,
            )
        },
    ) { children, constraints ->
        // Keep both focus targets mounted as the native controls and system bars resize.
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val retry = children[1].measure(loose)
        val gap = YummySpacing.sm.roundToPx()
        val messageSpace = height - retry.height - gap
        val inline = messageSpace < 48.dp.toPx() * fontScale && width - retry.width >= 144.dp.roundToPx()
        val body = children[0].measure(
            loose.copy(
                maxWidth = if (inline) width - retry.width - gap else width,
                maxHeight = if (inline) height else messageSpace.coerceAtLeast(0),
            ),
        )
        layout(width, height) {
            if (inline) {
                body.placeRelative(0, (height - body.height) / 2)
                retry.placeRelative(width - retry.width, (height - retry.height) / 2)
            } else {
                val y = ((messageSpace - body.height) / 2).coerceAtLeast(0)
                body.placeRelative(0, y)
                retry.placeRelative((width - retry.width) / 2, height - retry.height - y)
            }
        }
    }
}

// PlayerScreenModel
internal data class RetainedReadyPlayback(
    val stream: ResolvedVideoStream,
    val video: VideoVariant,
    val startPositionMs: Long,
    val preferredQuality: PreferredQuality,
)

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

private data class PlayerPlaybackTarget(
    val stream: ResolvedVideoStream?,
    val video: VideoVariant,
    val startPositionMs: Long,
    val preferredQuality: PreferredQuality,
    val retained: Boolean,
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
    val playback = resolvePlayerPlaybackTarget(
        requestedVideo = video,
        requestedStartPositionMs = startPositionMs,
        requestedQuality = preferredQuality,
        streamState = streamState,
        retainedReadyPlayback = retainedReadyPlayback,
        resumeChoicePositionMs = resumeChoicePositionMs,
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
private fun resolvePlayerPlaybackTarget(
    requestedVideo: VideoVariant,
    requestedStartPositionMs: Long,
    requestedQuality: PreferredQuality,
    streamState: LoadState<ResolvedVideoStream>,
    retainedReadyPlayback: RetainedReadyPlayback?,
    resumeChoicePositionMs: Long?,
): PlayerPlaybackTarget {
    val retained = shouldUseRetainedPlayback(
        requestedVideo = requestedVideo,
        streamState = streamState,
        retainedReadyPlayback = retainedReadyPlayback,
        resumeChoicePositionMs = resumeChoicePositionMs,
    )
    val readyStream = (streamState as? LoadState.Ready<ResolvedVideoStream>)?.data
    return PlayerPlaybackTarget(
        stream = readyStream ?: retainedReadyPlayback?.stream?.takeIf { retained },
        video = retainedReadyPlayback?.video?.takeIf { retained } ?: requestedVideo,
        startPositionMs = retainedReadyPlayback?.startPositionMs?.takeIf { retained }
            ?: requestedStartPositionMs,
        preferredQuality = retainedReadyPlayback?.preferredQuality?.takeIf { retained }
            ?: requestedQuality,
        retained = retained,
    )
}
private fun shouldUseRetainedPlayback(
    requestedVideo: VideoVariant,
    streamState: LoadState<ResolvedVideoStream>,
    retainedReadyPlayback: RetainedReadyPlayback?,
    resumeChoicePositionMs: Long?,
): Boolean {
    if (streamState is LoadState.Ready) return false
    if (resumeChoicePositionMs != null) return false
    return retainedReadyPlayback?.video?.animeId == requestedVideo.animeId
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

@Composable
internal fun PlayerResumeChoiceDialog(
    video: VideoVariant,
    positionMs: Long,
    onStartOver: () -> Unit,
    onResume: () -> Unit,
    onDismiss: () -> Unit,
) {
    val resumeTime = formatPlaybackTime(positionMs)
    ShelfDialog(
        icon = Icons.Default.PlayArrow,
        maxPanelWidth = 440.dp,
        scrollBody = true,
        onDismissRequest = onDismiss,
        title = { Text(uiText(UiStringKey.ContinueWatching)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
            ) {
                Text(
                    text = video.localizedEpisodeTitle(),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = "${uiText(UiStringKey.SavedPosition)}: $resumeTime",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            DialogActionButton(
                text = "${uiText(UiStringKey.Continue)} $resumeTime",
                primary = true,
                modifier = Modifier.navigationEntryFocus(preferred = true, key = video.id),
                onClick = onResume,
            )
        },
        dismissButton = {
            DialogActionButton(
                text = uiText(UiStringKey.FromStart),
                onClick = onStartOver,
            )
        },
    )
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
    val onPlayVideoAtQuality: (VideoVariant, Long, PreferredQuality) -> Unit,
    val onSelectPlaybackSource: (VideoVariant, Long) -> Unit,
    val onChooseResumePosition: (Long) -> Unit,
    val onToggleVideoSubscription: (VideoVariant) -> Unit,
    val onRetry: () -> Unit,
    val onPlaybackFailed: (VideoVariant, Long, PlaybackFailure) -> Unit,
    val onPlaybackStarted: (VideoVariant) -> Unit,
    val onPlaybackEnded: (VideoVariant) -> Unit,
    val onPlaybackProgress: (VideoVariant, Long, Long) -> Unit,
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

internal data class PlayerControlFocusBinding(
    val restoreId: Int?,
    val keepVisibleAfterReady: Boolean,
    val onRemember: (Int) -> Unit,
    val onRestored: () -> Unit,
    val onKeepVisibleRequested: () -> Unit,
    val onKeptVisible: () -> Unit,
)

@Composable
internal fun PlayerScreenContent(
    state: PlayerScreenState,
    presentation: PlayerScreenPresentation,
    resumeChoicePositionMs: Long?,
    actions: PlayerScreenActions,
    controlFocus: PlayerControlFocusBinding,
) {
    val dialogPosition = state.episodeResumeChoice?.positionMs ?: resumeChoicePositionMs
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (presentation.playbackStream != null && resumeChoicePositionMs == null) {
            ReadyPlayerContent(
                state = state,
                presentation = presentation,
                actions = actions,
                controlFocus = controlFocus,
            )
        } else {
            ShellPlayerContent(
                state = state,
                presentation = presentation,
                actions = actions,
                controlFocus = controlFocus,
            )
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
private fun ReadyPlayerContent(
    state: PlayerScreenState,
    presentation: PlayerScreenPresentation,
    actions: PlayerScreenActions,
    controlFocus: PlayerControlFocusBinding,
) {
    val stream = presentation.playbackStream ?: return
    NativeVideoPlayer(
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
            selectPlayerGroup(actions, presentation, groupKey, replacement, positionMs)
        },
        onSelectSource = { source, positionMs ->
            actions.onSelectGroup(source.groupKey)
            actions.onSelectPlaybackSource(source, positionMs)
        },
        onPlayVideoAt = { next, positionMs ->
            actions.onPlayVideoAtQuality(next, positionMs, presentation.playbackPreferredQuality)
        },
        onPlayVideoAtQuality = { next, positionMs, quality ->
            actions.onSelectGroup(next.groupKey)
            actions.onPlayVideoAtQuality(next, positionMs, quality)
        },
        onPlaybackFailed = actions.onPlaybackFailed,
        onPlaybackStarted = actions.onPlaybackStarted,
        onPlaybackEnded = actions.onPlaybackEnded,
        onPlaybackProgress = actions.onPlaybackProgress,
        onPlaybackSeek = actions.onPlaybackSeek,
        onPlaybackIntentChanged = actions.onPlaybackIntentChanged,
        canUsePictureInPicture = state.canUsePictureInPicture,
        isInPictureInPicture = state.isInPictureInPicture,
        onEnterPictureInPicture = actions.onEnterPictureInPicture,
        onSettingsChange = actions.onSettingsChange,
        onBack = actions.onBack,
        offlineMode = state.forcedOfflineMode,
        playerControlFocusToRestoreId = controlFocus.restoreId,
        keepControlsVisibleAfterReady = controlFocus.keepVisibleAfterReady,
        onRememberPlayerControlFocus = controlFocus.onRemember,
        onPlayerControlFocusRestored = controlFocus.onRestored,
        onKeepControlsVisibleAfterReadyRequested = controlFocus.onKeepVisibleRequested,
        onControlsKeptVisibleAfterReady = controlFocus.onKeptVisible,
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun ShellPlayerContent(
    state: PlayerScreenState,
    presentation: PlayerScreenPresentation,
    actions: PlayerScreenActions,
    controlFocus: PlayerControlFocusBinding,
) {
    PlayerShellPane(
        model = PlayerShellModel(
            animeTitle = state.animeTitle,
            currentVideo = presentation.selectedVideo,
            settings = state.settings,
            groups = presentation.groups,
            selectedKey = presentation.selectedVoiceKey,
            sourceOptions = presentation.sourceOptions,
            selectedSourceKey = presentation.selectedSourceKey,
            previousVideo = presentation.previousVideo,
            nextVideo = presentation.nextVideo,
            allowSubscription = state.allowSubscriptions,
            subscriptionActive = presentation.hasActiveSubscription(),
            canUsePictureInPicture = state.canUsePictureInPicture,
        ),
        actions = PlayerShellActions(
            onToggleSubscription = { actions.onToggleVideoSubscription(presentation.playbackVideo) },
            onSelectGroup = { groupKey, replacement ->
                selectPlayerGroup(
                    actions = actions,
                    presentation = presentation,
                    groupKey = groupKey,
                    replacement = replacement,
                    positionMs = presentation.playbackStartPositionMs,
                )
            },
            onSelectSource = { source ->
                actions.onSelectGroup(source.groupKey)
                actions.onSelectPlaybackSource(source, presentation.playbackStartPositionMs)
            },
            onPlayVideo = { next ->
                actions.onPlayVideoAtQuality(next, 0L, presentation.playbackPreferredQuality)
            },
            onRetry = actions.onRetry,
            onBack = actions.onBack,
        ),
        message = (state.streamState as? LoadState.Error)?.message,
        playerControlFocusToRestoreId = controlFocus.restoreId,
        onRememberPlayerControlFocus = controlFocus.onRemember,
        onPlayerControlFocusRestored = controlFocus.onRestored,
        modifier = Modifier.fillMaxSize(),
    )
}

private fun PlayerScreenPresentation.hasActiveSubscription(): Boolean {
    val targets = videos.filter { video -> video.isSameSubscriptionTargetAs(playbackVideo) }
    return targets.takeIf(List<VideoVariant>::isNotEmpty)
        ?.any(VideoVariant::subscribed)
        ?: playbackVideo.subscribed
}

private fun selectPlayerGroup(
    actions: PlayerScreenActions,
    presentation: PlayerScreenPresentation,
    groupKey: String,
    replacement: VideoVariant?,
    positionMs: Long,
) {
    if (replacement == null) {
        actions.onSelectGroup(groupKey)
        return
    }
    val sameEpisode = replacement.isSameEpisodeAs(presentation.playbackVideo)
    if (sameEpisode) actions.onSelectGroup(replacement.groupKey)
    val replacementPositionMs = if (sameEpisode) positionMs else 0L
    actions.onPlayVideoAtQuality(replacement, replacementPositionMs, presentation.playbackPreferredQuality)
}

// PlayerScreenSupport
internal const val PLAYER_CONTROLS_AUTO_HIDE_MS = 4_000L
internal const val VOICE_MENU_GROUP_ID = 19
internal const val QUALITY_MENU_GROUP_ID = 20
internal const val SPEED_MENU_GROUP_ID = 21
internal const val SUBTITLE_MENU_GROUP_ID = 22
internal const val SOURCE_MENU_GROUP_ID = 23
internal const val EPISODE_MENU_GROUP_ID = 24
internal const val SUBTITLE_OFF_KEY = "off"
internal const val PIP_ENTER_DELAY_MS = 120L
internal const val PLAYER_TIMELINE_SCRUB_COMMIT_DELAY_MS = 900L
internal const val PLAYER_TIMELINE_MANUAL_FREEZE_MS = 2_000L
internal const val PLAYER_TOUCH_FOCUS_CLEAR_DELAY_MS = 80L
internal const val PLAYER_TOUCH_FOCUS_CLEAR_WINDOW_MS = 500L
internal const val PLAYER_TIMELINE_BASE_STEP_MS = 5_000L
internal const val PLAYER_TIMELINE_MAX_STEP_DIVISOR = 20L
internal const val PLAYBACK_PROGRESS_SAVE_INTERVAL_MS = 15_000L
internal const val PLAYBACK_SEEK_BUFFER_GRACE_MS = 4_500L
internal const val PLAYBACK_BUFFER_END_IGNORE_MS = 30_000L
internal const val PLAYBACK_BUFFER_END_EPSILON_MS = 1_000L
internal const val SKIP_PROMPT_COUNTDOWN_SECONDS = 8
internal const val SKIP_PROMPT_ZERO_DISPLAY_MS = 350L
internal const val SKIP_PROMPT_MIN_REMAINING_MS = 0L

internal data class VideoZoomGestureState(
    var scale: Float = 1f,
    var offsetX: Float = 0f,
    var offsetY: Float = 0f,
)

internal data class ActiveSkipPrompt(
    val key: String,
    val segment: VideoSkipSegment,
    val dismissKeys: Set<String> = setOf(key),
    val activeStartMs: Long = segment.startMs,
    val targetEndMs: Long = segment.endMs,
    val showWhenControlsHidden: Boolean = true,
)

internal data class SkipCountdownState(
    val startedAtMs: Long,
    val deadlineMs: Long,
    var autoSkipEnabled: Boolean,
)

internal fun VideoSkipSegment.hasUsefulSkipAt(positionMs: Long): Boolean {
    return isActive(positionMs) && endMs - positionMs > SKIP_PROMPT_MIN_REMAINING_MS
}

internal fun ActiveSkipPrompt.hasUsefulSkipAt(positionMs: Long): Boolean {
    return positionMs >= activeStartMs &&
        positionMs < targetEndMs &&
        targetEndMs - positionMs > SKIP_PROMPT_MIN_REMAINING_MS
}

internal fun List<VideoSkipSegment>.skipPromptCluster(seed: VideoSkipSegment): List<VideoSkipSegment> {
    val sameKind = normalizedSkipSegments().filter { it.kind == seed.kind }
    var bounds = SkipClusterBounds(seed.startMs, seed.endMs)
    while (true) {
        val expanded = sameKind.fold(bounds) { current, candidate -> current.includeIfConnected(candidate) }
        if (expanded == bounds) {
            return sameKind.filter(bounds::isConnected).ifEmpty { listOf(seed) }
        }
        bounds = expanded
    }
}

private data class SkipClusterBounds(
    val startMs: Long,
    val endMs: Long,
) {
    fun isConnected(segment: VideoSkipSegment): Boolean {
        // Only continuous marked content can share a skip target; never bridge a gap.
        val startsBeforeClusterEnds = segment.startMs <= endMs
        val endsAfterClusterStarts = segment.endMs >= startMs
        return startsBeforeClusterEnds && endsAfterClusterStarts
    }

    fun includeIfConnected(segment: VideoSkipSegment): SkipClusterBounds {
        if (!isConnected(segment)) return this
        return SkipClusterBounds(
            startMs = minOf(startMs, segment.startMs),
            endMs = maxOf(endMs, segment.endMs),
        )
    }
}

internal fun PlayerView.dismissedSkipKeys(): MutableSet<String> {
    @Suppress("UNCHECKED_CAST")
    return tagValue<MutableSet<String>>(R.id.yummy_player_skip_dismissed_keys)
        ?: mutableSetOf<String>().also { dismissedKeys ->
            setTag(R.id.yummy_player_skip_dismissed_keys, dismissedKeys)
        }
}

@OptIn(UnstableApi::class)
internal fun PlayerView.clearActiveSkipPrompt(markDismissed: Boolean) {
    val skipOnlyMode = isSkipOnlyControllerMode()
    val prompt = tagValue<ActiveSkipPrompt>(R.id.yummy_player_active_skip_segment)
    if (markDismissed && prompt != null) {
        dismissedSkipKeys().addAll(prompt.dismissKeys)
    }
    removeTaggedRunnable(R.id.yummy_player_skip_countdown_runnable)
    clearTagValue(R.id.yummy_player_active_skip_key)
    clearTagValue(R.id.yummy_player_active_skip_segment)
    clearTagValue(R.id.yummy_player_skip_auto_cancelled)
    findViewById<View>(R.id.yummy_skip_controls)?.visibility = View.GONE
    configureSkipFocusNavigation(active = false)
    if (skipOnlyMode) {
        setSkipOnlyControllerMode(false)
        setTag(R.id.yummy_player_controls_visible, false)
        hideController()
        setPlayerControlChromeAlpha(0f)
    }
}


@Composable
internal fun PlayerNextTitleDialog(suggestion: NextTitleSuggestion, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ShelfDialog(
        icon = Icons.Default.SkipNext,
        maxPanelWidth = 440.dp,
        scrollBody = true,
        onDismissRequest = onDismiss,
        title = { Text(uiText(R.string.ui_next_title_prompt)) },
        text = { Text(suggestion.title, style = MaterialTheme.typography.titleMedium) },
        confirmButton = {
            DialogActionButton(
                uiText(R.string.ui_next_title_watch),
                primary = true,
                modifier = Modifier.navigationEntryFocus(preferred = true, key = suggestion.requestId),
                onClick = onConfirm,
            )
        },
        dismissButton = { DialogActionButton(uiText(R.string.ui_next_title_later), onClick = onDismiss) },
    )
}
