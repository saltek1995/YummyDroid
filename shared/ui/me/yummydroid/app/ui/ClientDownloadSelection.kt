package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.DownloadPlanBuildResult
import me.yummydroid.app.data.EpisodeCoverage
import me.yummydroid.app.data.episodeCoverage
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.focusTextColor
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummyActionBorder
import me.yummydroid.app.ui.theme.yummyActionContentColor
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceColor

@Composable
private fun DownloadPlanToggleMark(selected: Boolean) {
    Surface(
        color = yummyActionSurfaceColor(selected = selected),
        contentColor = yummyActionContentColor(selected = selected),
        border = yummyActionBorder(selected = selected),
        shape = YummyRadii.smallShape,
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                modifier = Modifier.padding(5.dp).size(16.dp),
            )
        } else {
            Box(modifier = Modifier.size(26.dp))
        }
    }
}

@Composable
private fun DownloadPlanProgressMessage(text: String) {
    Surface(
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = YummyRadii.smallShape,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        ) {
            LoadingIndicator()
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}


@Composable
internal fun DownloadPlanDialogContent(
    state: DownloadPlanDialogUiState,
    actions: DownloadPlanDialogUiActions,
) {
    val source = state.grid.source
    val inGrid = state.step == DownloadPlanStep.Episodes
    val title = when (state.step) {
        DownloadPlanStep.Voice -> uiText(R.string.ui_choose_voice)
        DownloadPlanStep.Source -> uiText(R.string.ui_source)
        DownloadPlanStep.Quality -> uiText(R.string.client_download_quality)
        DownloadPlanStep.Episodes -> uiText(R.string.ui_download_plan)
    }
    val onDismiss = if (inGrid) actions.onDismiss else ({ actions.onStepChange(DownloadPlanStep.Episodes) })
    val episodeScroll = key(source.key, source.provider) { rememberLazyListState() }
    var anchor by key(source.key, source.provider) { rememberSaveable { mutableIntStateOf(0) } }
    val loadingOptions = state.step == DownloadPlanStep.Quality && state.qualityOptions.isEmpty()
    val scroll = if (inGrid) episodeScroll else key(state.step, loadingOptions) {
        val first = when (state.step) {
            DownloadPlanStep.Voice -> state.voices.indexOfFirst { it.key == source.key }
            DownloadPlanStep.Source -> state.providers.indexOf(source)
            else -> state.qualityOptions.indexOf(state.selectedQuality)
        }
        rememberLazyListState(first.coerceAtLeast(0))
    }
    val submit = remember { FocusRequester() }
    WithDialogScroll(scroll) {
        // The chooser takes focus, then returns to the same grid and scroll position.
        key(state.step) {
            ShelfDialog(
                maxPanelWidth = 680.dp,
                onDismissRequest = onDismiss,
                paneTitle = title,
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                        if (inGrid) {
                            DownloadSelectionGrid(state, actions, scroll, submit, anchor) { anchor = it }
                        } else {
                            if (state.step == DownloadPlanStep.Quality) {
                                Text(uiText(R.string.client_download_quality_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            ClientList(scroll, Modifier.heightIn(max = 560.dp), spacing = YummySpacing.md) {
                                when (state.step) {
                                    DownloadPlanStep.Voice -> downloadPlanVoiceItems(state, actions)
                                    DownloadPlanStep.Source -> downloadPlanSourceItems(state, actions)
                                    else -> downloadPlanQualityItems(state, actions)
                                }
                            }
                        }
                    }
                },
                confirmButton = if (!inGrid) null else ({
                    DownloadPlanDialogActions(state, actions, submit)
                }),
            )
        }
    }
}

@Composable
private fun DownloadPlanDialogActions(
    state: DownloadPlanDialogUiState,
    actions: DownloadPlanDialogUiActions,
    submit: FocusRequester,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val grid = state.grid
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            maxItemsInEachRow = downloadPlanActionColumns(maxWidth, LocalDensity.current.fontScale),
        ) {
            val count = if (grid.source.available.isEmpty()) uiText(R.string.client_download_complete) else {
                val selected = remember(grid.source, grid.checked) {
                    grid.source.selected(grid.checked).episodeCoverage()
                }
                selected.annotate(uiText(R.string.client_download_selected, selected.count, grid.source.available.size))
            }
            Text(count, Modifier.weight(1f).align(Alignment.CenterVertically))
            DialogActionButton(
                text = uiText(R.string.ui_cancel),
                onClick = actions.onDismiss,
                compact = true,
            )
            DialogActionButton(
                text = uiText(R.string.ui_download),
                primary = true,
                modifier = Modifier.focusRequester(submit).navigationEntryFocus(
                    state.voices.size == 1 && grid.source.episodes.size == 1 && state.canSubmit,
                ),
                loading = state.preparing,
                enabled = state.canSubmit,
                onClick = actions.onConfirm,
            )
        }
    }
}

