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
import me.yummydroid.app.data.VideoVariant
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
    override fun toggle() {
        if (engine?.state?.value?.phase != VideoPhase.Ended) {
            setPlaying(!intentPlaying)
            return
        }
        val current = item.value
        events.value.episodeAdvance?.cancel()
        events.value.select(current.video.playerSelection(
            current.video, 0, current.preferredQuality, intentPlaying, replay = true,
        ))
    }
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
        // A seek from EOF selects a paused position, even before the next engine event arrives.
        if (engine?.state?.value?.phase == VideoPhase.Ended) intentPlaying = false
        engine?.seekTo(target)
        events.value.seek(target)
        show()
    }
}

private fun Transport.phaseChanged(snapshot: VideoSnapshot) {
    val callbacks = events.value
    if (snapshot.phase == VideoPhase.Ended) {
        finishPlayback(snapshot.positionMs, snapshot.durationMs, callbacks.progress, callbacks.ended)
    } else {
        callbacks.episodeAdvance?.cancel()
        if (snapshot.phase == VideoPhase.Failed) callbacks.failed(snapshot.positionMs)
    }
}

private suspend fun Transport.monitor(engine: VideoEngine) {
    var lastPosition = -1L
    var previousPhase: VideoPhase? = null
    engine.state.collect { snapshot ->
        if (leaving) return@collect
        val phase = snapshot.phase
        when (phase) {
            VideoPhase.Playing -> {
                intentPlaying = true
                if (!started) {
                    started = true
                    events.value.started()
                }
            }
            VideoPhase.Paused -> {
                intentPlaying = false
                val changed = previousPhase != phase || snapshot.positionMs != lastPosition
                if (started && snapshot.durationMs > 0 && changed) {
                    lastPosition = snapshot.positionMs
                    events.value.progress(lastPosition, snapshot.durationMs)
                }
            }
            else -> Unit
        }
        if (phase != previousPhase) phaseChanged(snapshot)
        previousPhase = phase
    }
}

@Composable
private fun BindTransport(controls: Transport, events: PlayerEvents, volume: PlayerVolume, item: PlayerItem) {
    val engine = controls.engine
    val latest = controls.events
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
        controls.monitor(engine)
    }
}

// Keep D-pad selection on the two prompt actions when the transport bar is hidden.
private fun Key.isPromptKey() =
    isHorizontalNavigationKey() || this == Key.Enter || this == Key.NumPadEnter || this == Key.DirectionCenter

private fun Transport.handleKey(
    key: Key,
    wasVisible: Boolean,
    failed: Boolean,
    state: VideoSnapshot,
    volume: PlayerVolume,
    adjacent: Pair<VideoVariant?, VideoVariant?>,
    select: (VideoVariant) -> Unit,
    openMenu: (PlaybackMenu) -> Unit,
): Boolean {
    val callbacks = events.value
    show()
    when (key) {
        Key.Escape, Key.Back ->
            if (!callbacks.fullscreen && wasVisible && state.phase == VideoPhase.Playing && !failed) hide()
            else callbacks.back()
        Key.Spacebar -> toggle()
        Key.PageDown -> adjacent.second?.let(select)
        Key.PageUp -> adjacent.first?.let(select)
        Key.F, Key.F11 -> callbacks.fullScreen?.invoke()
        Key.S, Key.C -> if (engine != null && !failed) {
            openMenu(if (key == Key.S) PlaybackMenu.Speed else PlaybackMenu.Subtitles)
        }
        Key.M -> {
            if (!state.canSetVolume) return false
            volume.toggleMute(engine)
        }
        else -> {
            if (wasVisible) return false
            when (key) {
                Key.DirectionRight -> seekBy(item.value.seekMs)
                Key.DirectionLeft -> seekBy(-item.value.seekMs)
                Key.DirectionUp, Key.DirectionDown -> {
                    if (!state.canSetVolume) return false
                    volume.step(engine, if (key == Key.DirectionUp) 1 else -1)
                }
                else -> Unit // The first unhandled key just reveals the controls.
            }
        }
    }
    return true
}

