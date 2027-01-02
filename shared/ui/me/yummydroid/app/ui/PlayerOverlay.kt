package me.yummydroid.app.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.input.key.*
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummySpacing
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.R
import me.yummydroid.app.data.*
import me.yummydroid.app.player.*
import me.yummydroid.app.safePlaybackMessage

// Reserve only the part of this row covered by a camera. The video and gradients
// always span the viewport, including the area on either side of a centre notch.
@Composable
private fun Modifier.avoidPlayerCutouts(cutouts: List<DpRect>): Modifier {
    if (cutouts.isEmpty()) return this
    val density = LocalDensity.current
    var left by remember(cutouts, density) { mutableStateOf(0.dp) }
    var right by remember(cutouts, density) { mutableStateOf(0.dp) }
    return onGloballyPositioned { row ->
        val origin = row.positionInWindow()
        with(density) {
            val x = origin.x.toDp()
            val y = origin.y.toDp()
            val end = x + row.size.width.toDp()
            val bottom = y + row.size.height.toDp()
            val mid = (x + end) / 2
            val hits = cutouts.filter { it.top < bottom && it.bottom > y && it.right > x && it.left < end }
            left = hits.filter { it.right <= mid }.maxOfOrNull { it.right - x } ?: 0.dp
            right = hits.filter { it.left >= mid }.maxOfOrNull { end - it.left } ?: 0.dp
        }
    }.absolutePadding(left = left, right = right)
}

internal enum class PlaybackMenu { Episodes, Voices, Sources, Quality, Speed, Subtitles, Volume }

@Composable
private fun PlaybackMenu.label() = uiText(when (this) {
    PlaybackMenu.Episodes -> R.string.ui_episodes
    PlaybackMenu.Voices -> R.string.player_voice
    PlaybackMenu.Sources -> R.string.player_source
    PlaybackMenu.Quality -> R.string.player_quality
    PlaybackMenu.Speed -> R.string.player_speed
    PlaybackMenu.Subtitles -> R.string.player_subtitles
    PlaybackMenu.Volume -> R.string.player_adjustments_volume
})

@Composable
private fun sourceName(video: VideoVariant): String =
    if (video.isOfflineAvailable) uiText(R.string.ui_downloaded) else video.playbackSourceLabel(false)

@Composable
private fun PlaybackMenu.tool(icon: ImageVector, pick: (PlaybackMenu) -> Unit, value: String? = null): PlayerTool {
    val label = label()
    return PlayerTool(label, icon, value ?: label, compactText = this == PlaybackMenu.Quality && value != null, menu = this) { pick(this) }
}

@Composable
private fun engineTools(
    state: VideoSnapshot,
    events: PlayerEvents,
    platformTools: List<PlayerTool>,
    pick: (PlaybackMenu) -> Unit,
): List<PlayerTool> = buildList {
    if (events.subtitles != null) add(PlaybackMenu.Subtitles.tool(Icons.Default.Subtitles, pick))
    add(PlaybackMenu.Speed.tool(Icons.Default.Speed, pick, "${state.speed}×"))
    if (state.canSetVolume) {
        val icon = if (state.volume == 0) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp
        add(PlaybackMenu.Volume.tool(icon, pick))
    }
    addAll(platformTools)
    events.pictureInPicture?.let { pip ->
        add(PlayerTool(uiText(R.string.player_pip), Icons.Default.PictureInPictureAlt) { pip() })
    }
}

