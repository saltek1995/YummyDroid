package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyColors
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.yummyActionBorder
import me.yummydroid.app.ui.theme.yummyActionContentColor
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor

@Composable
internal fun AccordionHeader(
    title: String,
    modifier: Modifier = Modifier,
    summary: String = "",
    expanded: Boolean,
    active: Boolean,
    onClick: () -> Unit,
    sectionHeader: Boolean = false,
) {
    val shape = YummyRadii.actionShape
    val contentColor = if (sectionHeader) MaterialTheme.colorScheme.primary else yummyActionContentColor(selected = active)
    val surface = if (sectionHeader) {
        Modifier.background(MaterialTheme.colorScheme.surface, shape)
    } else {
        Modifier.background(yummyActionSurfaceColor(selected = active), shape)
            .border(yummyActionBorder(selected = active), shape)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (sectionHeader) 48.dp else 58.dp)
            .then(surface)
            .semantics {
                role = Role.Button
                if (expanded) collapse { onClick(); true } else expand { onClick(); true }
            }
            .dpadClickable(shape, onClick)
            .padding(horizontal = 12.dp, vertical = if (sectionHeader) 6.dp else 9.dp),
    ) {
        AccordionHeaderText(title, summary, active, sectionHeader)
        Icon(
            imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun BoxScope.AccordionHeaderText(
    title: String,
    summary: String,
    active: Boolean,
    sectionHeader: Boolean,
) {
    val alignment = if (sectionHeader) TextAlign.Center else TextAlign.Start
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .align(Alignment.Center)
            .padding(start = if (sectionHeader) 32.dp else 0.dp, end = 32.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            textAlign = alignment,
            style = if (sectionHeader) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = if (sectionHeader) MaterialTheme.colorScheme.onSurface else yummyActionContentColor(selected = active),
            modifier = Modifier.fillMaxWidth(),
        )
        if (summary.isNotBlank()) {
            Text(
                text = summary,
                textAlign = alignment,
                style = MaterialTheme.typography.bodySmall,
                color = accordionSummaryColor(active),
                maxLines = if (active && usePhoneLayout()) 3 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun accordionSummaryColor(active: Boolean) = if (active) {
    if (isLightAppearance()) MaterialTheme.colorScheme.primary else YummyColors.focus.copy(alpha = 0.82f)
} else {
    MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
internal fun SelectableFilterRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    onSideExit: (() -> Boolean)? = null,
    singleChoice: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .onHorizontalFilterExit(onSideExit)
            .semantics {
                if (singleChoice) {
                    role = Role.RadioButton
                    this.selected = selected
                } else {
                    role = Role.Checkbox
                    toggleableState = ToggleableState(selected)
                }
            }
            .dpadClickable(YummyRadii.actionShape, onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (singleChoice) RadioButton(selected = selected, onClick = null)
        else Checkbox(checked = selected, onCheckedChange = null)
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = YummySpacing.sm),
        )
    }
}

private val localizedFilterGroups = setOf("status", "seasons", "translates", "user_marks", "excluded_user_marks")
private val singleChoiceFilterGroups = setOf("sort", "status", "seasons", "types", "age")

@Composable
internal fun FilterAccordionSection(
    id: String,
    title: String,
    options: List<FilterOption>,
    selected: Set<String>,
    expandedSection: String,
    onExpandedChange: (String) -> Unit,
    onToggle: (FilterOption) -> Unit,
    onSideExit: () -> Boolean,
    searchable: Boolean = false,
    active: Boolean = selected.isNotEmpty(),
    deferred: Boolean = false,
    onRequestCatalog: (() -> Unit)? = null,
    errorMessage: String? = null,
) {
    if (options.isEmpty() && onRequestCatalog == null) return

    val sortedOptions = sortedFilterOptions(id, options)
    val expanded = expandedSection == id
    AccordionHeader(
        title = title,
        summary = filterSelectionLabel(sortedOptions, selected),
        expanded = expanded,
        active = active,
        onClick = {
            onExpandedChange(if (expanded) "" else id)
            if (!expanded && deferred && errorMessage == null) onRequestCatalog?.invoke()
        },
    )
    if (!expanded) return
    FilterOptionsStatus(deferred, options.isEmpty(), errorMessage, onRequestCatalog)
    FilterOptions(id, sortedOptions, selected, searchable, onToggle, onSideExit)
}

@Composable
private fun filterSelectionLabel(options: List<FilterOption>, selected: Set<String>): String {
    if (selected.isEmpty()) return uiText(R.string.ui_all)
    return selectedOptionSummary(options, selected).ifBlank { "${selected.size} ${uiText(R.string.ui_selected)}" }
}

@Composable
private fun sortedFilterOptions(id: String, options: List<FilterOption>): List<FilterOption> {
    val locale = LocalUiLanguage.current.locale
    val sorted = remember(id, options, locale) {
        if (id == "sort") options else options.sortedByTitle(locale)
    }
    return if (id in localizedFilterGroups) sorted.map { option ->
        option.catalogOptionLabel(id)?.let { option.copy(title = uiText(it)) } ?: option
    } else sorted
}

@Composable
private fun FilterOptionsStatus(
    deferred: Boolean, empty: Boolean, errorMessage: String?, onRequestCatalog: (() -> Unit)?,
) {
    if (deferred) {
        DialogMenuRow(
            icon = Icons.Default.Refresh,
            label = uiText(if (errorMessage == null) R.string.ui_loading else R.string.ui_retry),
            subtitle = errorMessage,
            loading = errorMessage == null,
            onClick = { onRequestCatalog?.invoke() },
        )
    } else if (empty) {
        Text(uiText(R.string.ui_nothing_found), modifier = Modifier.padding(YummySpacing.sm))
    }
}

@Composable
private fun FilterOptions(
    id: String, sortedOptions: List<FilterOption>, selected: Set<String>, searchable: Boolean,
    onToggle: (FilterOption) -> Unit, onSideExit: () -> Boolean,
) {
    if (sortedOptions.isEmpty()) return
    val layout = currentWindowLayout()
    var query by remember(id) { mutableStateOf("") }
    val visibleOptions = remember(sortedOptions, query, searchable) {
        visibleFilterOptions(sortedOptions, query, searchable)
    }
    FilterOptionsColumn {
        if (searchable) {
            FilterSearch(query, { query = it }, visibleOptions.isEmpty(), layout.television, onSideExit)
        }
        val row: @Composable (FilterOption) -> Unit = { option ->
            SelectableFilterRow(
                title = option.title,
                selected = option.value in selected,
                singleChoice = id in singleChoiceFilterGroups,
                onClick = { onToggle(option) },
                onSideExit = onSideExit,
            )
        }
        val desktop = layout.hardwareKeyboard && !layout.phone && !layout.television
        if (searchable && desktop && visibleOptions.size > 6) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                items(visibleOptions, key = { it.value }) { row(it) }
            }
        } else {
            visibleOptions.forEach { row(it) }
        }
    }
}

@Composable
private fun FilterSearch(
    query: String, onChange: (String) -> Unit, empty: Boolean, television: Boolean, onSideExit: () -> Boolean,
) {
    var editing by remember(television) { mutableStateOf(!television) }
    val field = remember { FocusRequester() }
    if (!editing) {
        DialogActionButton(uiText(R.string.ux_find_genre), onClick = { editing = true }, compact = true)
        return
    }
    FilterSearchField(query, onChange, onSideExit, field)
    LaunchedEffect(television) { if (television) field.requestFocusSafely() }
    if (!empty) return
    if (!television) {
        Text(uiText(R.string.ui_nothing_found), modifier = Modifier.padding(YummySpacing.sm))
    } else {
        DialogActionButton(uiText(R.string.ui_clear), onClick = {
            onChange("")
            field.requestFocusSafely()
        })
    }
}

@Composable
private fun FilterOptionsColumn(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content()
    }
}