internal fun downloadPlanActionColumns(width: Dp, fontScale: Float): Int {
    val actionWidth = YummySpacing.md + 76.dp * fontScale.coerceAtLeast(1f)
    return when {
        width >= actionWidth * 3 + YummySpacing.sm * 2 -> 3
        width >= actionWidth * 2 + YummySpacing.sm -> 2
        else -> 1
    }
}

private fun LazyListScope.downloadPlanVoiceItems(
    state: DownloadPlanDialogUiState,
    actions: DownloadPlanDialogUiActions,
) {
    items(state.voices, key = { it.key }) { voice ->
        val available = remember(voice) { voice.selected(voice.available).episodeCoverage() }
        val selected = voice.key == state.grid.source.key
        DialogMenuRow(
            if (selected) Icons.Default.Check else Icons.Default.RecordVoiceOver,
            voice.label.ifBlank { uiText(R.string.client_unnamed_voice) },
            subtitle = available.annotate(uiText(R.string.client_download_available, available.count, voice.episodes.size)),
            preferred = selected,
            subtitleMaxLines = Int.MAX_VALUE,
            modifier = Modifier.semantics { this.selected = selected },
            onClick = { actions.onVoiceSelected(voice) },
        )
    }
}

private fun LazyListScope.downloadPlanSourceItems(
    state: DownloadPlanDialogUiState,
    actions: DownloadPlanDialogUiActions,
) {
    items(state.providers, key = { "${it.provider.playerId}:${it.provider.source}" }) { source ->
        val selected = source.key == state.grid.source.key && source.provider == state.grid.source.provider
        val available = remember(source) { source.selected(source.available).episodeCoverage() }
        DialogMenuRow(
            if (selected) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked,
            source.sourceTitle(state.providers),
            subtitle = available.annotate(uiText(R.string.client_download_available, available.count, source.episodes.size)),
            preferred = selected || (state.providers.first() == source && state.grid.source.key != source.key),
            subtitleMaxLines = Int.MAX_VALUE,
            modifier = Modifier.semantics { this.selected = selected },
            onClick = { actions.onSourceSelected(source) },
        )
    }
}

private fun LazyListScope.downloadPlanQualityItems(
    state: DownloadPlanDialogUiState,
    actions: DownloadPlanDialogUiActions,
) {
    if (state.qualityOptions.isEmpty()) {
        item { DownloadPlanQualityStatus(state, actions) }
        return
    }
    items(state.qualityOptions, key = { it.name }) { quality ->
        val selected = quality == state.selectedQuality
        DialogMenuRow(
            if (selected) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked,
            quality.downloadLabel(),
            preferred = selected || (state.qualityUnavailable && quality == state.qualityOptions.first()),
            modifier = Modifier.semantics { this.selected = selected },
            onClick = { actions.onQualitySelected(quality) },
        )
    }
}

