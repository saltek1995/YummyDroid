package me.yummydroid.app.ui

import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.toOfflineFilterCatalog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummyActionBorder
import me.yummydroid.app.ui.theme.yummyActionContentColor
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceColor

@Composable
internal fun CatalogFiltersDialog(
    filters: BrowseFilters,
    remoteCatalog: FilterCatalog?,
    savedEntries: List<OfflineAnimeEntry>,
    errorMessage: String?,
    onApply: (BrowseFilters) -> Unit,
    onReset: () -> Unit,
    onRequestCatalog: () -> Unit,
    onDismiss: () -> Unit,
    isHistory: Boolean = false,
    genreTags: List<FilterOption> = emptyList(),
    loadOnDemand: Boolean = false,
    viewer: Long?,
    forcedOfflineMode: Boolean = false,
) {
    val isAuthorized = viewer != null && !forcedOfflineMode
    val layout = currentWindowLayout()
    val initial = remember(filters, isAuthorized, forcedOfflineMode, isHistory) {
        filters.normalizedForFiltersDialog(isAuthorized, forcedOfflineMode, isHistory)
    }
    var draft by remember(initial, isHistory) { mutableStateOf(initial) }
    var ranges by remember(initial, isHistory) { mutableStateOf(CatalogFilterRanges(initial)) }
    val result = ranges.applyTo(draft)
    var expanded by remember(initial, isHistory) { mutableStateOf("") }
    var advanced by remember(initial, isHistory, isAuthorized, forcedOfflineMode) {
        val lockedCount = if (forcedOfflineMode) 1 else 0
        val revealSelection = layout.phone || layout.hardwareKeyboard && !layout.television
        mutableStateOf(revealSelection && initial.advancedFilterCount(isAuthorized) > lockedCount)
    }
    val local = forcedOfflineMode || draft.offlineOnly
    val catalog = if (local || errorMessage != null && savedEntries.isNotEmpty()) {
        remember(savedEntries) { savedEntries.toOfflineFilterCatalog() }
    } else remoteCatalog
    val options = remember(catalog, initial, genreTags) {
        (catalog ?: FilterCatalog.Empty).withSelections(initial, genreTags)
    }
    val sortChoices = catalogSortChoices(isHistory, uiText(R.string.filter_history_order)) {
        uiText(it.catalogSortLabel())
    }
    val sections = draft.catalogFilterSections(options, isHistory, sortChoices, ranges, isAuthorized)
    val applyFocus = remember { FocusRequester() }
    val moveToApply = remember { { applyFocus.requestFocusSafely() } }
    val expand: (String) -> Unit = { expanded = it }

    ShelfDialog(
        maxPanelWidth = 640.dp,
        onDismissRequest = onDismiss,
        paneTitle = uiText(if (isHistory) R.string.history_filters else R.string.ui_filters),
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 620.dp).navigationVerticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isHistory) {
                    SettingsSwitchRow(
                        title = uiText(R.string.history_unfinished),
                        checked = draft.unfinishedOnly,
                        onCheckedChange = { draft = draft.copy(unfinishedOnly = it) },
                    )
                }
                for (section in sections) {
                    if (section.advanced && !advanced) break
                    key(section.id) {
                        when (section) {
                            is CatalogFilterGroup -> FilterAccordionSection(
                                id = section.id,
                                title = uiText(section.title),
                                options = section.options,
                                selected = section.selected,
                                expandedSection = expanded,
                                onExpandedChange = expand,
                                onToggle = { draft = section.toggle(it) },
                                onSideExit = moveToApply,
                                searchable = section.searchable,
                                active = section.active,
                                deferred = section.remote && catalog == null,
                                onRequestCatalog = onRequestCatalog.takeIf { section.remote && loadOnDemand && !local },
                                errorMessage = errorMessage,
                            )
                            is CatalogFilterRange -> CatalogRangeSection(
                                range = section,
                                expanded = expanded,
                                onExpand = expand,
                                onChange = { ranges = ranges.update(it) },
                                onSideExit = moveToApply,
                            )
                        }
                    }
                }
                when {
                    !advanced -> AdvancedFiltersButton(result.advancedFilterCount(isAuthorized)) { advanced = true }
                    forcedOfflineMode -> OfflineFilterNotice()
                    else -> SettingsSwitchRow(
                        title = uiText(R.string.ui_available_offline),
                        checked = draft.offlineOnly,
                        onCheckedChange = { draft = draft.copy(offlineOnly = it) },
                    )
                }
                if (!local && catalog != null && errorMessage != null) {
                    if (errorMessage.isNotBlank()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(top = YummySpacing.xs),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.34f),
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            shape = YummyRadii.smallShape,
                        ) {
                            Text(
                                readableLoadError(errorMessage),
                                modifier = Modifier.padding(YummySpacing.sm),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    DialogActionButton(uiText(R.string.ui_retry), onRequestCatalog, primary = true)
                }
            }
        },
        confirmButton = {
            FiltersDialogActions(
                activeCount = result.activeCount,
                applyFocusRequester = applyFocus,
                enabled = ranges.valid,
                onReset = {
                    onReset()
                    onDismiss()
                },
                onCancel = onDismiss,
                onApply = {
                    onApply(result.normalizedForFiltersDialog(isAuthorized, forcedOfflineMode, isHistory))
                    onDismiss()
                },
            )
        },
    )
}

