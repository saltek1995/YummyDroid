package me.yummydroid.app.ui

import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.bestSourceQualityPerHeight
import me.yummydroid.app.data.matchesPlaybackMetadataSource
import me.yummydroid.app.hasActiveVoiceSubscription
import me.yummydroid.app.player.PlaybackChangeKind
import me.yummydroid.app.player.PlayerSelection
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.yummyVoiceSwitch

/** Resolving and failed requests share the same controls as the Media3 session. */
@Composable
internal fun AndroidClientPlayer(
    state: PlayerScreenState,
    presentation: PlayerScreenPresentation,
    actions: PlayerScreenActions,
    session: NativeVideoPlayerRuntimeSession? = null,
    controller: PlayerControllerBinding? = null,
) {
    val video = presentation.playbackVideo
    val player = session?.playbackPlayer
    // Keep credentials, subtitles and provider leases in the Media3 runtime. A position
    // checkpoint, speed change or metadata refresh must not replace the input or its controls.
    // The browser and its controls stay mounted across an in-frame audio change.
    val nativeInput = if (player is YummyPlayer) null else video.id to presentation.playbackStream?.playbackLoadIdentity()
    val input = remember(video.animeId, nativeInput, player) {
        if (player == null) null else VideoInput(
            location = "video:${video.id}",
            startMs = presentation.playbackStartPositionMs.coerceAtLeast(0L),
            speed = state.settings.playerSpeed.value,
            subtitleAppearance = state.settings.subtitleAppearance,
        )
    }
    var remote by remember(input) { mutableStateOf<PlayerRemote?>(null) }
    val error = (state.streamState as? LoadState.Error)?.message
    val failed = error != null
    val currentPresentation by rememberUpdatedState(presentation)
    val currentActions by rememberUpdatedState(actions)

    var previousPip by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(state.isInPictureInPicture) {
        if (shouldRestoreControllerAfterPictureInPicture(previousPip, state.isInPictureInPicture)) remote?.show()
        previousPip = state.isInPictureInPicture
    }
    val navigation = LocalClientInput.current
    RegisterPlayerInputAdapter(input, state.isInPictureInPicture, failed, navigation) {
        androidPlayerInput({ remote }, state.isInPictureInPicture, failed, navigation::navigationKeyUsed) {
            currentActions.onPlayerControlIntentChanged(currentPresentation.selectedVideo, true)
            currentActions.onRetry()
        }
    }

    ClientVideoPlayer(
        item = androidPlayerItem(state, presentation, session, controller, input, error),
        events = androidPlayerEvents(state, presentation, actions, session, controller, input) { remote = it },
        create = { AndroidMedia3Engine(checkNotNull(player)) },
        surface = { engine, modifier ->
            if (session != null && controller != null) {
                AndroidMedia3Surface(engine as AndroidMedia3Engine, session, controller, modifier)
            }
        },
    )
}

