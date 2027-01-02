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
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.finishPlayback
import me.yummydroid.app.player.*

private const val PLAYBACK_PROGRESS_SAVE_INTERVAL_MS = 15_000L

private class Transport(
    override val engine: VideoEngine?,
    val events: State<PlayerEvents>,
    val item: State<PlayerItem>,
    override var intentPlaying: Boolean,
    private val promptHasFocus: () -> Boolean,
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
        if (last.hasProgress(position)) {
            val elapsed = if (last.durationMs > 0L) position.coerceAtMost(last.durationMs) else position
            events.value.progress(elapsed, last.durationMs)
        }
    }

    override var visible by mutableStateOf(true)
    override val promptFocused get() = promptHasFocus()
    var cancelCountdown: (() -> Unit)? = null
    override fun cancelAutoSkip() { cancelCountdown?.invoke() }
    var interaction by mutableIntStateOf(0)
    // Revealing the bar with a shortcut must not turn its repeats into focus traversal.
    var adjustingWithArrows = false
    override fun show() {
        adjustingWithArrows = false
        visible = true
        interaction++
    }
    override fun hide() {
        adjustingWithArrows = false
        visible = false
    }
    private val ended get() = engine?.state?.value?.phase == VideoPhase.Ended

    override fun toggle() {
        cancelAutoSkip()
        setPlaying(ended || !intentPlaying)
    }

    override fun setPlaying(play: Boolean) {
        if (engine == null && !item.value.loading) return
        val callbacks = events.value
        callbacks.episodeAdvance?.cancel()
        if (play && ended) {
            val current = item.value
            callbacks.select(current.video.playerSelection(
                current.video, 0, current.preferredQuality, intentPlaying, replay = true,
            ))
            return
        }
        intentPlaying = play
        if (play) engine?.play() else engine?.pause()
        callbacks.intent(play)
        show()
    }
    fun skip(range: PlaybackSkipRange) {
        val active = engine ?: return
        val snapshot = active.state.value
        if (!snapshot.seekable || snapshot.phase == VideoPhase.Failed) return
        range.seekTarget(active.currentPositionMs(), snapshot.durationMs)?.let(::seekTo)
    }
    override fun seekBy(deltaMs: Long) {
        cancelAutoSkip()
        seekTo((engine?.currentPositionMs() ?: item.value.resumeMs) + deltaMs)
    }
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
        if (ended) intentPlaying = false
        engine?.seekTo(target)
        events.value.seek(target)
        show()
    }
}