@Composable
internal fun BoxScope.PlayerOverlay(
    item: PlayerItem,
    events: PlayerEvents,
    engine: VideoEngine?,
    state: VideoSnapshot,
    controls: PlayerRemote,
    failed: Boolean,
    entry: FocusRequester,
    adjacent: Pair<VideoVariant?, VideoVariant?>,
    choices: PlayerChoices,
    queue: ClientEpisodeQueue<VideoVariant>,
    ranges: List<PlaybackSkipRange>,
    pick: (PlaybackMenu) -> Unit,
    select: (VideoVariant) -> Unit,
    skip: (@Composable () -> Unit)?,
    showChrome: Boolean,
    chromeInteraction: MutableInteractionSource,
    modifier: Modifier,
    more: Boolean, showMore: (Boolean) -> Unit,
    targetMenu: PlaybackMenu?, openerModifier: Modifier,
) {
    val shade = Color.Black.copy(alpha = .86f)
    val episode = uiText(R.string.ui_episode)
    val fallback = uiText(R.string.ui_episode_4da919)
    val of = uiText(R.string.ui_of)
    val source = sourceName(item.video)
    val metadata = remember(item.video, item.videos, source, episode, fallback, of) {
        item.video.playerMetadataParts(item.videos, source, episode, fallback, of)
    }
    val quality = item.qualityMenu(state)
    val platformTools = events.platformActions()
    val tools = buildList {
        if (queue.episodes.size > 1) {
            add(PlaybackMenu.Episodes.tool(Icons.AutoMirrored.Filled.PlaylistPlay, pick))
        }
        if (!failed && quality.options.size > 1) add(PlaybackMenu.Quality.tool(Icons.Default.HighQuality, pick, quality.title))
        if (choices.sources.size > 1) add(PlaybackMenu.Sources.tool(Icons.Default.Dns, pick, source))
        if (choices.voices.size > 1) add(PlaybackMenu.Voices.tool(Icons.Default.RecordVoiceOver, pick, item.video.matchingVoiceTitle))
        if (engine != null && !failed) {
            addAll(engineTools(state, events, platformTools, pick))
        }
    }
    fun targetFor(tool: PlayerTool) = if (tool.menu == targetMenu) openerModifier else Modifier
    val chromeHover = Modifier.hoverable(chromeInteraction)
    val safe = WindowInsets.safeDrawing
    Column(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
        .layout { child, constraints ->
            // In a short window, transient system bars must not squeeze Skip and Watch to zero height.
            val controls = (60.dp + 48.dp + 4.dp + 40.dp + 48.dp + 4.dp).roundToPx()
            val room = (constraints.maxHeight - controls).coerceAtLeast(0)
            val top = minOf(room, safe.getTop(this))
            val bottom = minOf(room - top, safe.getBottom(this))
            val panel = child.measure(constraints.offset(vertical = -top - bottom))
            layout(panel.width, panel.height + top + bottom) { panel.place(0, top) }
        }) {
        if (showChrome) Box(chromeHover) {
            events.windowDragArea?.invoke(Modifier.matchParentSize())
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to shade, .75f to shade.copy(alpha = .56f), 1f to Color.Transparent))
                    .avoidPlayerCutouts(events.cutouts)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text(item.title, color = Color.White, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    PlayerMetadataLabel(metadata)
                }
                if (events.windowActions == null) events.fullScreen?.let {
                    PlaybackIcon(if (events.fullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                        uiText(R.string.controls_fullscreen), onClick = it)
                }
                events.windowActions?.invoke()
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomEnd) {
            if (failed) {
                PlayerErrorPanel(
                    item.error.safePlaybackMessage() ?: uiText(
                        if (item.error == null) R.string.client_player_failed else R.string.ui_playback_player_error,
                    ), entry, events.retry,
                    modifier = Modifier.fillMaxSize(),
                    onBrowser = events.openBrowser?.let { open ->
                        item.video.playerBrowserTarget(item.offlineOnly)?.let { target -> { open(target) } }
                    },
                )
            } else if (skip != null) {
                Box(Modifier.fillMaxWidth().avoidPlayerCutouts(events.cutouts)
                    .padding(end = 16.dp, bottom = if (showChrome) 4.dp else 16.dp),
                    contentAlignment = Alignment.CenterEnd) { skip() }
            }
        }
        if (showChrome) Column(
            chromeHover.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, .42f to shade.copy(alpha = .62f), 1f to shade))
                .padding(start = 8.dp, end = 8.dp, bottom = 4.dp),
        ) {
            // A pending duration reserves the same space without exposing a disabled slider.
            if (!failed) Box(
                Modifier.heightIn(min = 40.dp).fillMaxWidth().avoidPlayerCutouts(events.cutouts).padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (state.durationMs <= 0) return@Box
                var preview by remember(controls) { mutableStateOf<Float?>(null) }
                // On long films the loaded strip can fit entirely under the thumb. Keep the
                // readout above the clock so the seek target never moves as the buffer changes.
                val ahead = state.loadedThroughMs?.minus(state.positionMs)
                if (preview == null && ahead != null && ahead >= 1_000L && currentWindowSizeDp().width >= 480.dp) {
                    Text("+${playerClock(ahead)}",
                        Modifier.align(Alignment.TopStart).offset(y = (-12).dp)
                            .background(Color.Black.copy(alpha = .64f), MaterialTheme.shapes.small)
                            .padding(horizontal = 5.dp),
                        color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
                TimelineRow(
                    playerClock(preview?.let { (it * state.durationMs).toLong() } ?: state.positionMs),
                    playerClock(state.durationMs),
                ) {
                    val accent = MaterialTheme.colorScheme.primary
                    var timelineFocused by remember { mutableStateOf(false) }
                    val emphasizeThumb = timelineFocused && showsKeyboardFocus()
                    val position = preview ?: (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
                    val timeline = remember(controls) { SliderState(position) }
                    SideEffect { timeline.value = position }
                    Slider(
                        state = timeline,
                        onValueChange = { preview = it }, enabled = state.seekable,
                        modifier = Modifier.padding(horizontal = 8.dp).navigationFocusTarget(enabled = state.seekable)
                            .onFocusChanged { timelineFocused = it.isFocused }.onPreviewKeyEvent { event ->
                            if (!state.seekable) return@onPreviewKeyEvent false
                            val delta = when (event.key) {
                                Key.DirectionLeft -> -item.seekMs
                                Key.DirectionRight -> item.seekMs
                                else -> return@onPreviewKeyEvent false
                            }
                            if (event.type == KeyEventType.KeyDown) {
                                preview = null
                                controls.seekBy(delta)
                            }
                            true
                        }.playerTimeline(
                            state, preview, if (item.showSkipTimelineMarkers) ranges else emptyList(),
                            accent, emphasizeThumb || preview != null,
                        ),
                        onValueChangeFinished = {
                            preview?.let { controls.seekTo((it * state.durationMs).toLong()) }
                            preview = null
                        },
                    )
                }
            }
            if (failed) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    for (tool in tools) key(tool.label) { InlineTool(tool, 48.dp, targetFor(tool)) }
                }
            } else BoxWithConstraints(Modifier.fillMaxWidth().height(48.dp).avoidPlayerCutouts(events.cutouts)) {
                // Each button is measured in whole pixels, including at fractional desktop scaling.
                val bar = playerBarLayout(maxWidth, tools.size, with(LocalDensity.current) { 48.dp.roundToPx().toDp() })
                LaunchedEffect(bar.overflow) { if (!bar.overflow && more) showMore(false) }
                val slot = Modifier.size(bar.slot)
                val active = state.phase == VideoPhase.Playing || state.phase == VideoPhase.Buffering ||
                    state.phase == VideoPhase.Suppressed ||
                    (engine == null && item.loading && item.playWhenReady)
                Row(Modifier.align(Alignment.CenterStart).offset(x = bar.transportStart),
                    verticalAlignment = Alignment.CenterVertically) {
                    val (previous, next) = adjacent
                    if (previous == null) Spacer(slot) else PlaybackIcon(Icons.Default.SkipPrevious, uiText(R.string.player_previous), modifier = slot) { select(previous) }
                    if (bar.stepIcons) SeekButton(-item.seekSeconds, state.seekable, slot, controls)
                    PlaybackIcon(if (active) Icons.Default.Pause else Icons.Default.PlayArrow,
                        uiText(R.string.player_play_pause), modifier = slot.focusRequester(entry),
                        enabled = engine != null || item.loading, onClick = controls::toggle)
                    if (bar.stepIcons) SeekButton(item.seekSeconds, state.seekable, slot, controls)
                    if (next == null) Spacer(slot) else PlaybackIcon(Icons.Default.SkipNext, uiText(R.string.player_next), modifier = slot) { select(next) }
                }
                Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                    for (tool in tools.take(bar.inline)) key(tool.label) { InlineTool(tool, bar.slot, targetFor(tool)) }
                    if (bar.overflow) {
                        val overflow = tools.drop(bar.inline)
                        PlayerMore(overflow, bar.slot, more, showMore,
                            if (overflow.any { it.menu == targetMenu }) openerModifier else Modifier)
                    }
                }
            }
        }
    }
}

