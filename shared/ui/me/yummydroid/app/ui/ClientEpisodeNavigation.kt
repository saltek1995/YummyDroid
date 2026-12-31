package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.data.matchingDubbingTitle
import me.yummydroid.app.data.episodeCoverage
import me.yummydroid.app.isEpisodeWatched
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor

@Composable
internal fun Modifier.episodeMenuKeys(open: () -> Unit): Modifier = episodeActionKeys(
    accepts = { it == Key.F10 || it == Key.Menu || it == Key.ButtonY },
    action = open,
)

// Commit on release so a held key cannot repeat the action or reach a newly opened dialog.
@Composable
private fun Modifier.episodeActionKeys(accepts: (Key) -> Boolean, action: () -> Unit): Modifier {
    val enabled = LocalUiControlEffectsEnabled.current
    val pressed = remember(enabled) { mutableSetOf<Key>() }
    return onFocusChanged { if (!it.hasFocus) pressed.clear() }.navigationKeyPolicy { event ->
        if (!enabled || !accepts(event.key)) return@navigationKeyPolicy false
        when (event.type) {
            KeyEventType.KeyDown -> pressed.add(event.key)
            KeyEventType.KeyUp -> if (pressed.remove(event.key)) action()
        }
        true
    }
}

internal fun episodeJumpIndex(videos: List<VideoVariant>, input: String): Int? {
    val number = input.trim().replace(',', '.')
    if (number.isEmpty()) return null
    val exact = videos.indices.firstOrNull {
        videos.episodeNumberAt(it).replace(',', '.').equals(number, ignoreCase = true)
    }
    if (exact != null) return exact
    if (number.toDoubleOrNull()?.isFinite() != true) return videos.episodeIndexForKey(number)
    // The title can include a tag such as “12 [recap]”, while the keypad only supplies a number.
    return videos.indices.firstOrNull { videos.episodeKeyAt(it).matchesProgressEpisode(number) }
}

// A page offset is not an episode number when the voice starts late or has gaps.
internal fun List<VideoVariant>.episodePageNumbers(start: Int, endExclusive: Int): String {
    val page = (start until endExclusive).episodeCoverage(this::episodeKeyAt, this::episodeNumberAt)
    return page.segments.joinToString(", ").ifEmpty { episodeNumberAt(start) }
}

@Composable
internal fun EpisodeJumpDialog(
    videos: List<VideoVariant>,
    layout: EpisodeGridLayout,
    onSelect: (Int) -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val television = isTelevisionWindow()
    val target = remember(videos, query) { episodeJumpIndex(videos, query) }
    val missing = query.isNotBlank() && target == null
    var focusRange by remember { mutableStateOf(television) }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = layout.normalizedPage)
    val choose: () -> Unit = { if (target != null) onSelect(target) }
    ShelfDialog(
        paneTitle = uiText(R.string.ux_jump_episode),
        maxPanelWidth = 540.dp,
        onDismissRequest = onClose,
        text = {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Keep a row of ranges reachable when the keyboard shortens the viewport.
                val viewport = constraints.maxHeight
                val scroll = rememberScrollState()
                val input = Modifier.articlePaging(grid)
                val gap = 6.dp
                val labelHeight = MaterialTheme.typography.labelLarge.lineHeight
                val rowHeight = with(LocalDensity.current) {
                    maxOf(YummySizes.actionSize, labelHeight.toDp() * 2 + YummySpacing.xs * 2)
                }
                Layout(modifier = input.navigationVerticalScroll(scroll), content = {
                    OutlinedTextField(
                        colors = shelfFieldColors(),
                        shape = YummyRadii.actionShape,
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                            .navigationEntryFocus(!television)
                            .onFocusChanged { if (it.hasFocus) focusRange = false }
                            .episodeActionKeys({ it == Key.Enter || it == Key.NumPadEnter }, choose)
                            .navigationFocusTarget(textInput = true),
                        label = { Text(uiText(R.string.ux_episode_number)) },
                        trailingIcon = {
                            val hint = uiText(R.string.ux_jump_episode)
                            ActionHint(hint) {
                                IconButton(
                                    onClick = choose,
                                    enabled = query.isNotBlank(),
                                    shape = YummyRadii.actionShape,
                                    modifier = Modifier.navigationFocusTarget(enabled = query.isNotBlank()),
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowForward, hint)
                                }
                            }
                        },
                        isError = missing,
                        supportingText = if (missing) {
                            { Text(uiText(R.string.client_episode_missing)) }
                        } else null,
                        keyboardActions = KeyboardActions(onGo = { choose() }),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Go),
                    )
                    EpisodeRangeGrid(videos, layout, grid, focusRange, rowHeight, gap, onSelect)
                }) { children, constraints ->
                    // Keep the input mounted and focused while the IME changes the available height.
                    val width = constraints.maxWidth
                    val inline = viewport < 170.dp.roundToPx() && width >= 420.dp.roundToPx()
                    val fieldWidth = if (inline) {
                        // Leave space for the label, its insets and the Go button at larger text sizes.
                        (72.dp.toPx() + 110.dp.toPx() * fontScale).toInt().coerceIn(
                            (width * 0.43f).toInt(), (width * 0.56f).toInt(),
                        )
                    } else width
                    val field = children[0].measure(constraints.copy(minWidth = 0, maxWidth = fieldWidth))
                    val x = if (inline) field.width + 12.dp.roundToPx() else 0
                    val y = if (inline) 0 else field.height + 8.dp.roundToPx()
                    val space = gap.roundToPx()
                    val pitch = rowHeight.roundToPx() + space
                    val rows = ((viewport - y + space) / pitch).coerceIn(1, 6)
                    val ranges = children[1].measure(
                        constraints.copy(minWidth = 0, maxWidth = width - x, minHeight = 0, maxHeight = rows * pitch - space),
                    )
                    layout(width, maxOf(field.height, y + ranges.height)) {
                        field.placeRelative(0, 0)
                        ranges.placeRelative(x, y)
                    }
                }
            }
        },
        confirmButton = null,
    )
}