private fun PlayerItem.pendingSnapshot(): VideoSnapshot {
    val pendingDuration = if (loading) (video.durationSeconds ?: 0).coerceAtLeast(0) * 1_000L else 0L
    return VideoSnapshot(
        phase = if (loading) VideoPhase.Opening else VideoPhase.Failed,
        positionMs = resumeMs,
        durationMs = pendingDuration,
        seekable = pendingDuration > 0L,
        canSetVolume = false,
    )
}

// The picker may close before focus can return. Keep its opener until the next layout frame.
private class PlayerPanel {
    val surface = FocusRequester()
    val entry = FocusRequester()
    val skipFocus = FocusRequester()
    val opener = FocusRequester()
    var picker by mutableStateOf<PlaybackMenu?>(null)
    var returnMenu by mutableStateOf<PlaybackMenu?>(null)
    var more by mutableStateOf(false)

    fun open(selected: PlaybackMenu, events: PlayerEvents) {
        if (selected == PlaybackMenu.Subtitles && events.subtitles == null) return
        returnMenu = selected
        if (selected == PlaybackMenu.Subtitles) events.subtitles?.invoke() else picker = selected
    }

    @Composable
    fun popupAnchor(): ShelfPopupAnchor? =
        if (picker != null && LocalClientInput.current.mouse) remember(picker) { ShelfPopupAnchor() } else null

    @Composable
    fun ManageFocus(
        enabled: Boolean, visible: Boolean, failed: Boolean,
        menu: PlaybackMenu?, skip: PlaybackSkipRange?, promptFocused: () -> Boolean,
    ) {
        val input = LocalClientInput.current
        val mode = LocalInputModeManager.current
        LaunchedEffect(failed, enabled) {
            val availableOnError = when (picker) {
                PlaybackMenu.Episodes, PlaybackMenu.Voices, PlaybackMenu.Sources -> true
                else -> false
            }
            if (!enabled || (failed && !availableOnError)) {
                picker = null
                returnMenu = null
            }
        }
        LaunchedEffect(visible, menu, failed, enabled, skip) {
            if (menu != null || !enabled) return@LaunchedEffect
            withFrameNanos { }
            val restore = returnMenu != null
            returnMenu = null
            when {
                visible && restore && opener.requestFocusSafely() -> Unit
                skip != null && promptFocused() -> Unit
                skip != null && input.showsFocus(mode.inputMode) && !more -> skipFocus.requestFocusSafely()
                !visible -> surface.requestFocusSafely()
                else -> entry.requestFocusSafely()
            }
        }
    }
}