// Measure the actual clocks at the current font scale. Keep a single Slider in the
// composition so resizing the window does not interrupt a seek or lose TV focus.
@Composable
private fun TimelineRow(elapsed: String, duration: String, slider: @Composable () -> Unit) {
    val clockSize = remember { CompactLabelSize(9.sp, 16.sp) }
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            Text(elapsed, color = Color.White, maxLines = 1, autoSize = clockSize)
            Text(duration, color = Color.White, maxLines = 1, autoSize = clockSize)
            Box(propagateMinConstraints = true) { slider() }
        },
    ) { children, constraints ->
        val width = constraints.maxWidth
        val clockBounds = Constraints(maxWidth = ((width - 8.dp.roundToPx()) / 2).coerceAtLeast(0))
        val start = children[0].measure(clockBounds)
        val end = children[1].measure(clockBounds)
        // Reserve room for the hour digit even when the current position is below one hour.
        val stacked = width - 2 * maxOf(start.width, end.width) < 112.dp.roundToPx()
        val available = if (stacked) width else width - start.width - end.width
        val clockHeight = maxOf(start.height, end.height)
        val top = if (stacked) clockHeight else 0
        val trackHeight = minOf((if (stacked) 48.dp else 40.dp).roundToPx(), (constraints.maxHeight - top).coerceAtLeast(0))
        val track = children[2].measure(Constraints.fixed(available, trackHeight))
        val height = maxOf(top + track.height, clockHeight).coerceIn(constraints.minHeight, constraints.maxHeight)
        val labelArea = if (stacked) top else height
        layout(width, height) {
            start.placeRelative(0, (labelArea - start.height) / 2)
            end.placeRelative(width - end.width, (labelArea - end.height) / 2)
            track.placeRelative(if (stacked) 0 else start.width, height - track.height)
        }
    }
}