@Composable
internal fun DownloadPlanQualityStatus(state: DownloadPlanDialogUiState, actions: DownloadPlanDialogUiActions) {
    when {
        state.qualityError != null -> {
            var ready by remember(state.retryAtMs) { mutableStateOf(state.retryAtMs <= System.currentTimeMillis()) }
            LaunchedEffect(state.retryAtMs) {
                kotlinx.coroutines.delay((state.retryAtMs - System.currentTimeMillis()).coerceAtLeast(0L))
                ready = true
            }
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                InlineErrorMessage(message = state.qualityError)
                DialogActionButton(uiText(R.string.ui_retry), actions.retry, enabled = ready)
            }
        }
        state.qualityOptions.isEmpty() -> DownloadPlanProgressMessage(uiText(R.string.ui_checking_available_quality))
        state.qualityUnavailable -> InlineErrorMessage(message = uiText(R.string.ui_selected_quality_is_unavailable))
        state.planResult != null -> DownloadPlanSummary(state.planResult)
    }
}

@Composable
internal fun DownloadMissingOnlyRow(
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = YummyRadii.actionShape
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selected) {
                    Modifier
                        .background(yummyActionSurfaceColor(selected = true), shape)
                        .border(yummyActionBorder(selected = true), shape)
                } else {
                    Modifier
                },
            )
            .semantics {
                role = Role.Checkbox
                toggleableState = ToggleableState(selected)
            }
            .dpadClickable(shape, onClick)
            .padding(horizontal = YummySpacing.md, vertical = YummySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        DownloadPlanToggleMark(selected = selected)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = uiText(R.string.ui_download_missing_episodes_only),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = uiText(R.string.ui_already_downloaded_episodes_with_the_same_quality_will_be_skipped),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DownloadPlanSummary(result: DownloadPlanBuildResult) {
    Surface(
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = YummyRadii.smallShape,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            DownloadPlanSummaryLine(
                title = uiText(R.string.ui_to_queue),
                value = "${result.scheduledCount} ${localizedEpisodesWord(result.scheduledCount)}",
                coverage = result.scheduledCoverage,
                accent = result.scheduledCount > 0,
            )
            DownloadPlanSummaryLine(
                title = uiText(R.string.ui_total_episodes),
                value = result.totalEpisodes.toString(),
                coverage = result.totalCoverage.takeUnless {
                    it.count == result.scheduledCount || it.count == result.alreadyDownloaded
                },
            )
            if (result.alreadyDownloaded > 0) {
                DownloadPlanSummaryLine(
                    title = uiText(R.string.ui_already_downloaded),
                    value = result.alreadyDownloaded.toString(),
                    coverage = result.downloadedCoverage,
                )
            }
            if (result.missingInSelectedVoices > 0) {
                DownloadPlanSummaryLine(
                    uiText(R.string.ui_not_available_in_selected_voices),
                    result.missingInSelectedVoices.toString(), coverage = result.missingVoiceCoverage,
                )
            }
            if (result.missingSelectedQuality > 0) {
                DownloadPlanSummaryLine(
                    uiText(R.string.ui_selected_quality_is_unavailable),
                    result.missingSelectedQuality.toString(), coverage = result.missingQualityCoverage,
                )
            }
            if (result.excludedByEpisodeSelection > 0) {
                DownloadPlanSummaryLine(
                    uiText(R.string.ui_excluded_by_ranges),
                    result.excludedByEpisodeSelection.toString(), coverage = result.excludedCoverage,
                )
            }
        }
    }
}

@Composable
private fun DownloadPlanSummaryLine(
    title: String,
    value: String,
    coverage: EpisodeCoverage? = null,
    accent: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = coverage?.annotate(value) ?: value,
            modifier = if (coverage?.ranges != null) Modifier.weight(1f) else Modifier,
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodyMedium,
            color = if (accent) focusTextColor() else MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Black,
        )
    }
}
