package me.yummydroid.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.yummydroid.app.R
import me.yummydroid.app.finishPlayback
import me.yummydroid.app.player.*

private const val PLAYBACK_PROGRESS_SAVE_INTERVAL_MS = 15_000L

private class Transport(
    override val engine: VideoEngine?,
    val events: State<PlayerEvents>,
    val item: State<PlayerItem>,
    override var intentPlaying: Boolean,
) : PlayerRemote {
    var started = false
    var leaving = false
        private set

    override fun saveBeforeExit() {
        if (leaving) return
        leaving = true
        val active = engine ?: return
        val last = active.state.value
        if (!started || last.phase == VideoPhase.Failed || last.phase == VideoPhase.Ended) return
        val position = active.currentPositionMs()
        if (position >= 0L && last.durationMs > 0L) {
            events.value.progress(position.coerceAtMost(last.durationMs), last.durationMs)
        }
    }

    override var visible by mutableStateOf(true)
    var interaction by mutableIntStateOf(0)
    override fun show() { visible = true; interaction++ }
    override fun hide() { visible = false }
    override fun toggle() = setPlaying(!intentPlaying)
    override fun setPlaying(play: Boolean) {
        if (engine == null && !item.value.loading) return
        events.value.episodeAdvance?.cancel()
        intentPlaying = play
        if (play) engine?.play() else engine?.pause()
        events.value.intent(play)
        show()
    }
    fun skip(range: PlaybackSkipRange) {
        val active = engine ?: return
        val snapshot = active.state.value
        if (!snapshot.seekable || snapshot.phase == VideoPhase.Failed) return
        range.seekTarget(active.currentPositionMs(), snapshot.durationMs)?.let(::seekTo)
    }
    override fun seekBy(deltaMs: Long) = seekTo((engine?.currentPositionMs() ?: item.value.resumeMs) + deltaMs)
    override fun seekTo(positionMs: Long) {
        val target = if (engine != null) {
            engine.state.value.seekTarget(positionMs) ?: return
        } else {
            if (!item.value.loading) return
            val duration = item.value.video.durationSeconds?.takeIf { it > 0 }?.times(1_000L)
            positionMs.coerceIn(0L, duration ?: Long.MAX_VALUE)
        }
        events.value.episodeAdvance?.cancel()
        engine?.seekTo(target)
        events.value.seek(target)
        show()
    }
}