// A missing length still permits a local checkpoint. An empty timeline must not reset history.
private fun VideoSnapshot.hasProgress(position: Long = positionMs): Boolean =
    position > 0L || (position == 0L && durationMs > 0L)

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
                if (started && changed && snapshot.hasProgress()) {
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

private suspend fun Transport.saveCheckpoints() {
    val active = engine ?: return
    while (!leaving) {
        delay(PLAYBACK_PROGRESS_SAVE_INTERVAL_MS)
        val snapshot = active.state.value
        if (!leaving && snapshot.phase == VideoPhase.Playing) {
            events.value.checkpoint(active.currentPositionMs(), snapshot.durationMs)
        }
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
    LaunchedEffect(engine) { controls.saveCheckpoints() }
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

private fun PlaybackFrame.handleKey(key: Key, adjacent: Pair<VideoVariant?, VideoVariant?>): Boolean {
    val callbacks = controls.events.value
    val shortcuts = !visible || (controls.adjustingWithArrows && unobstructed && !pinned)
    controls.show()
    when (key) {
        Key.Escape, Key.Back ->
            if (!callbacks.fullscreen && canHideControls) controls.hide()
            else callbacks.back()
        Key.Spacebar, Key.K -> controls.toggle()
        Key.PageDown -> adjacent.second?.let(::select)
        Key.PageUp -> adjacent.first?.let(::select)
        Key.F, Key.F11 -> callbacks.fullScreen?.invoke()
        Key.S, Key.C -> if (engine != null && !failed) {
            openMenu(if (key == Key.S) PlaybackMenu.Speed else PlaybackMenu.Subtitles)
        }
        Key.M -> {
            if (!state.canSetVolume) return false
            volume.toggleMute(engine)
        }
        else -> return shortcuts && handleArrowShortcut(key)
    }
    return true
}

private fun PlaybackFrame.handleArrowShortcut(key: Key): Boolean {
    when (key) {
        Key.DirectionRight -> controls.seekBy(item.seekMs)
        Key.DirectionLeft -> controls.seekBy(-item.seekMs)
        Key.DirectionUp, Key.DirectionDown -> {
            if (!state.canSetVolume) return false
            volume.step(engine, if (key == Key.DirectionUp) 1 else -1)
        }
        else -> return !visible // Once revealed, Tab and Enter belong to the focused control.
    }
    controls.adjustingWithArrows = true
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
    var promptFocused = false
    val opener = FocusRequester()
    var picker by mutableStateOf<PlaybackMenu?>(null)
    var returnMenu by mutableStateOf<PlaybackMenu?>(null)
    var more by mutableStateOf(false)
    private var chromeFocused = false
    private var focusLoss by mutableIntStateOf(0)

    val chromeFocus = Modifier.onFocusChanged {
        if (chromeFocused && !it.hasFocus) focusLoss++
        chromeFocused = it.hasFocus
    }.focusGroup()

    fun open(selected: PlaybackMenu, events: PlayerEvents) {
        if (selected == PlaybackMenu.Subtitles && events.subtitles == null) return
        returnMenu = selected
        if (selected == PlaybackMenu.Subtitles) events.subtitles?.invoke() else picker = selected
    }

    @Composable
    fun popupAnchor(): ShelfPopupAnchor? =
        picker?.let { remember(it) { ShelfPopupAnchor() } }

    private fun dismissUnavailablePicker(enabled: Boolean, failed: Boolean) {
        if (!enabled || failed) more = false
        val availableOnError = when (picker) {
            PlaybackMenu.Episodes, PlaybackMenu.Voices, PlaybackMenu.Sources -> true
            else -> false
        }
        if (!enabled || (failed && !availableOnError)) {
            picker = null
            returnMenu = null
        }
    }

    private fun menusClosed() = picker == null && !more

    private fun restoreOpener(visible: Boolean) = visible && returnMenu != null && opener.requestFocusSafely()

    private fun restoreFocus(visible: Boolean, failed: Boolean, hasPrompt: Boolean, keyboard: Boolean): Boolean {
        if (restoreOpener(visible)) return true
        if (hasPrompt) {
            if (promptFocused) return true
            if (keyboard) return skipFocus.requestFocusSafely()
        }
        if (!visible) return surface.requestFocusSafely()
        if (failed) return entry.requestFocusSafely()
        return chromeFocused || entry.requestFocusSafely()
    }

    @Composable
    fun ManageFocus(
        enabled: Boolean, visible: Boolean, failed: Boolean, fullscreen: Boolean,
        menu: PlaybackMenu?, skip: PlaybackSkipRange?,
    ) {
        val input = LocalClientInput.current
        val mode = LocalInputModeManager.current
        LaunchedEffect(failed, enabled) { dismissUnavailablePicker(enabled, failed) }
        if (!enabled || !LocalUiControlEffectsEnabled.current) return
        if (menu != null || more) return
        // A dismissed popup can return its opener before the window focus notification arrives.
        if (returnMenu == null && !input.windowOwnsInput()) return
        // A stream update can remove a focused action without ever hiding the controls.
        LaunchedEffect(visible, failed, skip, fullscreen, focusLoss) {
            restoreBrowseFocusAfterLayout(attempts = 3, active = ::menusClosed) {
                restoreFocus(visible, failed, skip != null, input.showsFocus(mode.inputMode))
            }
            if (menusClosed()) returnMenu = null
        }
    }
}

// A manual action cancels only the countdown. Watch also dismisses the two buttons.
private class SkipDecisions {
    var watched by mutableStateOf(emptySet<String>())
    private var cancelled by mutableStateOf(emptySet<String>())

    fun cancel(skip: PlaybackSkipRange) { cancelled = cancelled + skip.keys }
    fun automatic(skip: PlaybackSkipRange) = skip.keys.none { it in cancelled || it in watched }
}

@Composable
private fun SkipPrompt(
    item: PlayerItem, skip: PlaybackSkipRange, controls: Transport,
    panel: PlayerPanel, running: Boolean, decisions: SkipDecisions,
) {
    DisposableEffect(panel) { onDispose { panel.promptFocused = false } }
    val automatic = item.autoSkip && decisions.automatic(skip)
    DisposableEffect(controls, skip, decisions, automatic) {
        if (automatic) controls.cancelCountdown = { decisions.cancel(skip) }
        onDispose { controls.cancelCountdown = null }
    }
    // Starting partway through an opening must still leave time to choose Watch.
    var remaining by remember(controls, skip, item.skipCountdownSeconds) { mutableIntStateOf(item.skipCountdownSeconds) }
    LaunchedEffect(controls, skip, decisions, automatic, item.skipCountdownSeconds, running) {
        if (!automatic || !running) return@LaunchedEffect
        while (remaining > 0) {
            delay(1_000)
            remaining--
        }
        if (decisions.automatic(skip)) controls.skip(skip)
    }
    PlayerSkipActions(remaining.takeIf { automatic }, panel.skipFocus, { panel.promptFocused = it },
        onSkip = { controls.skip(skip) }, onWatch = { decisions.watched = decisions.watched + skip.keys })
}

// The same snapshot drives the keyboard, gestures, controls and pickers for this composition.
private class PlaybackFrame(
    val item: PlayerItem,
    val events: PlayerEvents,
    val controls: Transport,
    val state: VideoSnapshot,
    val panel: PlayerPanel,
    val volume: PlayerVolume,
    val renderedEngine: VideoEngine?,
) {
    val engine = controls.engine
    val failed = state.phase == VideoPhase.Failed || item.error != null
    val playing = state.phase == VideoPhase.Playing
    val waiting = !failed && when (state.phase) {
        VideoPhase.Opening, VideoPhase.Buffering -> true
        VideoPhase.Paused -> item.loading
        else -> false
    }
    val menu = if (events.subtitlePopup != null) PlaybackMenu.Subtitles else panel.picker
    val pinned = item.error != null || state.phase.pinsPlayerControls
    val visible = item.showControls && (controls.visible || menu != null || pinned)
    val canHideControls = visible && playing && !failed
    val more = panel.more
    val unobstructed = menu == null && !more
    val controlsEnabled = item.showControls && !failed
    val volumeEnabled = controlsEnabled && state.canSetVolume && unobstructed
    val cursor get() = if (item.showControls && !visible && unobstructed) events.hiddenCursor else PointerIcon.Default
    val windowDrag get() = if (item.showControls && !events.fullscreen) events.windowDragInput else Modifier

    fun openMenu(selected: PlaybackMenu) {
        controls.cancelAutoSkip()
        controls.adjustingWithArrows = false
        panel.open(selected, events)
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

    fun activeSkip(ranges: List<PlaybackSkipRange>, watched: Set<String>): PlaybackSkipRange? {
        if (engine == null || !controlsEnabled || !state.seekable) return null
        return ranges.firstOrNull { range ->
            range.seekTarget(state.positionMs, state.durationMs) != null && range.keys.none { it in watched }
        }
    }

    fun Modifier.playbackKeys(adjacent: Pair<VideoVariant?, VideoVariant?>): Modifier {
        if (!item.showControls || !unobstructed) return this
        return onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            controls.cancelAutoSkip()
            if (panel.promptFocused && e.key.isPromptKey()) false
            else handleKey(e.key, adjacent)
        }
    }

    fun Modifier.playerSurface(gestures: PlaybackGestures, keyboard: Modifier): Modifier {
        val transparent = events.transparentSurface && renderedEngine != null && !failed && state.embeddedFrameReady
        return with(gestures) {
            this@playerSurface.observeNavigationInput().fillMaxSize()
                .background(if (transparent) Color.Transparent else Color.Black)
                .then(keyboard)
                .observe(controls, item.showControls)
                .volumeWheel(engine, volume, volumeEnabled)
        }
    }
}

private class PlaybackOptions(
    val adjacent: Pair<VideoVariant?, VideoVariant?>,
    val queue: ClientEpisodeQueue<VideoVariant>,
    val choices: PlayerChoices,
    val ranges: List<PlaybackSkipRange>,
)

@Composable
private fun PlaybackFrame.rememberPlaybackOptions(): PlaybackOptions {
    val adjacent = item.adjacent ?: remember(item.video, item.videos) {
        findAdjacentPlayerVideos(item.video, item.videos, item.video.groupKey)
    }
    val queue = remember(item.video, item.videos, item.offlineOnly) {
        playerEpisodeQueue(item.video, item.videos, offlineOnly = item.offlineOnly)
    }
    val allowExternal = !item.offlineOnly && events.openBrowser != null
    val choices = remember(item.video, item.videos, item.offlineOnly, allowExternal) {
        PlayerChoices(item.video, item.videos, item.offlineOnly, allowExternal)
    }
    val ranges = remember(item.skipSegments) { item.skipSegments.playbackSkipRanges() }
    return PlaybackOptions(adjacent, queue, choices, ranges)
}

@Composable
private fun PlaybackFrame.AutoHideChrome(gestures: PlaybackGestures, interaction: MutableInteractionSource) {
    val hovering by interaction.collectIsHoveredAsState()
    LaunchedEffect(controls, playing, visible, controls.interaction, menu, more, gestures.touching, failed, hovering) {
        val interacting = gestures.touching || hovering
        if (canHideControls && unobstructed && !interacting) {
            delay(4_000)
            controls.hide()
        }
    }
}

@Composable
private fun BoxScope.VideoLayer(
    frame: PlaybackFrame,
    gestures: PlaybackGestures,
    surface: @Composable (VideoEngine, Modifier) -> Unit,
): Unit = with(frame) {
    if (renderedEngine != null) key(renderedEngine) {
        surface(renderedEngine, Modifier.fillMaxSize().graphicsLayer {
            scaleX = gestures.zoom
            scaleY = gestures.zoom
            translationX = gestures.offset.x
            translationY = gestures.offset.y
        })
    }
    // Keep the drag target behind the controls even as mouse movement reveals them.
    val surfaceModifier = with(gestures) {
        Modifier.matchParentSize().focusRequester(panel.surface).focusable()
            .pointerHoverIcon(cursor)
            .then(windowDrag)
            .surface(engine, controls, controlsEnabled, item.seekMs, controls.events)
    }
    Box(surfaceModifier)
    if (waiting) PlayerLoadingIndicator(state.bufferingPercent)
}

@Composable
private fun BoxScope.PlaybackChrome(
    frame: PlaybackFrame,
    options: PlaybackOptions,
    interaction: MutableInteractionSource,
    anchor: ShelfPopupAnchor?,
    skipButton: (@Composable () -> Unit)?,
): Unit = with(frame) {
    if (!visible && skipButton == null) return@with
    val targetMenu = menu ?: panel.returnMenu
    val hintsEnabled = LocalUiControlEffectsEnabled.current && unobstructed
    CompositionLocalProvider(LocalUiControlEffectsEnabled provides hintsEnabled) {
        PlayerOverlay(
            item, events, engine, state, controls, failed, panel.entry,
            options.adjacent, options.choices, options.queue, options.ranges,
            pick = ::openMenu,
            select = ::select,
            skip = skipButton, showChrome = visible, more = more,
            chromeInteraction = interaction,
            modifier = panel.chromeFocus,
            showMore = { open ->
                if (open) controls.cancelAutoSkip()
                panel.more = open
                controls.show()
            },
            targetMenu = targetMenu,
            openerModifier = if (targetMenu == null) Modifier else Modifier.popupAnchor(anchor).focusRequester(panel.opener),
        )
    }
}

@Composable
private fun BoxScope.GestureFeedback(label: String) {
    Surface(
        Modifier.align(Alignment.Center).offset(y = (-58).dp),
        color = Color.Black.copy(alpha = .8f), shape = MaterialTheme.shapes.medium,
    ) {
        Text(label, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            color = Color.White, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun PlaybackFrame.ActivePicker(options: PlaybackOptions, anchor: ShelfPopupAnchor?) {
    val active = panel.picker ?: return
    CompositionLocalProvider(LocalShelfPopupAnchor provides anchor) {
        PlaybackPicker(active, item, state, engine, options.choices, options.queue, events, controls, volume, ::select) {
            panel.picker = null
            controls.show()
        }
    }
}

@Composable
private fun PlaybackFrame.PlayerContent(
    surface: @Composable (VideoEngine, Modifier) -> Unit,
) {
    val options = rememberPlaybackOptions()
    val decisions = remember(item.video.animeId, item.video.matchingEpisodeKey) { SkipDecisions() }
    val skip = activeSkip(options.ranges, decisions.watched)
    val anchor = events.subtitlePopup ?: panel.popupAnchor()
    val gestures = remember(events.touchGestures, renderedEngine) { PlaybackGestures(events.touchGestures) }
    val chromeInteraction = remember { MutableInteractionSource() }
    AutoHideChrome(gestures, chromeInteraction)
    val keyboard = Modifier.playbackKeys(options.adjacent)
    events.host(renderedEngine) {
        // The Windows web player mounts its controls in a separate window after the video host.
        panel.ManageFocus(item.showControls, visible, failed, events.fullscreen, menu, skip)
        Box(Modifier.playerSurface(gestures, keyboard)) {
            VideoLayer(this@PlayerContent, gestures, surface)
            val skipButton: (@Composable () -> Unit)? = if (skip == null) null else ({
                SkipPrompt(item, skip, controls, panel, playing && unobstructed, decisions)
            })
            PlaybackChrome(this@PlayerContent, options, chromeInteraction, anchor, skipButton)
            gestures.feedback?.let { GestureFeedback(it) }
            if (volumeEnabled) PlayerVolumeFeedback(volume)
            ActivePicker(options, anchor)
        }
    }
}

@Composable
internal fun ClientPlaybackSurface(
    item: PlayerItem,
    events: PlayerEvents,
    volume: PlayerVolume,
    create: (VideoInput) -> VideoEngine,
    surface: @Composable (VideoEngine, Modifier) -> Unit,
) {
    // Keep the focused buttons mounted while the selected input and its callbacks are replaced.
    val panel = remember { PlayerPanel() }
    // Sources remain usable while another variant of this episode loads or fails.
    DisposableEffect(item.video.animeId, item.video.matchingEpisodeKey) { onDispose { panel.picker = null } }
    // A held OK must never confirm a quality from the previous variant.
    DisposableEffect(item.video.id) {
        onDispose { if (panel.picker == PlaybackMenu.Quality) panel.picker = null }
    }
    val frame = key(item.input ?: item.video.id) { rememberPlaybackFrame(item, events, panel, volume, create) }
    frame.PlayerContent(surface)
}

@Composable
private fun rememberPlaybackFrame(
    item: PlayerItem,
    events: PlayerEvents,
    panel: PlayerPanel,
    volume: PlayerVolume,
    create: (VideoInput) -> VideoEngine,
): PlaybackFrame {
    val latest = rememberUpdatedState(events)
    val renderedEngine = remember {
        item.input?.let {
            try { create(it) } catch (_: LinkageError) { null } catch (_: Exception) { null }
        }
    }
    // Keep the frame mounted, but never let the old engine drive the requested episode.
    val engine = renderedEngine.takeUnless { item.retained }
    val currentItem = rememberUpdatedState(item)
    val controls = remember(engine) { Transport(engine, latest, currentItem, item.playWhenReady) { panel.promptFocused } }
    LaunchedEffect(item.retained) { if (item.retained) renderedEngine?.pause() }
    DisposableEffect(renderedEngine) { onDispose { renderedEngine?.close() } }
    val state = engine?.state?.collectAsState()?.value ?: item.pendingSnapshot()
    BindTransport(controls, events, volume, item)
    return PlaybackFrame(item, events, controls, state, panel, volume, renderedEngine)
}