@Composable
private fun FilterSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onSideExit: () -> Boolean,
    requester: FocusRequester,
) {
    val phone = usePhoneLayout()
    val television = currentWindowLayout().television
    val focus = LocalFocusManager.current
    OutlinedTextField(
        colors = shelfFieldColors(),
        shape = YummyRadii.actionShape,
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        placeholder = { Text(uiText(R.string.ui_search)) },
        keyboardOptions = if (phone) KeyboardOptions(imeAction = ImeAction.Done) else KeyboardOptions.Default,
        trailingIcon = if (phone && query.isNotEmpty()) {
            {
                FieldAction(Icons.Default.Clear, uiText(R.string.ui_clear), {
                    onQueryChange("")
                    requester.requestFocusSafely()
                })
            }
        } else null,
        modifier = Modifier.focusRequester(requester).navigationFocusTarget(textInput = true, onHorizontalExit = onSideExit)
            .navigationKeyPolicy { event ->
                television && event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown &&
                    focus.moveFocus(FocusDirection.Down)
            }
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

private fun visibleFilterOptions(
    options: List<FilterOption>,
    query: String,
    searchable: Boolean,
): List<FilterOption> {
    if (!searchable || query.isBlank()) return options
    val trimmedQuery = query.trim()
    return options.filter { option ->
        option.title.contains(trimmedQuery, ignoreCase = true) ||
            option.value.contains(trimmedQuery, ignoreCase = true)
    }
}

internal fun Modifier.onHorizontalFilterExit(onExit: (() -> Boolean)?): Modifier {
    if (onExit == null) return this
    return navigationKeyPolicy { event ->
        if (!event.isHorizontalFilterExit()) return@navigationKeyPolicy false
        onExit()
    }
}

internal fun KeyEvent.isHorizontalFilterExit(): Boolean {
    return type == KeyEventType.KeyDown && (key == Key.DirectionLeft || key == Key.DirectionRight)
}

internal fun Modifier.horizontalEdgeFocusHints(
    index: Int,
    total: Int,
    leftExit: FocusRequester? = null,
    rightExit: FocusRequester? = null,
): Modifier {
    if (total <= 0 || index < 0) return this
    val isFirst = index == 0
    val isLast = index >= total - 1
    return focusProperties {
        if (isFirst && leftExit != null) left = leftExit
        if (isLast && rightExit != null) right = rightExit
    }
}

@Composable
internal fun rangeSummary(from: Number?, to: Number?): String {
    val start = from.filterText()
    val end = to.filterText()
    return when {
        start.isBlank() && end.isBlank() -> uiText(R.string.ui_all)
        start.isNotBlank() && end.isNotBlank() -> "$start - $end"
        start.isNotBlank() -> "${uiText(R.string.ui_from_dba126)} $start"
        else -> "${uiText(R.string.ui_to_7618b0)} $end"
    }
}

@Composable
internal fun RangeAccordionSection(
    id: String,
    title: String,
    summary: String,
    expandedSection: String,
    onExpandedChange: (String) -> Unit,
    startLabel: String,
    endLabel: String,
    startText: String,
    endText: String,
    keyboardType: KeyboardType,
    sanitizeInput: (String) -> String,
    onStartChange: (String) -> Unit,
    onEndChange: (String) -> Unit,
    onSideExit: () -> Boolean,
    invalid: Boolean = false,
) {
    val expanded = expandedSection == id
    var localStart by remember(id, startText) { mutableStateOf(startText) }
    var localEnd by remember(id, endText) { mutableStateOf(endText) }
    AccordionHeader(
        title = title,
        summary = summary,
        expanded = expanded,
        active = startText.isNotBlank() || endText.isNotBlank(),
        onClick = { onExpandedChange(if (expanded) "" else id) },
    )
    if (!expanded) return

    RangeFilterFields(
        invalid = invalid,
        startValue = localStart,
        endValue = localEnd,
        startLabel = startLabel,
        endLabel = endLabel,
        keyboardType = keyboardType,
        sanitizeInput = sanitizeInput,
        onStartValueChange = { sanitized ->
            localStart = sanitized
            onStartChange(sanitized)
        },
        onEndValueChange = { sanitized ->
            localEnd = sanitized
            onEndChange(sanitized)
        },
        onSideExit = onSideExit,
    )
}

@Composable
private fun RangeFilterFields(
    invalid: Boolean,
    startValue: String,
    endValue: String,
    startLabel: String,
    endLabel: String,
    keyboardType: KeyboardType,
    sanitizeInput: (String) -> String,
    onStartValueChange: (String) -> Unit,
    onEndValueChange: (String) -> Unit,
    onSideExit: () -> Boolean,
) {
    val phone = usePhoneLayout()
    Layout(
        modifier = Modifier.fillMaxWidth().padding(horizontal = YummySpacing.xs),
        content = {
            RangeFilterField(
                invalid = invalid,
                value = startValue,
                onValueChange = { value -> onStartValueChange(sanitizeInput(value)) },
                label = startLabel,
                keyboardType = keyboardType,
                imeAction = if (phone) ImeAction.Next else ImeAction.Default,
                onSideExit = onSideExit,
            )
            RangeFilterField(
                invalid = invalid,
                value = endValue,
                onValueChange = { value -> onEndValueChange(sanitizeInput(value)) },
                label = endLabel,
                keyboardType = keyboardType,
                imeAction = if (phone) ImeAction.Done else ImeAction.Default,
                onSideExit = onSideExit,
            )
        },
    ) { (start, end), constraints ->
        // Keep both fields mounted, including focus and cursor, when the window changes width.
        val gap = YummySpacing.sm.roundToPx()
        val width = constraints.maxWidth
        val stacked = width < 248.dp.toPx() * fontScale.coerceAtLeast(1f)
        val firstWidth = if (stacked) width else (width - gap) / 2
        val secondX = if (stacked) 0 else firstWidth + gap
        val from = start.measure(constraints.copy(minWidth = firstWidth, maxWidth = firstWidth))
        val to = end.measure(constraints.copy(minWidth = width - secondX, maxWidth = width - secondX))
        val secondY = if (stacked) from.height + gap else 0
        layout(width, maxOf(from.height, secondY + to.height)) {
            from.placeRelative(0, 0)
            to.placeRelative(secondX, secondY)
        }
    }
}

@Composable
private fun RangeFilterField(
    invalid: Boolean,
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    keyboardType: KeyboardType,
    imeAction: ImeAction,
    onSideExit: () -> Boolean,
) {
    OutlinedTextField(
        colors = shelfFieldColors(),
        shape = YummyRadii.actionShape,
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        isError = invalid,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        modifier = Modifier.navigationFocusTarget(textInput = true, onHorizontalExit = onSideExit)
            .padding(2.dp)
            .defaultMinSize(minWidth = 0.dp),
    )
}