@Composable
internal fun ClientPlaybackSurface(
    item: PlayerItem,
    events: PlayerEvents,
    volume: PlayerVolume,
    create: (VideoInput) -> VideoEngine,
    surface: @Composable (VideoEngine, Modifier) -> Unit,
) = key(item.input ?: item.video.id) {
    val latest = rememberUpdatedState(events)
    val renderedEngine = remember {
        item.input?.let {
            try { create(it) } catch (_: LinkageError) { null } catch (_: Exception) { null }
        }
    }
    // Keep the frame mounted, but never let the old engine drive the requested episode.
    val engine = renderedEngine.takeUnless { item.retained }
    val currentItem = rememberUpdatedState(item)
    val controls = remember(engine) { Transport(engine, latest, currentItem, item.playWhenReady) }
    LaunchedEffect(item.retained) { if (item.retained) renderedEngine?.pause() }
    DisposableEffect(renderedEngine) { onDispose { renderedEngine?.close() } }
    val pendingDuration = if (item.loading) (item.video.durationSeconds ?: 0).coerceAtLeast(0) * 1_000L else 0L
    val state = engine?.state?.collectAsState()?.value ?: VideoSnapshot(
        phase = if (item.loading) VideoPhase.Opening else VideoPhase.Failed,
        positionMs = item.resumeMs,
        durationMs = pendingDuration,
        seekable = pendingDuration > 0L,
        canSetVolume = false,
    )
    val failed = state.phase == VideoPhase.Failed || item.error != null
    val playing = state.phase == VideoPhase.Playing
    val waiting = !failed && when (state.phase) {
        VideoPhase.Opening, VideoPhase.Buffering -> true
        VideoPhase.Paused -> item.loading
        else -> false
    }
    val surfaceFocus = remember { FocusRequester() }
    val entry = remember { FocusRequester() }
    val visible = item.showControls && (controls.visible || failed || state.phase == VideoPhase.Ended)
    var menu by remember { mutableStateOf<PlaybackMenu?>(null) }
    var more by remember { mutableStateOf(false) }
    var returnFocus by remember { mutableStateOf<FocusRequester?>(null) }
    val previousNext = item.adjacent ?: remember(item.video, item.videos) {
        findAdjacentPlayerVideos(item.video, item.videos, item.video.groupKey)
    }
    val queue = remember(item.video, item.videos, item.offlineOnly) {
        playerEpisodeQueue(item.video, item.videos, offlineOnly = item.offlineOnly)
    }
    val allowExternal = !item.offlineOnly && events.openBrowser != null
    val choices = remember(item.video, item.videos, item.offlineOnly, allowExternal) {
        PlayerChoices(item.video, item.videos, item.offlineOnly, allowExternal)
    }
    fun select(next: me.yummydroid.app.data.VideoVariant) {
        if (next.isExternalVideo) {
            next.playerBrowserTarget(item.offlineOnly)?.let { target -> events.openBrowser?.invoke(target) }
            return
        }
        // Confirming a replacement is a new playback attempt. Cancelling still restores the opener.
        if (failed) returnFocus = null
        events.select(item.selection(next, engine?.currentPositionMs() ?: state.positionMs, controls.intentPlaying))
    }
    DisposableEffect(controls) {
        events.bindControls(controls)
        onDispose {
            try {
                controls.saveBeforeExit()
            } finally {
                latest.value.bindControls(null)
            }
        }
    }
    LaunchedEffect(engine) { volume.restore(engine) }
    LaunchedEffect(engine, item.playWhenReady) {
        controls.intentPlaying = item.playWhenReady
        if (item.playWhenReady) engine?.play() else engine?.pause()
    }
    LaunchedEffect(engine) {
        if (engine == null) return@LaunchedEffect
        while (!controls.leaving) {
            delay(PLAYBACK_PROGRESS_SAVE_INTERVAL_MS)
            val snapshot = engine.state.value
            if (!controls.leaving && snapshot.phase == VideoPhase.Playing) {
                latest.value.checkpoint(engine.currentPositionMs(), snapshot.durationMs)
            }
        }
    }
    LaunchedEffect(engine) {
        if (engine == null) {
            if (item.input != null && !item.retained) latest.value.failed(item.input.startMs)
            return@LaunchedEffect
        }
        var lastPosition = -1L
        var previousPhase: VideoPhase? = null
        engine.state.collect { snapshot ->
            if (controls.leaving) return@collect
            val phase = snapshot.phase
            if (phase == VideoPhase.Playing || phase == VideoPhase.Paused) controls.intentPlaying = phase == VideoPhase.Playing
            if (!controls.started && phase == VideoPhase.Playing) {
                controls.started = true
                latest.value.started()
            }
            if (controls.started && snapshot.durationMs > 0 && phase == VideoPhase.Paused &&
                (phase != previousPhase || snapshot.positionMs != lastPosition)
            ) {
                lastPosition = snapshot.positionMs
                latest.value.progress(lastPosition, snapshot.durationMs)
            }
            if (phase != previousPhase) {
                if (phase != VideoPhase.Ended) latest.value.episodeAdvance?.cancel()
                if (phase == VideoPhase.Ended) finishPlayback(
                    snapshot.positionMs, snapshot.durationMs, latest.value.progress, latest.value.ended,
                )
                if (phase == VideoPhase.Failed) latest.value.failed(snapshot.positionMs)
            }
            previousPhase = phase
        }
    }
    val ranges = remember(item.skipSegments) { item.skipSegments.playbackSkipRanges() }
    var watched by remember(item.video.id) { mutableStateOf(emptySet<String>()) }
    val skip = if (engine != null && item.showControls && !failed && state.seekable) ranges.firstOrNull { range ->
        range.seekTarget(state.positionMs, state.durationMs) != null && range.keys.none { it in watched }
    } else null
    val skipFocus = remember { FocusRequester() }
    val input = LocalClientInput.current
    val mode = LocalInputModeManager.current
    var promptFocused by remember(skip) { mutableStateOf(false) }
    LaunchedEffect(visible, menu, failed, item.showControls, skip) {
        if (menu == null && item.showControls) {
            withFrameNanos { }
            val opener = returnFocus
            returnFocus = null
            when {
                visible && opener?.requestFocusSafely() == true -> Unit
                skip != null && promptFocused -> Unit
                skip != null && input.showsFocus(mode.inputMode) && !more -> skipFocus.requestFocusSafely()
                !visible -> surfaceFocus.requestFocusSafely()
                else -> entry.requestFocusSafely()
            }
        }
    }
    val gestures = remember(events.touchGestures) { PlaybackGestures(events.touchGestures) }
    val chromeInteraction = remember { MutableInteractionSource() }
    val hovering by chromeInteraction.collectIsHoveredAsState()
    LaunchedEffect(playing, visible, controls.interaction, menu, more, gestures.touching, failed, hovering) {
        if (playing && visible && menu == null && !more && !failed && !gestures.touching && !hovering) {
            delay(4_000)
            controls.hide()
        }
    }
    val seekMs = item.seekMs
    val keyboard = Modifier.onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown || !item.showControls || menu != null) return@onPreviewKeyEvent false
        // Keep D-pad selection on the two prompt actions when the transport bar is hidden.
        if (promptFocused && (e.key.isHorizontalNavigationKey() || e.key == Key.Enter ||
                e.key == Key.NumPadEnter || e.key == Key.DirectionCenter)) return@onPreviewKeyEvent false
        val wasVisible = visible
        controls.show()
        when (e.key) {
            Key.Escape, Key.Back -> if (!events.fullscreen && wasVisible && playing && !failed) controls.hide() else events.back()
            Key.Spacebar -> controls.toggle()
            Key.DirectionRight -> if (!wasVisible) controls.seekBy(seekMs) else return@onPreviewKeyEvent false
            Key.DirectionLeft -> if (!wasVisible) controls.seekBy(-seekMs) else return@onPreviewKeyEvent false
            Key.PageDown -> previousNext.second?.let(::select)
            Key.PageUp -> previousNext.first?.let(::select)
            Key.DirectionUp, Key.DirectionDown -> {
                if (wasVisible || !state.canSetVolume) return@onPreviewKeyEvent false
                volume.step(engine, if (e.key == Key.DirectionUp) 1 else -1)
            }
            Key.M -> {
                if (!state.canSetVolume) return@onPreviewKeyEvent false
                volume.toggleMute(engine)
            }
            Key.F, Key.F11 -> events.fullScreen?.invoke()
            Key.S -> if (engine != null && !failed) menu = PlaybackMenu.Speed
            Key.C -> if (!failed && engine != null) events.subtitles?.invoke()
            else -> return@onPreviewKeyEvent !wasVisible
        }
        true
    }
    events.host(renderedEngine) {
        val playerModifier = with(gestures) {
            Modifier.observeNavigationInput().fillMaxSize()
                .background(if (events.transparentSurface && renderedEngine != null && !failed && !waiting) Color.Transparent else Color.Black)
                .then(keyboard)
                .observe(controls, item.showControls)
                .volumeWheel(engine, volume, item.showControls && !failed && state.canSetVolume && menu == null && !more)
        }
        Box(playerModifier) {
            if (renderedEngine != null) surface(renderedEngine, Modifier.fillMaxSize().graphicsLayer {
                scaleX = gestures.zoom
                scaleY = gestures.zoom
                translationX = gestures.offset.x
                translationY = gestures.offset.y
            })
            // Keep the drag target behind the controls even as mouse movement reveals them.
            val surfaceModifier = with(gestures) {
                Modifier.matchParentSize().focusRequester(surfaceFocus).focusable()
                    .pointerHoverIcon(
                        if (item.showControls && !visible && menu == null && !more) events.hiddenCursor
                        else PointerIcon.Default,
                    )
                    .then(if (item.showControls && !events.fullscreen) events.windowDragInput else Modifier)
                    .surface(engine, controls, item.showControls && !failed, seekMs, latest)
            }
            Box(surfaceModifier)
            if (waiting) PlayerLoadingIndicator(state.bufferingPercent)
            val skipButton: (@Composable () -> Unit)? = if (skip == null) null else {
                // Starting partway through an opening must still leave time to choose Watch.
                var remaining by remember(skip, item.skipCountdownSeconds) { mutableIntStateOf(item.skipCountdownSeconds) }
                LaunchedEffect(skip, item.autoSkip, item.skipCountdownSeconds, playing, menu, more) {
                    if (!item.autoSkip || !playing || menu != null || more) return@LaunchedEffect
                    while (remaining > 0) {
                        delay(1_000)
                        remaining--
                    }
                    if (skip.keys.none { it in watched }) controls.skip(skip)
                }
                ({
                    PlayerSkipActions(
                        countdown = remaining.takeIf { item.autoSkip },
                        focus = skipFocus,
                        focused = { promptFocused = it },
                        onSkip = { controls.skip(skip) },
                        onWatch = { watched = watched + skip.keys },
                    )
                })
            }
            if (visible || skipButton != null) {
                PlayerOverlay(
                    item, events, engine, state, controls, failed, entry, previousNext, choices, queue, ranges,
                    pick = { picker, opener ->
                        returnFocus = opener
                        menu = picker
                    },
                    select = ::select,
                    skip = skipButton, showChrome = visible, more = more,
                    chromeInteraction = chromeInteraction,
                    showMore = { more = it; controls.show() },
                )
            }
            gestures.feedback?.let { label ->
                Surface(
                    Modifier.align(Alignment.Center).offset(y = (-58).dp),
                    color = Color.Black.copy(alpha = .8f), shape = MaterialTheme.shapes.medium,
                ) {
                    Text(label, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = Color.White, style = MaterialTheme.typography.titleMedium)
                }
            }
            if (item.showControls && !failed && menu == null && !more && state.canSetVolume) {
                PlayerVolumeFeedback(volume)
            }
            menu?.let { active ->
                PlaybackPicker(active, item, state, engine, choices, queue, events, controls, volume, ::select) {
                    menu = null
                    controls.show()
                }
            }
        }
    }
}
