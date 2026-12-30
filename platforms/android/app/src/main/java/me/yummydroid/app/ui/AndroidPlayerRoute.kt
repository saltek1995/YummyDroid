package me.yummydroid.app.ui

import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.Player
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.bestSourceQualityPerHeight
import me.yummydroid.app.hasActiveVoiceSubscription
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.PlaybackChangeKind

/** Resolving and failed requests share the same controls as the Media3 session. */
@Composable
internal fun AndroidClientPlayer(
    state: PlayerScreenState,
    presentation: PlayerScreenPresentation,
    actions: PlayerScreenActions,
    session: NativeVideoPlayerRuntimeSession? = null,
    controller: PlayerControllerBinding? = null,
) {
    val context = LocalContext.current
    val video = presentation.playbackVideo
    val selected = presentation.selectedVideo
    val remoteCast = controller?.isRemotePlayback == true
    val player = session?.playbackPlayer
    val offeredVideos = remember(presentation.videos, remoteCast) {
        if (remoteCast) presentation.videos.castVariants() else presentation.videos
    }
    // Keep credentials, subtitles and provider leases in the Media3 runtime. A position
    // checkpoint, speed change or metadata refresh must not replace the input or its controls.
    val input = remember(video.animeId, video.id, presentation.playbackStream?.playbackLoadIdentity(), player) {
        if (player == null) null else VideoInput(
            location = "video:${video.id}",
            startMs = presentation.playbackStartPositionMs.coerceAtLeast(0L),
            speed = state.settings.playerSpeed.value,
            subtitleAppearance = state.settings.subtitleAppearance,
        )
    }
    var remote by remember(input) { mutableStateOf<PlayerRemote?>(null) }
    val error = (state.streamState as? LoadState.Error)?.message
    val siteError = uiText(UiStringKey.CouldNotOpenTheSite)
    val failed = error != null
    val currentPresentation by rememberUpdatedState(presentation)
    val currentActions by rememberUpdatedState(actions)
    val qualities = remember(controller?.qualityOptions, state.forcedOfflineMode, presentation.useRetainedPlayback) {
        if (state.forcedOfflineMode || presentation.useRetainedPlayback) emptyList()
        else controller?.qualityOptions?.filterNot { it.key.startsWith("local:") }
            ?.map { SourceQuality(it.height, it.bitrate) }?.bestSourceQualityPerHeight().orEmpty()
    }

    var previousPip by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(state.isInPictureInPicture) {
        if (shouldRestoreControllerAfterPictureInPicture(previousPip, state.isInPictureInPicture)) remote?.show()
        previousPip = state.isInPictureInPicture
    }
    RegisterPlayerInputAdapter(input, state.isInPictureInPicture, failed) {
        androidPlayerInput({ remote }, state.isInPictureInPicture, failed) {
            currentActions.onPlayerControlIntentChanged(currentPresentation.selectedVideo, true)
            currentActions.onRetry()
        }
    }

    ClientVideoPlayer(
        item = PlayerItem(
            title = state.animeTitle,
            video = if (presentation.useRetainedPlayback) selected else controller?.currentVideo ?: selected,
            videos = offeredVideos,
            input = input,
            resumeMs = state.startPositionMs.coerceAtLeast(0L),
            retained = presentation.useRetainedPlayback,
            loading = shouldShowNativePlayerLoading(
                resolving = state.streamState == LoadState.Loading || state.resumeChoicePositionMs != null,
                selectionPending = session?.selectionLoading?.value == true,
                castConnectionPending = session?.castSession?.connectionPending?.value == true,
            ) || session?.displayModePlayer?.preparingDisplay == true,
            preferredQuality = state.preferredQuality,
            qualities = qualities,
            seekSeconds = state.settings.seekSeconds,
            offlineOnly = state.forcedOfflineMode,
            showControls = state.interactive && !state.isInPictureInPicture,
            playWhenReady = state.playWhenReady && state.episodeResumeChoice == null,
            autoSkip = state.settings.skipOpeningsAndEndings && !remoteCast,
            skipCountdownSeconds = state.settings.skipCountdownSeconds,
            showSkipTimelineMarkers = state.settings.showSkipTimelineMarkers,
            error = error,
        ),
        events = PlayerEvents(
            hiddenCursor = remember(context) {
                PointerIcon(android.view.PointerIcon.getSystemIcon(context, android.view.PointerIcon.TYPE_NULL))
            },
            back = actions.onBack,
            touchGestures = true,
            cutouts = windowCutouts(),
            bindControls = { remote = it },
            retry = actions.onRetry,
            select = { change ->
                if (change.kind == PlaybackChangeKind.Quality && !change.video.isOfflineAvailable && session?.player is YummyPlayer &&
                    !presentation.useRetainedPlayback && session.playbackPlayer.playbackState != Player.STATE_ENDED
                ) {
                    session.player.selectQuality(change.quality)
                } else {
                    session?.playbackActions?.pauseForSelection()
                    actions.onSelection(change)
                }
            },
            // Media3 owns lifecycle and end events even in Cast/PiP. Read its active item at each shared tick.
            checkpoint = { _, _ -> if (session?.playbackPlayer?.isPlaying == true) session.reportProgress() },
            progress = { _, _ -> },
            ended = {},
            seek = { actions.onPlayerControlSeek(selected, it) },
            intent = { actions.onPlayerControlIntentChanged(selected, it) },
            speed = { actions.onSettingsChange(state.settings.copy(playerSpeed = it)) },
            subtitles = if (session != null && controller != null) {
                rememberSubtitleTools(controller, session.playerView.value, state.forcedOfflineMode)
            } else null,
            pictureInPicture = actions.onEnterPictureInPicture.takeIf {
                input != null && state.canUsePictureInPicture && !remoteCast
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
        ),
        create = { AndroidMedia3Engine(checkNotNull(player)) },
        surface = { engine, modifier ->
            if (session != null && controller != null) {
                AndroidMedia3Surface(engine as AndroidMedia3Engine, session, controller, modifier)
            }
        },
    )
}

internal fun androidPlayerInput(
    remote: () -> PlayerRemote?,
    pip: Boolean,
    failed: Boolean,
    retry: () -> Unit,
) = PlayerInputController(
    controlsVisible = { !pip && !failed && remote()?.visible == true },
    hideControls = {
        val active = remote()?.takeIf { !pip && !failed && it.visible }
        active?.hide()
        active != null
    },
    handle = handle@{ event ->
        val active = remote()?.takeUnless { pip } ?: return@handle false
        when (event.action) {
            InputAction.Play -> if (failed) retry() else active.setPlaying(true)
            InputAction.Pause -> active.setPlaying(false)
            InputAction.PlayPause -> if (failed) retry() else active.toggle()
            InputAction.Left, InputAction.Right, InputAction.Up, InputAction.Down, InputAction.Confirm -> {
                // Once visible, Compose handles focus traversal and activation on the actual child.
                if (active.visible) return@handle false
                active.show()
            }
            else -> return@handle false
        }
        true
    },
)