@Composable
private fun EpisodeRangeGrid(
    videos: List<VideoVariant>,
    layout: EpisodeGridLayout,
    grid: LazyGridState,
    focusRange: Boolean,
    rowHeight: Dp,
    gap: Dp,
    onSelect: (Int) -> Unit,
) {
    Box {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)),
            state = grid,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            modifier = Modifier.fillMaxWidth().navigationScrollRegion(grid),
        ) {
            items(layout.pageCount) { page ->
                val start = page * layout.pageSize
                val end = minOf(start + layout.pageSize, videos.size)
                DialogActionButton(
                    text = remember(videos, start, end) { videos.episodePageNumbers(start, end) },
                    primary = page == layout.normalizedPage,
                    modifier = Modifier.height(rowHeight).navigationEntryFocus(focusRange && page == layout.normalizedPage, page),
                    compact = true,
                    onClick = { onSelect(start) },
                )
            }
        }
        Box(Modifier.matchParentSize().offset(x = 6.dp)) { ChoiceScrollIndicator(grid) }
    }
}

@Composable
internal fun EpisodeVoiceSelector(
    voices: Map<String, List<VideoVariant>>,
    selectedVoice: String,
    modifier: Modifier,
    onSelectVoice: (String) -> Unit,
    compact: Boolean = false,
    restoreFocus: () -> Unit = {},
) {
    val active = voices[selectedVoice] ?: voices.values.first()
    val label = active.first().episodeVoiceTitle() + " · " + active.episodeAvailabilityText()
    val description = uiText(R.string.ux_voice, label)
    val selector = modifier.semantics { contentDescription = description }
    val labelLines = if (compact) 3 else 2
    if (voices.size == 1) {
        Box(selector.heightIn(min = YummySizes.actionSize), contentAlignment = Alignment.CenterStart) {
            Text(
                label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = labelLines, overflow = TextOverflow.Ellipsis,
            )
        }
        return
    }
    var open by remember(active.first().animeId) { mutableStateOf(false) }
    Row(
        modifier = selector.semantics { role = Role.Button }
            .dpadClickable(YummyRadii.actionShape) { open = true }
            .heightIn(min = YummySizes.actionSize)
            .background(yummyActionSurfaceColor(), YummyRadii.actionShape)
            .padding(horizontal = YummySpacing.md, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!compact) Icon(Icons.Default.RecordVoiceOver, null, tint = MaterialTheme.colorScheme.primary)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = labelLines,
            overflow = TextOverflow.Ellipsis)
        Icon(Icons.Default.ExpandMore, null)
    }
    if (open) VoicePickerDialog(
        voices = voices,
        selected = selectedVoice,
        onSelected = { key -> if (key != selectedVoice) onSelectVoice(key) },
        onDismiss = {
            open = false
            restoreFocus()
        },
    )
}

