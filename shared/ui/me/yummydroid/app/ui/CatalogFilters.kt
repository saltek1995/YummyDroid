package me.yummydroid.app.ui

import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.toOfflineFilterCatalog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
    val initial = remember(filters, isAuthorized, forcedOfflineMode, isHistory) {
        filters.normalizedForFiltersDialog(isAuthorized, forcedOfflineMode, isHistory)
    }
    val editor = remember(initial, isHistory) { FilterDraft(initial) }
    val result = editor.ranges.applyTo(editor.draft)
    val advanced = rememberAdvancedFilters(initial, isHistory, isAuthorized, forcedOfflineMode)
    val source = filterSource(forcedOfflineMode || editor.draft.offlineOnly, savedEntries, remoteCatalog,
        errorMessage, loadOnDemand, onRequestCatalog)
    val options = remember(source.catalog, initial, genreTags) {
        (source.catalog ?: FilterCatalog.Empty).withSelections(initial, genreTags)
    }
    val sortChoices = catalogSortChoices(isHistory, uiText(R.string.filter_history_order)) {
        uiText(it.catalogSortLabel())
    }
    val sections = editor.draft.catalogFilterSections(options, isHistory, sortChoices, editor.ranges, isAuthorized)
    val applyFocus = remember { FocusRequester() }
    val moveToApply = remember { { applyFocus.requestFocusSafely() } }

    ShelfDialog(
        maxPanelWidth = 640.dp,
        onDismissRequest = onDismiss,
        paneTitle = uiText(if (isHistory) R.string.history_filters else R.string.ui_filters),
        text = {
            editor.Fields(sections, source, advanced.value, result.advancedFilterCount(isAuthorized),
                isHistory, forcedOfflineMode, moveToApply, onShowAdvanced = { advanced.value = true })
        },
        confirmButton = {
            FiltersDialogActions(
                activeCount = result.activeCount,
                applyFocusRequester = applyFocus,
                enabled = editor.ranges.valid,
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

private class FilterDraft(initial: BrowseFilters) {
    var draft by mutableStateOf(initial)
    var ranges by mutableStateOf(CatalogFilterRanges(initial))
    var expanded by mutableStateOf("")
}

private class FilterSource(
    val catalog: FilterCatalog?,
    val errorMessage: String?,
    val local: Boolean,
    val loadOnDemand: Boolean,
    val onRequestCatalog: () -> Unit,
)

@Composable
private fun filterSource(
    local: Boolean, savedEntries: List<OfflineAnimeEntry>, remoteCatalog: FilterCatalog?,
    errorMessage: String?, loadOnDemand: Boolean, onRequestCatalog: () -> Unit,
): FilterSource {
    val catalog = if (local || errorMessage != null && savedEntries.isNotEmpty()) {
        remember(savedEntries) { savedEntries.toOfflineFilterCatalog() }
    } else remoteCatalog
    return FilterSource(catalog, errorMessage, local, loadOnDemand, onRequestCatalog)
}

@Composable
private fun rememberAdvancedFilters(
    initial: BrowseFilters, isHistory: Boolean, isAuthorized: Boolean, forcedOfflineMode: Boolean,
): MutableState<Boolean> {
    val layout = currentWindowLayout()
    return remember(initial, isHistory, isAuthorized, forcedOfflineMode) {
        val lockedCount = if (forcedOfflineMode) 1 else 0
        val revealSelection = layout.phone || layout.hardwareKeyboard && !layout.television
        mutableStateOf(revealSelection && initial.advancedFilterCount(isAuthorized) > lockedCount)
    }
}

@Composable
private fun FilterDraft.Fields(
    sections: List<CatalogFilterSection>, source: FilterSource, advanced: Boolean, advancedCount: Int,
    isHistory: Boolean, forcedOfflineMode: Boolean, moveToApply: () -> Boolean, onShowAdvanced: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 620.dp).dialogVerticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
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
                Section(section, source, moveToApply)
            }
        }
        when {
            !advanced -> AdvancedFiltersButton(advancedCount, onShowAdvanced)
            forcedOfflineMode -> OfflineFilterNotice()
            else -> SettingsSwitchRow(
                title = uiText(R.string.ui_available_offline),
                checked = draft.offlineOnly,
                onCheckedChange = { draft = draft.copy(offlineOnly = it) },
            )
        }
        source.RetryNotice()
    }
}

@Composable
private fun FilterDraft.Section(
    section: CatalogFilterSection, source: FilterSource, moveToApply: () -> Boolean,
) {
    val expand: (String) -> Unit = { expanded = it }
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
            deferred = section.remote && source.catalog == null,
            onRequestCatalog = source.onRequestCatalog.takeIf { section.remote && source.loadOnDemand && !source.local },
            errorMessage = source.errorMessage,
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

@Composable
private fun FilterSource.RetryNotice() {
    if (local || catalog == null || errorMessage == null) return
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
    DialogActionGroup {
        DialogActionButton(uiText(R.string.ui_reset), onReset)
        DialogActionButton(uiText(R.string.ui_cancel), onCancel)
        DialogActionButton(
            text = uiText(R.string.ui_apply),
            badgeText = activeCount.takeIf { it > 0 }?.toString(),
            primary = true,
            modifier = Modifier.focusRequester(applyFocusRequester),
            enabled = enabled,
            onClick = onApply,
        )
    }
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
