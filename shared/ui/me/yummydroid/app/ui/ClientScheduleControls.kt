package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.yummyActionContentColor
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor

@Composable
internal fun ScheduleBroadcast.scheduleLabel(): String =
    if (number == null) uiText(labelResource) else uiText(labelResource, number)

internal fun ScheduleBroadcast.scheduleBadge(formatter: DateTimeFormatter): @Composable () -> Unit = {
    ScheduleTimeBadge(remember(time, formatter) { time.format(formatter) })
}

// The grid owns focus and scrolling outside the calendar. Inside it, both layouts
// use the same day model, actions, scope order, swipe handling and focus targets.
internal sealed interface ScheduleLayout {
    class Strip(
        val width: Dp,
        val focusEnabled: Boolean,
        val dayInput: Modifier,
        val focusEffect: @Composable (ScheduleCalendarRuntime) -> Unit,
        val onSide: (VisualGridDirection) -> Boolean,
        val onUp: () -> Boolean,
        val requestCalendar: () -> Boolean,
        val requestContent: () -> Boolean,
    ) : ScheduleLayout

    class Inline(
        val rowInput: Modifier,
        val menuInput: (() -> Unit) -> Modifier,
        val stepSection: (Int) -> Boolean,
        val scopeConfirmed: (ScheduleScope) -> Boolean,
        val enabled: Boolean,
        val refresh: () -> Unit,
    ) : ScheduleLayout
}

@Composable
internal fun ClientScheduleControls(
    page: SchedulePage,
    onSelectScope: (ScheduleScope) -> Unit,
    entry: FocusRequester,
    onSelectDay: (Long) -> Unit,
    layout: ScheduleLayout,
) {
    val calendar = page.listing.calendar
    val day = page.selectedGroup
    val filter = page.listing.access.filter(page.dayGroups, onSelectScope)
    when (layout) {
        is ScheduleLayout.Strip -> Column(verticalArrangement = Arrangement.spacedBy(ScheduleDayGap)) {
            // An empty filter removes the strip. Keep the handled request so restoring the
            // strip cannot replay an old Down event and steal focus from the selected tab.
            val handled = remember { mutableLongStateOf(0L) }
            ScheduleScopeSelector(
                filter, entry, layout, compact = layout.width < 360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f),
            )
            ScheduleNotice(filter)
            if (day != null) {
                ScheduleCalendarBlock(
                    calendar = calendar,
                    availableWidth = layout.width,
                    selectedEpochDay = day.epochDay,
                    handledFocusRequest = handled,
                    focusEnabled = layout.focusEnabled,
                    dayInput = layout.dayInput,
                    focusEffect = layout.focusEffect,
                    onExitUp = entry::requestFocusSafely,
                    onExitDown = layout.requestContent,
                    onSelectDay = onSelectDay,
                )
            } else if (filter.weekNotice == null && filter.selected != ScheduleScope.All) {
                val empty = scheduleEmptyState(filter.selected, noEntries = false) { filter.onSelect(ScheduleScope.All) }
                BrowseEmpty(
                    empty, Modifier.fillMaxWidth(),
                    Modifier.focusProperties { canFocus = layout.focusEnabled },
                )
            }
        }
        is ScheduleLayout.Inline -> Column(Modifier.fillMaxWidth()) {
            ScheduleInlineControls(calendar, day, filter, entry, onSelectDay, layout)
            ScheduleNotice(filter)
        }
    }
}