@Composable
private fun androidPlayerItem(
    state: PlayerScreenState,
    presentation: PlayerScreenPresentation,
    session: NativeVideoPlayerRuntimeSession?,
    controller: PlayerControllerBinding?,
    input: VideoInput?,
    error: String?,
): PlayerItem {
    val selected = presentation.selectedVideo
    val remoteCast = controller?.isRemotePlayback == true
    val frame = (session?.playbackPlayer as? YummyPlayer)?.takeUnless { presentation.useRetainedPlayback }
    val offeredVideos = remember(presentation.videos, remoteCast) {
        if (remoteCast) presentation.videos.castVariants() else presentation.videos
    }
    val qualities = remember(controller?.qualityOptions, state.forcedOfflineMode, presentation.useRetainedPlayback) {
        if (state.forcedOfflineMode || presentation.useRetainedPlayback) emptyList()
        else controller?.qualityOptions?.filterNot { it.key.startsWith("local:") }
            ?.map { SourceQuality(it.height, it.bitrate) }?.bestSourceQualityPerHeight().orEmpty()
    }
    return PlayerItem(
        title = state.animeTitle,
        video = if (presentation.useRetainedPlayback) selected else controller?.currentVideo ?: selected,
        videos = offeredVideos,
        input = input,
        resumeMs = state.startPositionMs.coerceAtLeast(0L),
        retained = presentation.useRetainedPlayback,
        loading = state.isLoadingVideo(session),
        preferredQuality = frame?.preferredQuality ?: state.preferredQuality,
        resolvedHeight = presentation.resolvedPlaybackHeight(frame, controller),
        qualities = qualities,
        seekSeconds = state.settings.seekSeconds,
        offlineOnly = state.forcedOfflineMode,
        showControls = state.interactive && !state.isInPictureInPicture,
        playWhenReady = state.playWhenReady && state.episodeResumeChoice == null,
        autoSkip = state.settings.skipOpeningsAndEndings && !remoteCast,
        skipCountdownSeconds = state.settings.skipCountdownSeconds,
        showSkipTimelineMarkers = state.settings.showSkipTimelineMarkers,
        error = error,
    )
}

private fun PlayerScreenPresentation.resolvedPlaybackHeight(
    frame: YummyPlayer?,
    controller: PlayerControllerBinding?,
): Int? {
    if (useRetainedPlayback) return null
    val resolved = playbackStream?.selectedVideoHeight
    return if (frame != null) frame.currentHeight.takeIf { it > 0 } ?: resolved
    else resolved ?: controller?.selectedTrackHeight()
}

private fun PlayerControllerBinding.selectedTrackHeight(): Int? {
    if (selectionPending || !currentVideo.matchesPlaybackMetadataSource(selectedVideo)) return null
    // A native master may omit its resolved height. A catalog label alone does not confirm a track.
    return qualityOptions.firstOrNull { option ->
        option.height > 0 && !option.key.startsWith("local:") && option.matchesSelectedQualityKey(selectedQualityKey) &&
            (option.group != null || isRemotePlayback || playbackPlayer.videoSize.height == option.height)
    }?.height
}

private fun PlayerScreenState.isLoadingVideo(session: NativeVideoPlayerRuntimeSession?) =
    shouldShowNativePlayerLoading(
        resolving = streamState == LoadState.Loading || resumeChoicePositionMs != null,
        selectionPending = session?.selectionLoading?.value == true,
        castConnectionPending = session?.castSession?.connectionPending?.value == true,
    ) || session?.displayModePlayer?.preparingDisplay == true

@Composable
private fun androidPlayerEvents(
    state: PlayerScreenState,
    presentation: PlayerScreenPresentation,
    actions: PlayerScreenActions,
    session: NativeVideoPlayerRuntimeSession?,
    controller: PlayerControllerBinding?,
    input: VideoInput?,
    bindControls: (PlayerRemote?) -> Unit,
): PlayerEvents {
    val context = LocalContext.current
    val siteError = uiText(UiStringKey.CouldNotOpenTheSite)
    val video = presentation.playbackVideo
    val selected = presentation.selectedVideo
    val subtitles = if (session != null && controller != null) {
        rememberSubtitleTools(controller, session.playerView.value, state.forcedOfflineMode)
    } else null
    return PlayerEvents(
        hiddenCursor = remember(context) {
            PointerIcon(android.view.PointerIcon.getSystemIcon(context, android.view.PointerIcon.TYPE_NULL))
        },
        back = actions.onBack,
        touchGestures = true,
        cutouts = windowCutouts(),
        bindControls = bindControls,
        retry = actions.onRetry,
        select = { change -> actions.selectVideo(change, session, presentation) },
        // Media3 owns lifecycle and end events even in Cast/PiP. Read its active item at each shared tick.
        checkpoint = { _, _ -> if (session?.playbackPlayer?.isPlaying == true) session.reportProgress() },
        progress = { _, _ -> },
        ended = {},
        seek = { actions.onPlayerControlSeek(selected, it) },
        intent = { actions.onPlayerControlIntentChanged(selected, it) },
        speed = { actions.onSettingsChange(state.settings.copy(playerSpeed = it)) },
        subtitles = subtitles?.open,
        subtitlePopup = subtitles?.anchor,
        pictureInPicture = actions.onEnterPictureInPicture.takeIf {
            input != null && state.canUsePictureInPicture && controller?.isRemotePlayback != true
        },
        openBrowser = { target ->
            if (openExternalUrl(context, target.url, siteError, excludeApp = target.isTitle)) {
                controller?.onExternalOpened?.invoke()
            }
        },
        platformActions = {
            androidPlayerActions(
                state, video.hasActiveVoiceSubscription(presentation.videos),
                { actions.onToggleVideoSubscription(video) }, controller,
            )
        },
    )
}