@Composable
private fun SkipPrompt(
    item: PlayerItem, skip: PlaybackSkipRange, controls: Transport,
    focus: FocusRequester, running: Boolean, focused: (Boolean) -> Unit, watch: () -> Unit, watched: () -> Boolean,
) {
    // Starting partway through an opening must still leave time to choose Watch.
    var remaining by remember(skip, item.skipCountdownSeconds) { mutableIntStateOf(item.skipCountdownSeconds) }
    LaunchedEffect(skip, item.autoSkip, item.skipCountdownSeconds, running) {
        if (!item.autoSkip || !running) return@LaunchedEffect
        while (remaining > 0) {
            delay(1_000)
            remaining--
        }
        if (!watched()) controls.skip(skip)
    }
    PlayerSkipActions(remaining.takeIf { item.autoSkip }, focus, focused,
        onSkip = { controls.skip(skip) }, onWatch = watch)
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
    val state = engine?.state?.collectAsState()?.value ?: item.pendingSnapshot()
    val failed = state.phase == VideoPhase.Failed || item.error != null
    val playing = state.phase == VideoPhase.Playing
    val waiting = !failed && when (state.phase) {
        VideoPhase.Opening, VideoPhase.Buffering -> true
        VideoPhase.Paused -> item.loading
        else -> false
    }
    val panel = remember { PlayerPanel() }
    val menu = if (events.subtitlePopup != null) PlaybackMenu.Subtitles else panel.picker
    val visible = item.showControls && (controls.visible || menu != null || failed || state.phase == VideoPhase.Ended)
    fun openMenu(selected: PlaybackMenu) = panel.open(selected, events)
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
    fun select(next: VideoVariant) {
        if (next.isExternalVideo) {
            next.playerBrowserTarget(item.offlineOnly)?.let { target -> events.openBrowser?.invoke(target) }
            return
        }
        // Confirming a replacement is a new playback attempt. Cancelling still restores the opener.
        if (failed) panel.returnMenu = null
        events.select(item.selection(next, engine?.currentPositionMs() ?: state.positionMs, controls.intentPlaying))
    }
    BindTransport(controls, events, volume, item)
    val ranges = remember(item.skipSegments) { item.skipSegments.playbackSkipRanges() }
    var watched by remember(item.video.id) { mutableStateOf(emptySet<String>()) }
    val skip = if (engine != null && item.showControls && !failed && state.seekable) ranges.firstOrNull { range ->
        range.seekTarget(state.positionMs, state.durationMs) != null && range.keys.none { it in watched }
    } else null
    val anchor = events.subtitlePopup ?: panel.popupAnchor()
    var promptFocused by remember(skip) { mutableStateOf(false) }
    panel.ManageFocus(item.showControls, visible, failed, menu, skip, { promptFocused })
    val more = panel.more
    val unobstructed = menu == null && !more
    val volumeEnabled = item.showControls && !failed && state.canSetVolume && unobstructed
    val gestures = remember(events.touchGestures) { PlaybackGestures(events.touchGestures) }
    val chromeInteraction = remember { MutableInteractionSource() }
    val hovering by chromeInteraction.collectIsHoveredAsState()
    LaunchedEffect(playing, visible, controls.interaction, menu, more, gestures.touching, failed, hovering) {
        if (playing && visible && unobstructed && !failed && !gestures.touching && !hovering) {
            delay(4_000)
            controls.hide()
        }
    }
    val seekMs = item.seekMs
    val keyboard = if (item.showControls && menu == null) {
        Modifier.onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown || (promptFocused && e.key.isPromptKey())) false
            else controls.handleKey(e.key, visible, failed, state, volume, previousNext, ::select, ::openMenu)
        }
    } else Modifier
    events.host(renderedEngine) {
        val playerModifier = with(gestures) {
            Modifier.observeNavigationInput().fillMaxSize()
                .background(if (events.transparentSurface && renderedEngine != null && !failed && !waiting) Color.Transparent else Color.Black)
                .then(keyboard)
                .observe(controls, item.showControls)
                .volumeWheel(engine, volume, volumeEnabled)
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
                Modifier.matchParentSize().focusRequester(panel.surface).focusable()
                    .pointerHoverIcon(
                        if (item.showControls && !visible && unobstructed) events.hiddenCursor
                        else PointerIcon.Default,
                    )
                    .then(if (item.showControls && !events.fullscreen) events.windowDragInput else Modifier)
                    .surface(engine, controls, item.showControls && !failed, seekMs, latest)
            }
            Box(surfaceModifier)
            if (waiting) PlayerLoadingIndicator(state.bufferingPercent)
            val skipButton: (@Composable () -> Unit)? = if (skip == null) null else ({
                SkipPrompt(item, skip, controls, panel.skipFocus, playing && unobstructed,
                    focused = { promptFocused = it },
                    watch = { watched = watched + skip.keys },
                    watched = { skip.keys.any { it in watched } },
                )
            })
            if (visible || skipButton != null) {
                val targetMenu = menu ?: panel.returnMenu
                val hintsEnabled = LocalUiControlEffectsEnabled.current && unobstructed
                CompositionLocalProvider(LocalUiControlEffectsEnabled provides hintsEnabled) {
                    PlayerOverlay(
                        item, events, engine, state, controls, failed, panel.entry, previousNext, choices, queue, ranges,
                        pick = ::openMenu,
                        select = ::select,
                        skip = skipButton, showChrome = visible, more = more,
                        chromeInteraction = chromeInteraction,
                        showMore = { panel.more = it; controls.show() },
                        targetMenu = targetMenu,
                        modifier = if (targetMenu == null) Modifier else Modifier.popupAnchor(anchor).focusRequester(panel.opener),
                    )
                }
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
            if (volumeEnabled) {
                PlayerVolumeFeedback(volume)
            }
            panel.picker?.let { active ->
                CompositionLocalProvider(LocalShelfPopupAnchor provides anchor) {
                    PlaybackPicker(active, item, state, engine, choices, queue, events, controls, volume, ::select) {
                        panel.picker = null
                        controls.show()
                    }
                }
            }
        }
    }
}