@Composable
private fun ScheduleNotice(filter: ScheduleFilter) {
    val notice = filter.weekNotice
    if (notice != null) {
        Text(
            text = notice,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun ScheduleInlineControls(
    calendar: ScheduleCalendarModel,
    day: ScheduleDayGroup?,
    filter: ScheduleFilter,
    entry: FocusRequester,
    onSelectDay: (Long) -> Unit,
    layout: ScheduleLayout.Inline,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val showClock = maxWidth >= 960.dp
        val showScopeTabs = maxWidth >= 800.dp
        Row(
            Modifier.fillMaxWidth().heightIn(min = ToolbarTarget).then(layout.rowInput),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        ) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                if (day != null) {
                    val current = calendar.dayKeys.indexOf(day.epochDay)
                    val previous = calendar.dayKeys.getOrNull(current - 1)
                    val next = calendar.dayKeys.getOrNull(current + 1)
                    DialogHeaderAction(
                        Icons.Default.ChevronLeft, uiText(R.string.schedule_previous_day),
                        { previous?.let(onSelectDay) },
                        Modifier.tabEdge(right = false, onStep = layout.stepSection), enabled = previous != null,
                    )
                    ScheduleDayMenu(
                        day, calendar, Modifier.weight(1f, fill = false).focusRequester(entry)
                            .tabEdge(left = previous == null, right = false, onStep = layout.stepSection),
                        layout.menuInput, onSelectDay,
                    )
                    DialogHeaderAction(
                        Icons.Default.ChevronRight, uiText(R.string.schedule_next_day),
                        { next?.let(onSelectDay) }, enabled = next != null,
                    )
                    if (showClock) Text(
                        uiText(R.string.schedule_local_time), Modifier.padding(start = YummySpacing.sm),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            ScheduleScopeSelector(
                filter, entry.takeIf { day == null }, layout, compact = !showClock, showTabs = showScopeTabs,
            )
            DialogHeaderAction(
                Icons.Default.Refresh, uiText(R.string.schedule_refresh), layout.refresh,
                Modifier.tabEdge(left = false, onStep = layout.stepSection), enabled = layout.enabled,
            )
        }
    }
}

@Composable
private fun ScheduleScopeSelector(
    filter: ScheduleFilter,
    entry: FocusRequester?,
    layout: ScheduleLayout,
    compact: Boolean,
    showTabs: Boolean = true,
) {
    val scope = filter.selected
    val enabled = layout !is ScheduleLayout.Inline || layout.enabled
    val active = remember { FocusRequester() }
    val selectedModifier = Modifier.focusRequester(active)
        .then(if (entry != null) Modifier.focusRequester(entry) else Modifier)
    val group = when (layout) {
        is ScheduleLayout.Strip -> Modifier.widthIn(max = 520.dp).fillMaxWidth()
        is ScheduleLayout.Inline -> {
            var focused by remember { mutableStateOf(false) }
            // Resizing replaces the control. Only restore focus if it was inside the selector.
            val restoreFocus = remember(showTabs) { focused }
            LaunchedEffect(showTabs) { if (restoreFocus) active.requestFocusSafely() }
            Modifier.onFocusChanged { focused = it.hasFocus }.focusGroup()
                .tabEdge(left = entry != null, right = false, onStep = layout.stepSection)
        }
    }
    val options = ScheduleScope.visible(filter.hasLibrary)
    if (!showTabs && layout is ScheduleLayout.Inline) {
        ScheduleScopeMenu(scope, filter.onSelect, group.then(selectedModifier), enabled, options, layout.menuInput)
        return
    }

    ScheduleScopeTabs(filter, layout, compact, enabled, options, group, selectedModifier)
}

@Composable
private fun ScheduleScopeTabs(
    filter: ScheduleFilter, layout: ScheduleLayout, compact: Boolean, enabled: Boolean,
    options: List<ScheduleScope>, modifier: Modifier, selectedModifier: Modifier,
) {
    val scope = filter.selected
    val current = options.indexOf(scope).coerceAtLeast(0)
    val motion = rememberTabMotion(current, options.size)
    val focus = remember { ScheduleScope.entries.associateWith { FocusRequester() } }
    fun step(index: Int): Boolean {
        val target = options.getOrNull(index) ?: return false
        if (enabled && focus.getValue(target).requestFocusSafely()) filter.onSelect(target)
        return true
    }
    Row(
        modifier.selectableGroup().tabSwipe(motion, enabled) { direction ->
            val target = options.getOrNull(current + direction) ?: return@tabSwipe false
            filter.onSelect(target)
            // A first library request can fail. Only move the indicator on confirmation.
            layout !is ScheduleLayout.Inline || layout.scopeConfirmed(target)
        },
        horizontalArrangement = Arrangement.spacedBy(
            if (layout is ScheduleLayout.Strip && compact) YummySpacing.xs else YummySpacing.sm,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { index, option ->
            key(option) {
                val selected = option == scope
                val sizing = if (layout is ScheduleLayout.Strip) Modifier.weight(option.tabWeight, fill = false) else Modifier
                val input = Modifier.scopeTabInput(layout, filter, index) { target -> step(target) }
                CatalogListTab(
                    text = uiText(option.label),
                    selected = selected, onClick = { filter.onSelect(option) },
                    modifier = sizing.focusRequester(focus.getValue(option))
                        .then(if (selected) selectedModifier else Modifier).then(input),
                    motion = motion, index = index, compact = compact, enabled = enabled,
                )
            }
        }
    }
}

private val ScheduleScope.tabWeight
    get() = when (this) {
        ScheduleScope.All -> 0.60f
        ScheduleScope.Library -> 1.34f
        ScheduleScope.MyWeek -> 1.06f
    }

private fun Modifier.scopeTabInput(
    layout: ScheduleLayout,
    filter: ScheduleFilter,
    index: Int,
    step: (Int) -> Boolean,
): Modifier = when (layout) {
    is ScheduleLayout.Strip -> focusProperties { canFocus = layout.focusEnabled }
        .scheduleDayTileKeyNavigation(
            onMovePrevious = { step(index - 1) || layout.onSide(VisualGridDirection.Left) },
            onMoveNext = { step(index + 1) || layout.onSide(VisualGridDirection.Right) },
            onExitUp = layout.onUp,
            onExitDown = { filter.groups.isNotEmpty() && layout.requestCalendar() },
        )
    is ScheduleLayout.Inline -> tabEdge { direction -> step(index + direction) }
}

@Composable
private fun ScheduleScopeMenu(
    scope: ScheduleScope, select: (ScheduleScope) -> Unit, modifier: Modifier, enabled: Boolean,
    options: List<ScheduleScope>, menuInput: (() -> Unit) -> Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val shape = YummyRadii.actionShape
    Box(modifier) {
        Row(
            Modifier.height(40.dp).background(yummyActionSurfaceColor(selected = false), shape)
                .semantics { if (!enabled) disabled() }
                .dpadClickable(shape) { if (enabled) expanded = true }.padding(horizontal = YummySpacing.md),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(uiText(scope.label), style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Icon(Icons.Default.KeyboardArrowDown, uiText(R.string.schedule_choose_scope), Modifier.size(20.dp))
        }
        DropdownMenu(
            expanded, onDismissRequest = { expanded = false },
            modifier = menuInput { expanded = false },
            shape = shape, containerColor = MaterialTheme.colorScheme.surface,
        ) {
            options.forEach { option ->
                val active = option == scope
                DropdownMenuItem(
                    enabled = enabled,
                    text = { Text(uiText(option.label)) },
                    modifier = Modifier.semantics { selected = active },
                    trailingIcon = { if (active) Icon(Icons.Default.Check, null, Modifier.size(18.dp)) },
                    onClick = { expanded = false; select(option) },
                )
            }
        }
    }
}

@Composable
private fun ScheduleDayMenu(
    day: ScheduleDayGroup, calendar: ScheduleCalendarModel, modifier: Modifier,
    menuInput: (() -> Unit) -> Modifier, select: (Long) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    val todayLabel = uiText(R.string.ux_today)
    val tomorrowLabel = uiText(R.string.schedule_tomorrow)
    val titles = remember(calendar, today, todayLabel, tomorrowLabel) {
        calendar.dayGroups.associate { group ->
            group.date to group.date.scheduleDayTitle(today, calendar.locale, todayLabel, tomorrowLabel)
        }
    }
    val shape = YummyRadii.actionShape
    Box(modifier) {
        Row(
            Modifier.height(40.dp).background(yummyActionSurfaceColor(selected = true), shape)
                .dpadClickable(shape) { expanded = true }.padding(horizontal = YummySpacing.md),
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tint = yummyActionContentColor(selected = true)
            Text(titles.getValue(day.date), Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ScheduleCount(day.items.size)
            Icon(Icons.Default.KeyboardArrowDown, uiText(R.string.schedule_choose_day), Modifier.size(20.dp), tint = tint)
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false },
            modifier = Modifier.width(280.dp).heightIn(max = 360.dp)
                .then(menuInput { expanded = false }), shape = shape,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            calendar.dayGroups.forEach { option ->
                val active = option.date == day.date
                DropdownMenuItem(
                    text = { Text(titles.getValue(option.date), color = yummyActionContentColor(selected = active)) },
                    onClick = { expanded = false; select(option.epochDay) },
                    modifier = Modifier.semantics { selected = active },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (active) Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                            ScheduleCount(option.items.size)
                        }
                    },
                )
            }
        }
    }
}

internal fun LocalDate.scheduleDayTitle(
    today: LocalDate, locale: Locale, todayLabel: String, tomorrowLabel: String,
): String {
    val day = when (this) {
        today -> todayLabel
        today.plusDays(1) -> tomorrowLabel
        else -> dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, locale)
            .trimEnd('.').replaceFirstChar { it.uppercase(locale) }
    }
    val date = format(DateTimeFormatter.ofPattern(if (year == today.year) "d MMMM" else "d MMMM yyyy", locale))
    return "$day, $date"
}