@Composable
private fun CatalogRangeSection(
    range: CatalogFilterRange,
    expanded: String,
    onExpand: (String) -> Unit,
    onChange: (CatalogFilterRange) -> Unit,
    onSideExit: () -> Boolean,
) {
    val summary = when {
        range.reversed -> uiText(R.string.filter_range_reversed)
        !range.valid -> uiText(R.string.filter_range_bounds, range.bounds.first, range.bounds.last)
        else -> rangeSummary(range.start, range.end)
    }
    RangeAccordionSection(
        id = range.id,
        title = uiText(range.title),
        summary = summary,
        expandedSection = expanded,
        onExpandedChange = onExpand,
        startLabel = uiText(R.string.ui_from),
        endLabel = uiText(R.string.ui_to),
        startText = range.from,
        endText = range.to,
        keyboardType = if (range.decimal) KeyboardType.Decimal else KeyboardType.Number,
        sanitizeInput = when {
            currentWindowLayout().hardwareKeyboard -> { value -> value }
            range.decimal -> ::decimalInput
            else -> ::integerInput
        },
        onStartChange = { onChange(range.copy(from = it)) },
        onEndChange = { onChange(range.copy(to = it)) },
        onSideExit = onSideExit,
        invalid = !range.valid,
    )
}

@Composable
private fun OfflineFilterNotice() {
    Surface(
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Default.Cloud, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(
                text = uiText(R.string.ui_offline_only_downloaded_anime_are_shown),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FiltersDialogActions(
    applyFocusRequester: FocusRequester,
    onReset: () -> Unit,
    onCancel: () -> Unit,
    onApply: () -> Unit,
    activeCount: Int,
    enabled: Boolean,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val buttonRowWidth = if (activeCount > 0) 344.dp else 320.dp
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (maxWidth < 220.dp * scale && usePhoneLayout()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogActionIconButton(Icons.Default.RestartAlt, uiText(R.string.ui_reset), onReset)
                DialogActionButton(
                    text = uiText(R.string.ui_apply),
                    badgeText = activeCount.takeIf { it > 0 }?.toString(),
                    primary = true,
                    compact = true,
                    modifier = Modifier.weight(1f).focusRequester(applyFocusRequester),
                    enabled = enabled,
                    onClick = onApply,
                )
            }
        } else if (maxWidth < buttonRowWidth * scale) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            ) {
                SecondaryFiltersDialogActions(onReset, onCancel)
                DialogActionButton(
                    text = uiText(R.string.ui_apply),
                    badgeText = activeCount.takeIf { it > 0 }?.toString(),
                    primary = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(applyFocusRequester),
                    enabled = enabled,
                    onClick = onApply,
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SecondaryFiltersDialogAction(uiText(R.string.ui_reset), onReset)
                SecondaryFiltersDialogAction(uiText(R.string.ui_cancel), onCancel)
                DialogActionButton(
                    text = uiText(R.string.ui_apply),
                    badgeText = activeCount.takeIf { it > 0 }?.toString(),
                    primary = true,
                    compact = true,
                    modifier = Modifier
                        .weight(1.25f)
                        .focusRequester(applyFocusRequester),
                    enabled = enabled,
                    onClick = onApply,
                )
            }
        }
    }
}

@Composable
private fun SecondaryFiltersDialogActions(
    onReset: () -> Unit,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SecondaryFiltersDialogAction(uiText(R.string.ui_reset), onReset)
        SecondaryFiltersDialogAction(uiText(R.string.ui_cancel), onCancel)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.SecondaryFiltersDialogAction(
    text: String,
    onClick: () -> Unit,
) {
    DialogActionButton(
        text = text,
        modifier = Modifier.weight(1f),
        compact = true,
        onClick = onClick,
    )
}

@Composable
private fun AdvancedFiltersButton(activeCount: Int, onClick: () -> Unit) {
    if (usePhoneLayout()) {
        DialogMenuRow(
            icon = Icons.Default.Tune,
            label = uiText(R.string.ui_advanced_mode),
            badge = activeCount.takeIf { it > 0 }?.toString(),
            onClick = onClick,
        )
        return
    }
    val title = if (activeCount > 0) {
        "${uiText(R.string.ui_advanced_mode)} • $activeCount"
    } else {
        uiText(R.string.ui_advanced_mode)
    }
    val shape = YummyRadii.actionShape
    val selected = activeCount > 0
    val contentColor = yummyActionContentColor(selected = selected)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .selectedFilterModifier(selected, shape)
            .dpadClickable(shape, onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = contentColor,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = contentColor)
    }
}

@Composable
private fun Modifier.selectedFilterModifier(selected: Boolean, shape: RoundedCornerShape): Modifier {
    if (!selected) return this
    return this
        .background(yummyActionSurfaceColor(selected = true), shape)
        .border(yummyActionBorder(selected = true), shape)
}