private fun PlayerScreenActions.selectVideo(
    change: PlayerSelection,
    session: NativeVideoPlayerRuntimeSession?,
    presentation: PlayerScreenPresentation,
) {
    val frame = session?.player as? YummyPlayer
    if (frame != null && !frame.hasEnded && selectInFrame(frame, change, presentation)) return
    session?.playbackActions?.pauseForSelection()
    onSelection(change)
}

// A rejected command belongs to an outdated frame and must not reopen that video.
private fun PlayerScreenActions.selectInFrame(
    frame: YummyPlayer, change: PlayerSelection, presentation: PlayerScreenPresentation,
): Boolean {
    if (presentation.useRetainedPlayback || change.video.isOfflineAvailable) return false
    val stream = presentation.playbackStream ?: return false
    if (change.kind == PlaybackChangeKind.Quality) {
        if (onFrameSelection(change, stream.playbackGeneration)) frame.selectQuality(change.quality)
        return true
    }
    val studio = yummyVoiceSwitch(presentation.playbackVideo, stream.url, change) ?: return false
    if (stream.playbackGeneration <= 0 || !frame.canSelectAudio) return false
    if (onFrameSelection(change, stream.playbackGeneration)) frame.selectAudio(change.video, studio)
    return true
}

private val promptActions = setOf(InputAction.Left, InputAction.Right, InputAction.Confirm)

// Ended and error actions stay on screen even after the transport has auto-hidden.
private val PlayerRemote.controlsPinned get() = engine?.state?.value?.phase?.pinsPlayerControls == true
private val PlayerRemote.canDismissControls get() = visible && !controlsPinned

private fun PlayerRemote.revealForNavigation(action: InputAction, onNavigation: () -> Unit): Boolean {
    if (controlsPinned || visible) return false
    // A focused skip/watch prompt can outlive the transport bar.
    if (promptFocused && action in promptActions) return false
    onNavigation()
    show()
    return true
}

internal fun androidPlayerInput(
    remote: () -> PlayerRemote?,
    pip: Boolean,
    failed: Boolean,
    onNavigation: () -> Unit = {},
    retry: () -> Unit,
) = PlayerInputController(
    controlsVisible = { !pip && !failed && remote()?.canDismissControls == true },
    hideControls = {
        val active = remote()?.takeIf { !pip && !failed && it.canDismissControls }
        active?.cancelAutoSkip()
        active?.hide()
        active != null
    },
    handle = handle@{ event ->
        val active = remote()?.takeUnless { pip } ?: return@handle false
        // Media keys and the first press with hidden controls may never reach Compose.
        active.cancelAutoSkip()
        when (event.action) {
            InputAction.Play -> if (failed) retry() else active.setPlaying(true)
            InputAction.Pause -> active.setPlaying(false)
            InputAction.PlayPause -> if (failed) retry() else active.toggle()
            InputAction.Left, InputAction.Right, InputAction.Up, InputAction.Down, InputAction.Confirm ->
                return@handle !failed && active.revealForNavigation(event.action, onNavigation)
            else -> return@handle false
        }
        true
    },
)