@Composable
private fun PlayerMetadataLabel(metadata: PlayerMetadataParts) {
    val style = MaterialTheme.typography.labelLarge
    BoxWithConstraints(Modifier.clearAndSetSemantics { text = AnnotatedString(metadata.full) }) {
        // Leave the short landscape viewport to the video, prompts and transport.
        val wrap = maxHeight >= 360.dp && metadata.voice.isNotBlank() && metadata.source.isNotBlank() &&
            rememberTextMeasurer().measure(metadata.full, style, maxLines = 1).size.width > constraints.maxWidth
        Column {
            if (wrap) Text(metadata.voice, color = Color.White, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // Measure the episode first so a long studio name cannot displace it.
            Row {
                val track = if (wrap) metadata.source else metadata.track
                if (track.isNotBlank()) Text(track, Modifier.weight(1f, fill = false),
                    color = Color.White, style = style, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                Text(metadata.suffix, color = Color.White, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun PlayerSkipActions(
    countdown: Int?,
    focus: FocusRequester,
    focused: (Boolean) -> Unit,
    onSkip: () -> Unit,
    onWatch: () -> Unit,
) {
    val skip = uiText(R.string.ui_skip)
    Row(
        Modifier.onFocusChanged { focused(it.hasFocus) }.focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SkipAction(
            if (countdown == null) skip else uiText(R.string.player_skip_countdown, skip, countdown),
            Modifier.focusRequester(focus).weight(1.38f, fill = false).widthIn(min = 132.dp), onSkip,
        )
        SkipAction(uiText(R.string.player_watch), Modifier.weight(1f, fill = false).widthIn(min = 96.dp), onWatch)
    }
}

@Composable
private fun SkipAction(text: String, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val selected = focused && showsKeyboardFocus()
    val colors = MaterialTheme.colorScheme
    val shape = YummyRadii.actionShape
    Box(
        modifier.heightIn(min = 48.dp).onFocusChanged { focused = it.isFocused }
            .background(if (selected) colors.primary else colors.surfaceVariant.copy(alpha = .94f), shape)
            .dpadClickable(shape, onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
            autoSize = CompactLabelSize(10.sp, MaterialTheme.typography.labelLarge.fontSize))
    }
}

private fun resumeEpisode(item: PlayerItem, state: VideoSnapshot, controls: PlayerRemote) {
    // A retained engine still belongs to the preceding video.
    if (item.retained) return
    when {
        state.phase == VideoPhase.Ended -> controls.toggle()
        !controls.intentPlaying -> controls.setPlaying(true)
    }
}

@Composable
internal fun PlaybackPicker(
    menu: PlaybackMenu, item: PlayerItem, state: VideoSnapshot, engine: VideoEngine?, choices: PlayerChoices,
    queue: ClientEpisodeQueue<VideoVariant>,
    events: PlayerEvents, controls: PlayerRemote, playerVolume: PlayerVolume, select: (VideoVariant) -> Unit, dismiss: () -> Unit,
) {
    if (menu == PlaybackMenu.Volume) {
        if (LocalShelfPopupAnchor.current != null) {
            PlayerVolumePopup(menu.label(), playerVolume, engine, state.volume, dismiss)
            return
        }
        ShelfDialog(menu.label(), dismiss, maxPanelWidth = 460.dp) {
            Column {
                val level = playerVolume.level ?: state.volume
                Text(uiText(R.string.player_adjustments_volume_percent, level))
                val volume = remember { SliderState(level.toFloat(), 0, 0f..100f) }
                SideEffect { volume.value = level.toFloat() }
                Slider(state = volume,
                    onValueChange = { playerVolume.set(engine, it.toInt(), feedback = false) })
            }
        }
        return
    }
    @Composable
    fun <T> PlaybackChoices(values: List<T>, selected: Int, label: @Composable (T) -> String, choose: (T) -> Unit) {
        // Indices keep media URLs and credentials out of saveable list keys.
        SettingsPickerDialog(
            title = menu.label(), options = values.indices.toList(), selected = selected.coerceAtLeast(0),
            optionTitle = { label(values[it]) }, onSelected = { choose(values[it]) },
            onDismiss = dismiss, dismissOnSelection = false,
        )
    }
    fun chooseVideo(target: VideoVariant) {
        dismiss()
        when {
            item.video != target -> select(target)
            item.error != null || state.phase == VideoPhase.Failed -> events.retry()
            menu == PlaybackMenu.Episodes -> resumeEpisode(item, state, controls)
        }
    }
    when (menu) {
        PlaybackMenu.Episodes -> {
            if (queue.episodes.size < 2) {
                LaunchedEffect(menu) { dismiss() }
                return
            }
            PlaybackChoices(queue.episodes, queue.startIndex, {
                uiText(R.string.player_cast_episode_format, it.episode)
            }, ::chooseVideo)
        }
        PlaybackMenu.Voices, PlaybackMenu.Sources -> {
            val voices = menu == PlaybackMenu.Voices
            val variants = if (voices) choices.voices else choices.sources
            var voiceSources by remember(menu, choices) { mutableStateOf<List<VideoVariant>>(emptyList()) }
            if (voiceSources.isNotEmpty()) {
                PlaybackSourceChoiceDialog(voiceSources, onDismiss = { voiceSources = emptyList() }, onChoose = ::chooseVideo)
                return
            }
            if (variants.size < 2) {
                LaunchedEffect(menu) { dismiss() }
                return
            }
            PlaybackChoices(variants, variants.indexOf(item.video), {
                if (voices) it.matchingVoiceTitle else sourceName(it)
            }) { target ->
                val options = if (voices) choices.sourceChoicesForVoice(target) else emptyList()
                if (options.isNotEmpty()) voiceSources = options
                else chooseVideo(target)
            }
        }
        PlaybackMenu.Quality -> {
            val quality = item.qualityMenu(state)
            if (quality.options.size < 2) {
                LaunchedEffect(menu) { dismiss() }
                return
            }
            val current by rememberUpdatedState(quality)
            SettingsPickerDialog(
                title = menu.label(), options = quality.options.keys.toList(), selected = quality.selected.orEmpty(),
                optionTitle = { key ->
                    val choice = quality.options.getValue(key)
                    if (choice.quality.height != null && choice.video.isOfflineAvailable) {
                        "${choice.quality.title} • ${uiText(R.string.ui_downloaded)}"
                    } else choice.quality.title
                },
                onSelected = { key ->
                    val choice = quality.options.getValue(key)
                    if (current.options[key] == choice) {
                        dismiss()
                        // The saved preference can differ from the mode the source actually opened.
                        if (key != current.selected || choice.quality != item.preferredQuality || choice.video != item.video) {
                            val position = engine?.currentPositionMs() ?: state.positionMs
                            val change = item.selection(choice.video, position, controls.intentPlaying, choice.quality)
                            events.select(change.copy(kind = PlaybackChangeKind.Quality))
                        }
                    }
                },
                onDismiss = dismiss, dismissOnSelection = false,
            )
        }
        PlaybackMenu.Speed -> PlaybackChoices(PlayerSpeed.entries, PlayerSpeed.entries.indexOfFirst { it.value == state.speed }, { it.title }) {
            dismiss()
            engine?.setSpeed(it.value)
            events.speed(it)
        }
        PlaybackMenu.Subtitles,
        PlaybackMenu.Volume -> Unit
    }
}

@Composable
internal fun BoxScope.PlayerLoadingIndicator(percent: Int? = null) {
    val modifier = Modifier.align(Alignment.Center)
    if (percent == null || percent <= 0) LoadingIndicator(modifier)
    else Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(
            progress = { percent / 100f },
            modifier = Modifier.size(loadingIndicatorDiameter(currentWindowSizeDp())),
            trackColor = Color.White.copy(alpha = .26f),
        )
        Text("$percent%", Modifier.padding(top = 6.dp)
            .background(Color.Black.copy(alpha = .72f), MaterialTheme.shapes.small)
            .padding(horizontal = 8.dp, vertical = 2.dp),
            color = Color.White, style = MaterialTheme.typography.labelLarge)
    }
}

internal const val PLAYER_SHELL_ERROR_MESSAGE_TAG = "player-shell-error-message"
internal const val PLAYER_SHELL_ERROR_RETRY_TAG = "player-shell-error-retry"

@Composable
internal fun PlayerErrorPanel(
    message: String,
    retryFocusRequester: FocusRequester,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onBrowser: (() -> Unit)? = null,
) {
    val messageScrollState = rememberScrollState()
    val scrollScope = rememberCoroutineScope()
    val messageScrollable = messageScrollState.canScrollBackward || messageScrollState.canScrollForward
    Layout(
        modifier = modifier.padding(horizontal = YummySpacing.lg, vertical = 8.dp),
        content = {
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth()
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        val direction = when {
                            event.key == Key.DirectionDown && messageScrollState.canScrollForward -> 1
                            event.key == Key.DirectionUp && messageScrollState.canScrollBackward -> -1
                            else -> return@onPreviewKeyEvent false
                        }
                        scrollScope.launch {
                            messageScrollState.animateScrollBy(messageScrollState.viewportSize * .65f * direction, tween(120))
                        }
                        true
                    }
                    .navigationFocusTarget(enabled = messageScrollable)
                    .focusable(enabled = messageScrollable)
                    .testTag(PLAYER_SHELL_ERROR_MESSAGE_TAG),
            ) {
                val typography = MaterialTheme.typography
                val twoLines = with(LocalDensity.current) { typography.titleMedium.lineHeight.toDp() * 2 }
                Text(
                    text = message,
                    style = if (maxHeight < twoLines) typography.bodySmall else typography.titleMedium,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().verticalScroll(messageScrollState),
                )
            }
            BoxWithConstraints {
                val compact = maxWidth < 380.dp * LocalDensity.current.fontScale
                Row(
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = onRetry,
                        modifier = Modifier.weight(1f, fill = false).heightIn(min = YummySizes.dialogButtonHeight)
                            .focusRequester(retryFocusRequester).navigationFocusTarget().testTag(PLAYER_SHELL_ERROR_RETRY_TAG),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Icon(Icons.Default.Refresh, null)
                        Spacer(Modifier.width(6.dp))
                        Text(uiText(R.string.ui_retry), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (onBrowser != null) {
                        val label = uiText(R.string.client_player_browser)
                        ActionHint(label, enabled = compact) {
                            FilledTonalButton(
                                onClick = onBrowser, modifier = Modifier.navigationFocusTarget(),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                            ) {
                                if (compact) Icon(Icons.Default.OpenInBrowser, label) else Text(label, maxLines = 1)
                            }
                        }
                    }
                }
            }
        },
    ) { children, constraints ->
        // Keep both focus targets mounted when the viewport or font scale changes.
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