@Composable
internal fun EpisodeMenuHint() {
    if (isTelevisionWindow()) {
        Text(uiText(R.string.episode_menu_tv), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal enum class EpisodeWatchFilter { All, Watched, Unwatched }

internal class EpisodeWatchOptions(
    private val videos: List<VideoVariant>,
    history: List<PlaybackProgress>,
    watchedPolicy: WatchedPolicy,
) {
    val progress = EpisodeProgressIndex(history)

    // Keep source selection lazy for large titles until a filter or its counts are requested.
    private val byStatus by lazy(LazyThreadSafetyMode.NONE) {
        if (history.isEmpty()) emptyList<VideoVariant>() to videos
        else videos.partition { progress.progressFor(it)?.isEpisodeWatched(watchedPolicy) == true }
    }

    operator fun get(filter: EpisodeWatchFilter): List<VideoVariant> = when (filter) {
        EpisodeWatchFilter.All -> videos
        EpisodeWatchFilter.Watched -> byStatus.first
        EpisodeWatchFilter.Unwatched -> byStatus.second
    }
}

@Composable
internal fun EpisodeFilterButton(
    options: EpisodeWatchOptions,
    selected: EpisodeWatchFilter,
    onSelected: (EpisodeWatchFilter) -> Unit,
    modifier: Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val title = uiText(R.string.episode_filter_title)
    val active = selected != EpisodeWatchFilter.All
    Row(
        modifier = modifier.background(yummyActionSurfaceColor(selected = active), YummyRadii.actionShape)
            .semantics { role = Role.Button }
            .dpadClickable(YummyRadii.actionShape) { open = true }
            .heightIn(min = YummySizes.actionSize).padding(horizontal = YummySpacing.md, vertical = YummySpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.FilterList, title, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(selected.label(options), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    if (open) SettingsPickerDialog(
        title = title,
        options = EpisodeWatchFilter.entries,
        selected = selected,
        optionTitle = { it.label(options) },
        onSelected = onSelected,
        onDismiss = { open = false },
        compact = true,
    )
}

@Composable
private fun EpisodeWatchFilter.label(options: EpisodeWatchOptions): String {
    val label = when (this) {
        EpisodeWatchFilter.All -> uiText(R.string.ui_all)
        EpisodeWatchFilter.Watched -> uiText(R.string.ui_watched)
        EpisodeWatchFilter.Unwatched -> uiText(R.string.episode_filter_unwatched)
    }
    val coverage = remember(options, this) {
        val videos = options[this]
        videos.indices.episodeCoverage(videos::episodeKeyAt, videos::episodeNumberAt)
    }
    return coverage.annotate("$label (${coverage.count})")
}

@Composable
internal fun List<VideoVariant>.episodeAvailabilityText(): String {
    val coverage = remember(this) { episodeCoverage() }
    return coverage.annotate("${coverage.count} " + localizedEpisodesWord(coverage.count))
}

@Composable
internal fun VoicePickerDialog(
    voices: Map<String, List<VideoVariant>>,
    selected: String,
    onSelected: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = remember(voices) { voices.keys.toList() }
    val selectedIndex = options.indexOf(selected).coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex)
    val layout = pickerLayout(
        maximum = 460.dp,
        count = options.size,
        scroll = list,
        rowInsetsAndIcons = YummySpacing.sm * 2 + 24.dp + 10.dp,
        labelStyle = MaterialTheme.typography.bodyLarge,
        selectedIndex = selectedIndex,
    ) { voices.getValue(options[it]).voicePickerText() }
    ShelfDialog(
        maxPanelWidth = layout.panelWidth,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.ui_choose_voice),
        text = {
            ClientList(
                scroll = list,
                indicateOverflow = true,
                modifier = Modifier.articlePaging(list)
                    .heightIn(max = 420.dp),
                spacing = 4.dp,
            ) {
                itemsIndexed(options, key = { _, key -> key }) { index, key ->
                    val text = layout.measured[index] ?: voices.getValue(key).voicePickerText()
                    EpisodeVoiceRow(
                        title = text.label,
                        subtitle = text.subtitle.orEmpty(),
                        selected = key == selected,
                        onClick = { selectSettingsPickerOption(key, onSelected, onDismiss) },
                    )
                }
            }
        },
        confirmButton = null,
    )
}

@Composable
private fun List<VideoVariant>.voicePickerText() = PickerText(first().episodeVoiceTitle(), episodeAvailabilityText())

@Composable
internal fun VideoVariant.episodeVoiceTitle(): String =
    matchingDubbingTitle.ifBlank { uiText(R.string.client_unnamed_voice) }

internal fun VideoVariant.episodeSourceLabel(fallback: String): String =
    listOf(matchingDubbingTitle, player).filter(String::isNotBlank).distinct()
        .joinToString(" · ").ifBlank { fallback }

@Composable
private fun EpisodeVoiceRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    val shape = YummyRadii.actionShape
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = YummySizes.actionSize)
            .semantics { role = Role.RadioButton; this.selected = selected }
            .navigationEntryFocus(selected, title)
            .then(if (selected) Modifier.background(yummyActionSurfaceColor(selected = true), shape) else Modifier)
            .dpadClickable(shape, onClick)
            .padding(horizontal = YummySpacing.sm, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(YummySpacing.xxs)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
