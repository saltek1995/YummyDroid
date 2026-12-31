package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun PreferredQuality.downloadLabel(): String =
    if (this == PreferredQuality.Auto) uiText(R.string.client_download_original) else title

@Composable
internal fun DownloadSelectionGrid(
    state: DownloadPlanDialogUiState,
    actions: DownloadPlanDialogUiActions,
    scroll: LazyListState,
    submit: FocusRequester,
    anchor: Int,
    onAnchorChange: (Int) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Keep room for a complete episode row and the pager, even when the voice wraps.
        val scrollHeader = maxHeight < 340.dp * episodeTextScale()
        Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
            if (!scrollHeader) DownloadSelectionHeader(state, actions)
            DownloadSelectionPages(state, actions, scroll, submit, anchor, onAnchorChange, scrollHeader)
        }
    }
}

@Composable
private fun DownloadSelectionHeader(state: DownloadPlanDialogUiState, actions: DownloadPlanDialogUiActions) {
    val grid = state.grid
    val source = grid.source
    val checked = grid.checked
    val numbers = state.episodeRange
    val error = when {
        numbers.isBlank() -> null
        grid.invalidRange -> uiText(R.string.client_download_invalid)
        checked.isEmpty() -> uiText(R.string.client_download_missing)
        else -> null
    }
    val voice = source.label.ifBlank { uiText(R.string.client_unnamed_voice) }
    val provider = source.sourceTitle(state.providers)
    val chooseSource = state.providers.size > 1
    val quality = when {
        state.selectedQuality.height != null -> state.selectedQuality.title
        state.qualityOptions.singleOrNull() == PreferredQuality.Auto -> state.selectedQuality.downloadLabel()
        else -> uiText(R.string.client_download_quality)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 500.dp * episodeTextScale()
        val voiceRow: @Composable (Modifier) -> Unit = { modifier ->
            if (state.voices.size > 1) {
                DialogContentRow(modifier.navigationEntryFocus(true), { actions.onStepChange(DownloadPlanStep.Voice) }) {
                    Icon(Icons.Default.RecordVoiceOver, null, tint = MaterialTheme.colorScheme.primary)
                    Text(voice, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Default.ExpandMore, uiText(R.string.ui_choose_voice))
                }
            } else {
                Text(voice, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!wide && !chooseSource && state.qualityOptions.size == 1 && !state.qualityUnavailable &&
            compactSourceFits(maxWidth, voice, provider, quality)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
            ) {
                voiceRow(Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
                        Icon(Icons.Default.Dns, uiText(R.string.ui_source), Modifier.size(18.dp))
                        Text(provider, style = MaterialTheme.typography.labelLarge)
                    }
                    Text(quality, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            return@BoxWithConstraints
        }
        Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
            if (!wide) voiceRow(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                if (wide) voiceRow(Modifier.weight(1.35f))
                if (chooseSource) {
                    DialogContentRow(Modifier.weight(1.2f).navigationEntryFocus(state.voices.size == 1),
                        { actions.onStepChange(DownloadPlanStep.Source) }) {
                        Text(provider, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Default.ExpandMore, uiText(R.string.ui_source))
                    }
                } else {
                    Row(Modifier.weight(1.2f), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                        Icon(Icons.Default.Dns, uiText(R.string.ui_source), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(provider, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (state.qualityOptions.size > 1 || state.qualityUnavailable) {
                    DialogContentRow(Modifier.weight(1f), { actions.onStepChange(DownloadPlanStep.Quality) }) {
                        Text(quality, Modifier.weight(1f))
                        Icon(Icons.Default.ExpandMore, uiText(R.string.client_download_quality))
                    }
                } else {
                    Text(quality, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (source.episodes.size > 1) {
        DownloadSelectionTools(
            numbers, actions.onRangeChange, error, focusNumbers = state.voices.size == 1 && !chooseSource,
            canSelect = source.available.isNotEmpty(), canClear = checked.isNotEmpty() || numbers.isNotEmpty(),
            selectAll = { actions.onEpisodesSelected(source.available) }, clear = { actions.onEpisodesSelected(emptySet()) },
        )
    }
}

// Keep the full-width selector for long voice names. Its two icons, gaps and
// insets must still fit beside a passive two-line source summary.
@Composable
private fun compactSourceFits(width: Dp, voice: String, provider: String, quality: String): Boolean {
    val measure = rememberTextMeasurer()
    val typography = MaterialTheme.typography
    val name = measure.measure(voice, typography.bodyMedium, softWrap = false, maxLines = 1).size.width
    val source = measure.measure(provider, typography.labelLarge, softWrap = false, maxLines = 1).size.width
    val resolution = measure.measure(quality, typography.bodySmall, softWrap = false, maxLines = 1).size.width
    return with(LocalDensity.current) {
        name.toDp() + 48.dp + YummySpacing.md * 5 + maxOf(source.toDp() + 18.dp + YummySpacing.xs, resolution.toDp()) <= width
    }
}

@Composable
private fun ColumnScope.DownloadSelectionPages(
    state: DownloadPlanDialogUiState,
    actions: DownloadPlanDialogUiActions,
    scroll: LazyListState,
    submit: FocusRequester,
    anchor: Int,
    onAnchorChange: (Int) -> Unit,
    scrollHeader: Boolean,
) {
    val source = state.grid.source
    BoxWithConstraints(Modifier.weight(1f, fill = false).fillMaxWidth()) {
        val videos = source.episodes
        val layout = downloadEpisodeLayout(maxWidth, videos.size, anchor, episodeTextScale())
        val qualityStatus = state.qualityError != null || state.qualityUnavailable ||
            (state.planResult != null && state.planResult.scheduledCount < state.grid.checked.size)
        val headerRows = (if (source.hasLocalFiles) 1 else 0) + (if (qualityStatus) 1 else 0)
        val paged = layout.pageCount > 1
        val fullPageHeight = layout.heightFor(if (paged) layout.pageSize else videos.size) + 64.dp * headerRows
        val listHeight = if (paged) {
            // Reserve the same space on the final, partially filled page.
            Modifier.height(fullPageHeight)
        } else Modifier.heightIn(max = 560.dp)
        // A header above four rows can push the last row behind the footer in a short window.
        val spacing = if (headerRows > 0 && maxHeight < fullPageHeight) YummySpacing.xs else YummySpacing.sm
        Column(verticalArrangement = Arrangement.spacedBy(if (maxHeight < 180.dp) YummySpacing.xs else YummySpacing.sm)) {
            DownloadEpisodeRows(state, actions, scroll, submit, layout, qualityStatus, spacing, scrollHeader,
                Modifier.weight(1f, fill = false).then(listHeight))
            if (paged) {
                val focus = remember { List(3) { FocusRequester() } }
                var jumpOpen by remember { mutableStateOf(false) }
                var pendingFocus by remember { mutableStateOf<Int?>(null) }
                val keepFocus = LocalClientInput.current.mouse || showsKeyboardFocus()
                fun show(index: Int, slot: Int?) {
                    onAnchorChange(index)
                    val row = index % layout.pageSize / layout.columns
                    val target = when {
                        scrollHeader -> 1 + headerRows + row
                        row == 0 -> 0
                        else -> headerRows + row
                    }
                    scroll.requestScrollToItem(target)
                    if (keepFocus) pendingFocus = slot
                }
                EpisodePagerControls(
                    layout = layout,
                    videos = videos,
                    onJump = { jumpOpen = true },
                    focusModifier = { Modifier.focusRequester(focus[it - EpisodePreviousPageFocusSlot]) },
                    onPageSelected = { page, slot -> show(page * layout.pageSize, slot) },
                )
                if (jumpOpen) EpisodeJumpDialog(
                    videos = videos,
                    layout = layout,
                    onSelect = { index ->
                        jumpOpen = false
                        show(index, EpisodeJumpFocusSlot)
                    },
                    onClose = {
                        jumpOpen = false
                        if (keepFocus) pendingFocus = EpisodeJumpFocusSlot
                    },
                )
                EpisodeControlEffect(pendingFocus, layout.normalizedPage, enabled = pendingFocus != null) {
                    pendingFocus?.let { focus[it - EpisodePreviousPageFocusSlot].requestFocusSafely() }
                    pendingFocus = null
                }
            }
        }
    }
}

internal fun downloadEpisodeLayout(width: Dp, total: Int, anchor: Int, fontScale: Float): EpisodeGridLayout {
    val capacity = episodeGridColumns(width, 176.dp * fontScale).coerceAtMost(3)
    return episodeLayoutAtAnchor(width, total, anchor, fontScale, capacity)
}

@Composable
private fun DownloadEpisodeRows(
    state: DownloadPlanDialogUiState,
    actions: DownloadPlanDialogUiActions,
    scroll: LazyListState,
    submit: FocusRequester,
    layout: EpisodeGridLayout,
    qualityStatus: Boolean,
    spacing: Dp,
    scrollHeader: Boolean,
    modifier: Modifier,
) {
    val source = state.grid.source
    val checked = state.grid.checked
    val page = source.episodes.subList(layout.pageStart, layout.pageEnd)
    val columns = layout.columns
    val colors = MaterialTheme.colorScheme
    ClientList(scroll, modifier, indicateOverflow = true, spacing = spacing) {
        if (scrollHeader) {
            item("selection-tools") {
                Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
                    DownloadSelectionHeader(state, actions)
                }
            }
        }
        if (source.hasLocalFiles) {
            item("only-missing") {
                DownloadMissingOnlyRow(selected = state.onlyMissing, onClick = actions.onOnlyMissingToggle)
            }
        }
        if (qualityStatus) {
            item("quality-status") { DownloadPlanQualityStatus(state, actions) }
        }
        items((page.size + columns - 1) / columns) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                repeat(columns) { column ->
                    val video = page.getOrNull(row * columns + column)
                    if (video == null) {
                        Spacer(Modifier.weight(1f))
                        return@repeat
                    }
                    val saved = video.id in source.downloaded
                    val enabled = video.id in source.available
                    val active = video.id in checked
                    val icon = when {
                        saved && !enabled -> Icons.Default.DownloadDone
                        !enabled -> Icons.Default.Schedule
                        active -> Icons.Default.CheckBox
                        else -> Icons.Default.CheckBoxOutlineBlank
                    }
                    val tint = when {
                        active -> colors.primary.copy(alpha = 0.13f)
                        enabled -> colors.onSurface.copy(alpha = 0.05f)
                        else -> colors.onSurface.copy(alpha = 0.025f)
                    }
                    DialogMenuRow(
                        icon, if (video.episode.isBlank() && video.index <= 0) uiText(R.string.client_download_video, video.id)
                            else uiText(R.string.client_download_episode, video.shortEpisodeNumberLabel()),
                        subtitle = when {
                            saved -> uiText(R.string.ui_downloaded)
                            !enabled -> uiText(R.string.client_download_queued)
                            else -> null
                        },
                        enabled = enabled,
                        modifier = Modifier.weight(1f).background(tint, YummyRadii.actionShape)
                            .semantics { selected = active }
                            // Tab reaches the footer directly, arrow keys move between episodes.
                            .focusProperties { if (state.canSubmit) next = submit },
                    ) {
                        actions.onEpisodesSelected(if (active) checked - video.id else checked + video.id)
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadSelectionTools(
    numbers: String, onChange: (String) -> Unit, error: String?, focusNumbers: Boolean,
    canSelect: Boolean, canClear: Boolean, selectAll: () -> Unit, clear: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 460.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        ) {
            OutlinedTextField(
                numbers, onChange, Modifier.weight(1f).navigationEntryFocus(focusNumbers && canSelect), singleLine = true,
                colors = shelfFieldColors(),
                label = { Text(uiText(R.string.client_download_numbers)) }, placeholder = { Text("1–8, 12") },
                enabled = canSelect, isError = error != null, shape = YummyRadii.actionShape,
            )
            // The outlined field reserves half a label above the visible outline.
            val labelHeight = MaterialTheme.typography.bodySmall.lineHeight
            val action = Modifier.padding(top = with(LocalDensity.current) { labelHeight.toDp() / 2 })
            if (narrow) {
                DialogActionIconButton(Icons.Default.SelectAll, uiText(R.string.client_download_all), selectAll, action, enabled = canSelect)
                DialogActionIconButton(Icons.Default.Deselect, uiText(R.string.client_download_clear), clear, action, enabled = canClear)
            } else {
                DialogActionButton(uiText(R.string.client_download_all), selectAll, action, compact = true, enabled = canSelect)
                DialogActionButton(uiText(R.string.client_download_clear), clear, action, compact = true, enabled = canClear)
            }
        }
    }
    if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}
