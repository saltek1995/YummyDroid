package me.yummydroid.app.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.HorizontalScrollEdgeVisibility
import me.yummydroid.app.ui.components.horizontalScrollEdgeContentFade
import me.yummydroid.app.ui.components.physicalEdgeContentFade
import me.yummydroid.app.ui.components.rememberHorizontalScrollEdgeVisibility
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummyActionContentColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

// ScheduleCalendar
@Composable
internal fun ScheduleCalendarBlock(
    calendar: ScheduleCalendarModel,
    availableWidth: Dp,
    selectedEpochDay: Long,
    modifier: Modifier = Modifier,
    handledFocusRequest: MutableLongState = remember { mutableLongStateOf(0L) },
    focusEnabled: Boolean = true,
    dayInput: Modifier = Modifier,
    focusEffect: @Composable (ScheduleCalendarRuntime) -> Unit = {},
    onCalendarFocusChanged: (Boolean) -> Unit = {},
    onExitUp: () -> Boolean,
    onExitDown: () -> Boolean,
    onSelectDay: (Long) -> Unit,
) {
    val runtime = rememberScheduleCalendarRuntime(
        availableWidth = availableWidth,
        calendar = calendar,
        selectedEpochDay = selectedEpochDay,
        handledFocusRequest = handledFocusRequest,
        onSelectDay = onSelectDay,
        dayInput = dayInput,
    )
    ScheduleCalendarEffects(runtime)
    focusEffect(runtime)
    ScheduleCalendarContent(
        runtime = runtime,
        modifier = modifier,
        focusEnabled = focusEnabled,
        onCalendarFocusChanged = onCalendarFocusChanged,
        onExitUp = { runtime.exitCalendar(onExitUp) },
        onExitDown = { runtime.exitCalendar(onExitDown) },
    )
}

// ScheduleCalendarRuntime
internal class ScheduleCalendarRuntime(
    val calendar: ScheduleCalendarModel,
    val selectedEpochDay: Long,
    val listState: LazyListState,
    val today: LocalDate,
    private val density: Density,
    val widths: ScheduleDayWidths,
    val focusRequester: FocusRequester,
    private val navigationEpochDayState: MutableLongState,
    private val pendingSelectionEpochDayState: MutableLongState,
    private val handledFocusRequestNonceState: MutableLongState,
    private val onSelectDay: (Long) -> Unit,
    val dayInput: Modifier,
) {
    val dayKeys = calendar.dayKeys
    val dayGroups = calendar.dayGroups
    val entries = calendar.entries
    val monthSlotWidthPx = with(density) { scheduleCalendarDayLayerBackwardEdgeInset(ScheduleDayGap).toPx() }
    private val edgeFadeWidthPx = with(density) { ScheduleCalendarEdgeFadeWidth.toPx() }

    var navigationEpochDay: Long
        get() = navigationEpochDayState.longValue
        set(value) {
            navigationEpochDayState.longValue = value
        }

    var handledFocusRequestNonce: Long
        get() = handledFocusRequestNonceState.longValue
        set(value) {
            handledFocusRequestNonceState.longValue = value
        }

    private var pendingSelectionEpochDay: Long
        get() = pendingSelectionEpochDayState.longValue
        set(value) {
            pendingSelectionEpochDayState.longValue = value
        }

    fun selectedDayIndex(): Int {
        return dayGroups.indexOfFirst { group -> group.epochDay == navigationEpochDay }
            .takeIf { index -> index >= 0 }
            ?: dayGroups.indexOfFirst { group -> group.epochDay == selectedEpochDay }
                .takeIf { index -> index >= 0 }
            ?: 0
    }

    suspend fun scrollToDayStart(dayIndex: Int) {
        val entryIndex = calendarEntryIndexForDay(dayIndex)
        val scrollOffset = -navigationViewportStartPx(listState.layoutInfo.viewportSize.width)
        listState.scrollToItem(entryIndex, scrollOffset)
    }

    fun selectDayAt(targetIndex: Int, moveFocus: Boolean): Boolean {
        if (dayGroups.isEmpty()) return true
        val boundedIndex = targetIndex.coerceIn(dayGroups.indices)
        val targetDay = dayGroups[boundedIndex].epochDay
        navigationEpochDay = targetDay
        pendingSelectionEpochDay = targetDay
        requestDayVisible(boundedIndex, direction = 0)
        if (moveFocus) focusRequester.requestFocusSafely()
        if (targetDay != selectedEpochDay) onSelectDay(targetDay)
        return true
    }

    fun moveSelectedDay(delta: Int): Boolean {
        val requestedIndex = selectedDayIndex()
        val targetIndex = scheduleCalendarTargetDayIndex(
            itemCount = dayGroups.size,
            currentIndex = requestedIndex,
            delta = delta,
        ) ?: return true
        if (targetIndex == requestedIndex) {
            focusRequester.requestFocusSafely()
            return true
        }
        val targetDay = dayGroups[targetIndex].epochDay
        navigationEpochDay = targetDay
        pendingSelectionEpochDay = targetDay
        requestDayVisible(targetIndex, direction = delta)
        if (targetDay != selectedEpochDay) onSelectDay(targetDay)
        focusRequester.requestFocusSafely()
        return true
    }

    fun exitCalendar(onExit: () -> Boolean): Boolean {
        pendingSelectionEpochDay = NoPendingScheduleCalendarSelection
        onExit()
        return true
    }

    fun synchronizeSelectedDay() {
        if (pendingSelectionEpochDay != NoPendingScheduleCalendarSelection) {
            if (selectedEpochDay != pendingSelectionEpochDay) return
            pendingSelectionEpochDay = NoPendingScheduleCalendarSelection
        }
        if (selectedEpochDay != Long.MIN_VALUE && dayGroups.isNotEmpty()) {
            navigationEpochDay = selectedEpochDay
            requestDayVisible(selectedDayIndex(), direction = 0)
        }
    }

    private fun requestDayVisible(targetIndex: Int, direction: Int) {
        val layoutInfo = listState.layoutInfo
        val visibleItems = currentVisibleDayItems()
        val viewportEndPx = navigationViewportEndPx(layoutInfo.viewportSize.width)
        val viewportStartPx = navigationViewportStartPx(viewportEndPx)
        val scrollAnchor = scheduleCalendarTargetScrollAnchor(
            ScheduleCalendarTargetScrollRequest(
                visibleItems = visibleItems,
                viewportStartPx = viewportStartPx,
                viewportEndPx = viewportEndPx,
                targetIndex = targetIndex,
                direction = direction,
            ),
        )
            ?: return
        val entryIndex = calendarEntryIndexForDay(targetIndex)
        val scrollOffset = scheduleCalendarTargetScrollOffsetPx(
            anchor = scrollAnchor,
            viewportStartPx = viewportStartPx,
            viewportEndPx = viewportEndPx,
            dayTileWidthPx = with(density) { dayWidth(targetIndex).toPx() },
        )
        listState.requestScrollToItem(entryIndex, scrollOffset)
    }

    fun dayWidth(index: Int): Dp = if (dayGroups[index].date == today) widths.today else widths.day

    private fun currentVisibleDayItems(): List<VisibleScheduleCalendarItem> {
        val layoutInfo = listState.layoutInfo
        return layoutInfo.visibleItemsInfo.mapNotNull { item ->
            val entry = entries.getOrNull(item.index) ?: return@mapNotNull null
            if (entry.type != ScheduleCalendarEntryType.Day) return@mapNotNull null
            VisibleScheduleCalendarItem(
                index = entry.dayIndex,
                offsetPx = item.offset,
                sizePx = item.size,
            )
        }
    }

    private fun calendarEntryIndexForDay(dayIndex: Int): Int {
        return calendar.dayEntryIndices
            .getOrNull(dayIndex)
            ?.takeIf { index -> index >= 0 }
            ?: dayIndex
    }

    private fun navigationViewportEndPx(viewportEndPx: Int): Int {
        if (!listState.canScrollForward) return viewportEndPx
        return (viewportEndPx - edgeFadeWidthPx.roundToInt())
            .coerceAtLeast(monthSlotWidthPx.roundToInt())
    }

    private fun navigationViewportStartPx(viewportEndPx: Int): Int {
        val monthSlotEndPx = monthSlotWidthPx.roundToInt()
        if (!listState.canScrollBackward) return monthSlotEndPx
        val readableStartPx = (monthSlotWidthPx + edgeFadeWidthPx).roundToInt()
        return readableStartPx.coerceAtMost(viewportEndPx)
    }

}

internal data class CalendarPosition(val index: Int, val offset: Int)

// Work backwards from the selected tile to the first visible entry. This visits
// at most one viewport and includes the slots for months crossed along the way.
internal fun initialCalendarPosition(
    calendar: ScheduleCalendarModel,
    selectedEpochDay: Long,
    today: LocalDate,
    widths: ScheduleDayWidths,
    availableWidth: Dp,
    density: Density,
): CalendarPosition = with(density) {
    val day = calendar.dayKeys.indexOf(selectedEpochDay)
    if (day <= 0 || availableWidth <= 0.dp) return CalendarPosition(0, 0)
    val gap = ScheduleDayGap.roundToPx()
    val month = ScheduleMonthInlineLabelWidth.roundToPx()
    val fade = ScheduleCalendarEdgeFadeWidth.roundToPx()
    val ordinary = widths.day.roundToPx()
    val current = widths.today.roundToPx()
    fun dayWidth(index: Int) = if (calendar.dayGroups[index].date == today) current else ordinary
    var first = calendar.dayEntryIndices[day]
    var space = -scheduleCalendarTargetScrollOffsetPx(
        anchor = ScheduleCalendarScrollAnchor.End,
        viewportStartPx = month + gap,
        viewportEndPx = availableWidth.roundToPx() - fade,
        dayTileWidthPx = dayWidth(day).toFloat(),
    )
    while (first > 0 && space > 0) {
        val entry = calendar.entries[--first]
        val width = if (entry.type == ScheduleCalendarEntryType.Month) month else dayWidth(entry.dayIndex)
        space -= width + gap
    }
    CalendarPosition(first, (-space).coerceAtLeast(0))
}

@Composable
internal fun rememberScheduleCalendarRuntime(
    availableWidth: Dp,
    calendar: ScheduleCalendarModel,
    selectedEpochDay: Long,
    handledFocusRequest: MutableLongState,
    onSelectDay: (Long) -> Unit,
    dayInput: Modifier = Modifier,
): ScheduleCalendarRuntime {
    val today = LocalDate.now(ZoneId.systemDefault())
    val density = LocalDensity.current
    val widths = remember(availableWidth, density, calendar.dayKeys, today) {
        scheduleDayWidths(availableWidth, density, today.toEpochDay() in calendar.dayKeys)
    }
    // Seed only a new state. Saved positions and subsequent D-pad/resize corrections
    // are still owned by LazyListState and ScheduleCalendarEffects.
    val initial = remember {
        initialCalendarPosition(calendar, selectedEpochDay, today, widths, availableWidth, density)
    }
    val listState = rememberLazyListState(initial.index, initial.offset)
    val navigationEpochDayState = remember(calendar.dayKeys) { mutableLongStateOf(selectedEpochDay) }
    val pendingSelectionEpochDayState = remember(calendar.dayKeys) {
        mutableLongStateOf(NoPendingScheduleCalendarSelection)
    }
    val focusRequester = remember(calendar.dayKeys) { FocusRequester() }
    return ScheduleCalendarRuntime(
        calendar = calendar,
        selectedEpochDay = selectedEpochDay,
        listState = listState,
        today = today,
        density = density,
        widths = widths,
        focusRequester = focusRequester,
        navigationEpochDayState = navigationEpochDayState,
        pendingSelectionEpochDayState = pendingSelectionEpochDayState,
        handledFocusRequestNonceState = handledFocusRequest,
        onSelectDay = onSelectDay,
        dayInput = dayInput,
    )
}

@Composable
private fun ScheduleCalendarEffects(runtime: ScheduleCalendarRuntime) {
    LaunchedEffect(runtime.dayKeys, runtime.selectedEpochDay, runtime.widths, runtime.today) {
        if (runtime.dayKeys.isEmpty()) return@LaunchedEffect
        snapshotFlow { runtime.listState.layoutInfo.viewportSize.width }.collect { width ->
            if (width > 0) runtime.synchronizeSelectedDay()
        }
    }
}

internal fun scheduleCalendarTargetDayIndex(
    itemCount: Int,
    currentIndex: Int,
    delta: Int,
): Int? {
    if (itemCount <= 0) return null
    return (currentIndex.coerceIn(0, itemCount - 1) + delta).coerceIn(0, itemCount - 1)
}

private const val NoPendingScheduleCalendarSelection = Long.MIN_VALUE

internal fun shouldHandleScheduleCalendarFocusRequest(
    focusEnabled: Boolean,
    focusRequestNonce: Long,
    handledFocusRequestNonce: Long,
    hasDays: Boolean,
): Boolean {
    if (!focusEnabled) return false
    if (focusRequestNonce <= 0L) return false
    if (focusRequestNonce == handledFocusRequestNonce) return false
    return hasDays
}

internal val ScheduleCalendarPagerBoundary = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        return if (available.x != 0f) Offset(x = available.x, y = 0f) else Offset.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        return if (available.x != 0f) Velocity(x = available.x, y = 0f) else Velocity.Zero
    }
}

// ScheduleCalendarState
internal data class VisibleScheduleCalendarItem(
    val index: Int,
    val offsetPx: Int,
    val sizePx: Int,
)

internal fun scheduleCalendarFullyVisibleItems(
    visibleItems: List<VisibleScheduleCalendarItem>,
    viewportStartPx: Int,
    viewportEndPx: Int,
): List<VisibleScheduleCalendarItem> {
    return visibleItems
        .filter { item ->
            item.offsetPx >= viewportStartPx &&
                item.offsetPx + item.sizePx <= viewportEndPx
        }
        .sortedBy { item -> item.index }
}

internal enum class ScheduleCalendarScrollAnchor {
    Start,
    End,
}

internal data class ScheduleCalendarTargetScrollRequest(
    val visibleItems: List<VisibleScheduleCalendarItem>,
    val viewportStartPx: Int,
    val viewportEndPx: Int,
    val targetIndex: Int,
    val direction: Int,
)

internal fun scheduleCalendarTargetScrollAnchor(
    request: ScheduleCalendarTargetScrollRequest,
): ScheduleCalendarScrollAnchor? {
    val visible = request.visibleItems.sortedBy { item -> item.index }
    val target = visible.firstOrNull { item -> item.index == request.targetIndex }
    if (target != null) {
        val targetEndPx = target.offsetPx + target.sizePx
        if (target.offsetPx >= request.viewportStartPx && targetEndPx <= request.viewportEndPx) return null
        return when {
            target.offsetPx < request.viewportStartPx -> ScheduleCalendarScrollAnchor.Start
            targetEndPx > request.viewportEndPx -> ScheduleCalendarScrollAnchor.End
            request.direction > 0 -> ScheduleCalendarScrollAnchor.End
            else -> ScheduleCalendarScrollAnchor.Start
        }
    }
    val first = visible.firstOrNull() ?: return if (request.direction > 0) {
        ScheduleCalendarScrollAnchor.End
    } else {
        ScheduleCalendarScrollAnchor.Start
    }
    val last = visible.last()
    return when {
        request.targetIndex <= first.index -> ScheduleCalendarScrollAnchor.Start
        request.targetIndex >= last.index -> ScheduleCalendarScrollAnchor.End
        request.direction > 0 -> ScheduleCalendarScrollAnchor.End
        else -> ScheduleCalendarScrollAnchor.Start
    }
}

internal fun scheduleCalendarTargetScrollOffsetPx(
    anchor: ScheduleCalendarScrollAnchor,
    viewportStartPx: Int,
    viewportEndPx: Int,
    dayTileWidthPx: Float,
): Int {
    val targetLeftPx = when (anchor) {
        ScheduleCalendarScrollAnchor.Start -> viewportStartPx
        ScheduleCalendarScrollAnchor.End -> (viewportEndPx - dayTileWidthPx.roundToInt())
            .coerceAtLeast(viewportStartPx)
    }
    return -targetLeftPx
}

internal fun scheduleCalendarDayLayerBackwardEdgeInset(
    itemGap: Dp,
): Dp {
    return ScheduleMonthInlineLabelWidth + itemGap
}

internal fun scheduleCalendarMonthDragListDeltaPx(dragDeltaPx: Float): Float {
    return -dragDeltaPx
}

internal fun scheduleCalendarMonthDragConsumedPx(consumedListDeltaPx: Float): Float {
    return -consumedListDeltaPx
}

@Composable
private fun rememberScheduleCalendarMonthDragState(
    listState: LazyListState,
): ScrollableState {
    return rememberScrollableState { dragDeltaPx ->
        val consumedListDeltaPx = listState.dispatchRawDelta(
            scheduleCalendarMonthDragListDeltaPx(dragDeltaPx),
        )
        scheduleCalendarMonthDragConsumedPx(consumedListDeltaPx)
    }
}

@Composable
private fun BoxScope.ScheduleCalendarMonthChipLayer(
    chips: List<ScheduleCalendarMonthChip>,
    viewportEndPx: Float,
    dragState: ScrollableState,
    fadeBeforeRightEdge: Boolean,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val chipWidthPx = remember(density) {
        with(density) { ScheduleMonthInlineLabelWidth.toPx() }
    }
    val fadeWidthPx = scheduleCalendarBoundaryFadeWidthPx(chipWidthPx)
    Box(modifier = modifier.matchParentSize()) {
        chips.forEach { chip ->
            ScheduleMonthInlineChip(
                title = chip.title,
                modifier = Modifier
                    .offset { IntOffset(chip.offsetPx.roundToInt(), 0) }
                    .scrollable(
                        state = dragState,
                        orientation = Orientation.Horizontal,
                    )
                    .physicalEdgeContentFade(
                        offsetPx = chip.offsetPx,
                        itemWidthPx = chipWidthPx,
                        viewportEndPx = viewportEndPx,
                        fadeWidthPx = fadeWidthPx,
                        fadeBeforeLeftEdge = false,
                        fadeBeforeRightEdge = fadeBeforeRightEdge,
                    ),
            )
        }
    }
}

@Composable
internal fun ScheduleCalendarMonthLayer(
    monthOverlay: ScheduleCalendarMonthOverlay?,
    viewportEndPx: Float,
    edgeVisibility: HorizontalScrollEdgeVisibility,
    dragState: ScrollableState,
    modifier: Modifier = Modifier,
) {
    val resolvedMonthOverlay = monthOverlay ?: return
    val fixedChips = remember(resolvedMonthOverlay) {
        resolvedMonthOverlay.chips.filter { chip -> chip.isFixedAtMonthSlot() }
    }
    val scrollingChips = remember(resolvedMonthOverlay) {
        resolvedMonthOverlay.chips.filterNot { chip -> chip.isFixedAtMonthSlot() }
    }
    val scrollingEdgeVisibility = remember(edgeVisibility) {
        scheduleCalendarMonthLayerEdgeVisibility(edgeVisibility)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(ScheduleDayTileHeight)
            .clipToBounds(),
    ) {
        ScheduleCalendarMonthChipLayer(
            chips = scrollingChips,
            viewportEndPx = viewportEndPx,
            dragState = dragState,
            fadeBeforeRightEdge = false,
            modifier = Modifier.horizontalScrollEdgeContentFade(
                visibility = scrollingEdgeVisibility,
                edgeWidth = ScheduleCalendarEdgeFadeWidth,
            ),
        )
        ScheduleCalendarMonthChipLayer(
            chips = fixedChips,
            viewportEndPx = viewportEndPx,
            dragState = dragState,
            fadeBeforeRightEdge = false,
        )
    }
}

@Composable
internal fun ScheduleMonthInlineChip(
    title: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.width(ScheduleMonthInlineLabelWidth).height(ScheduleDayTileHeight)
            .padding(vertical = ScheduleTileInset)
            .background(MaterialTheme.colorScheme.surface, ScheduleTileShape)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
            autoSize = ScheduleMonthSize,
            lineHeight = 1.2.em,
            maxLines = 1,
        )
    }
}

private val ScheduleMonthSize = CompactLabelSize(7.sp, 14.sp)
private val ScheduleDateSize = CompactLabelSize(7.sp, 15.sp)
private val ScheduleCountSize = CompactLabelSize(5.sp, 12.sp)
private val ScheduleTileShape = YummyRadii.actionShape
internal val ScheduleDayTileHeight = YummySizes.actionSize
// Keep the original 40 dp calendar chips inside a full-size touch target.
private val ScheduleTileInset = (ScheduleDayTileHeight - 40.dp) / 2
internal val ScheduleDayGap = 6.dp
internal val ScheduleMonthInlineLabelWidth = 84.dp
internal val ScheduleCalendarEdgeFadeWidth = 6.dp

internal data class ScheduleDayWidths(val day: Dp, val today: Dp)

// Reserve one fixed month slot, plus space for the longer label on today's date.
// Rounding each slot down in pixels keeps the last counter clear of the edge fade.
internal fun scheduleDayWidths(width: Dp, density: Density, hasToday: Boolean): ScheduleDayWidths = with(density) {
    val scale = fontScale.coerceIn(1f, 1.35f)
    val extra = (36.dp * scale).roundToPx()
    val gap = ScheduleDayGap.roundToPx()
    val available = width.roundToPx() - ScheduleMonthInlineLabelWidth.roundToPx() -
        ScheduleCalendarEdgeFadeWidth.roundToPx() - (if (hasToday) extra else 0)
    val slots = (available / ((77.dp * scale).roundToPx() + gap)).coerceAtLeast(1)
    val day = (available / slots - gap).coerceIn((76.dp * scale).roundToPx(), (110.dp * scale).roundToPx())
    ScheduleDayWidths(day.toDp(), (day + extra).toDp())
}

@OptIn(ExperimentalFoundationApi::class)
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
internal val ScheduleCalendarBringIntoViewSpec = object : BringIntoViewSpec {
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override val scrollAnimationSpec: AnimationSpec<Float> = tween(
        durationMillis = 420,
        easing = FastOutSlowInEasing,
    )

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

// ScheduleCalendarContent
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun ScheduleCalendarContent(
    runtime: ScheduleCalendarRuntime,
    modifier: Modifier,
    focusEnabled: Boolean,
    onCalendarFocusChanged: (Boolean) -> Unit,
    onExitUp: () -> Boolean,
    onExitDown: () -> Boolean,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .nestedScroll(ScheduleCalendarPagerBoundary),
        color = Color.Transparent,
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Panel),
    ) {
        Column {
            if (runtime.dayGroups.isEmpty()) {
                ScheduleCalendarEmptyState()
            } else {
                ScheduleCalendarDayList(
                    runtime = runtime,
                    focusEnabled = focusEnabled,
                    onCalendarFocusChanged = onCalendarFocusChanged,
                    onExitUp = onExitUp,
                    onExitDown = onExitDown,
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun ScheduleCalendarDayList(
    runtime: ScheduleCalendarRuntime,
    focusEnabled: Boolean,
    onCalendarFocusChanged: (Boolean) -> Unit,
    onExitUp: () -> Boolean,
    onExitDown: () -> Boolean,
) {
    val backwardInset = scheduleCalendarDayLayerBackwardEdgeInset(ScheduleDayGap)
    val edges = rememberHorizontalScrollEdgeVisibility(
        state = runtime.listState,
        edgeWidth = ScheduleCalendarEdgeFadeWidth,
        backwardEdgeInset = backwardInset,
    )
    var calendarFocused by remember { mutableStateOf(false) }
    val showFocusedSelection = calendarFocused && showsKeyboardFocus()
    Box(modifier = Modifier.fillMaxWidth()) {
        ScheduleCalendarMonthHeader(
            runtime = runtime,
            edgeVisibility = edges,
            modifier = Modifier
                .align(Alignment.TopStart)
                .zIndex(1f)
                .focusProperties { canFocus = false },
        )
        ScheduleCalendarDayRow(
            runtime = runtime,
            edgeVisibility = edges,
            backwardInset = backwardInset,
            focusEnabled = focusEnabled,
            showFocusedSelection = showFocusedSelection,
            onFocusChanged = { focused ->
                calendarFocused = focused
                onCalendarFocusChanged(focused)
            },
            onExitUp = onExitUp,
            onExitDown = onExitDown,
        )
    }
}

// Keep the moving month label's layout reads out of the LazyRow's composition.
@Composable
private fun ScheduleCalendarMonthHeader(
    runtime: ScheduleCalendarRuntime,
    edgeVisibility: HorizontalScrollEdgeVisibility,
    modifier: Modifier = Modifier,
) {
    val overlay by rememberScheduleCalendarMonthOverlay(runtime)
    val viewportEndPx by remember(runtime.listState) {
        derivedStateOf { runtime.listState.layoutInfo.viewportSize.width.toFloat() }
    }
    ScheduleCalendarMonthLayer(
        monthOverlay = overlay,
        viewportEndPx = viewportEndPx,
        edgeVisibility = edgeVisibility,
        dragState = rememberScheduleCalendarMonthDragState(runtime.listState),
        modifier = modifier,
    )
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun ScheduleCalendarDayRow(
    runtime: ScheduleCalendarRuntime,
    edgeVisibility: HorizontalScrollEdgeVisibility,
    backwardInset: Dp,
    focusEnabled: Boolean,
    showFocusedSelection: Boolean,
    onFocusChanged: (Boolean) -> Unit,
    onExitUp: () -> Boolean,
    onExitDown: () -> Boolean,
) {
    val clippedDayKey by remember(runtime.listState, runtime.monthSlotWidthPx) {
        derivedStateOf {
            val state = runtime.listState
            if (state.isScrollInProgress) null else state.layoutInfo.visibleItemsInfo.firstOrNull {
                scheduleCounterOnlyVisible(it.offset, it.size, runtime.monthSlotWidthPx.roundToInt())
            }?.key
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides ScheduleCalendarBringIntoViewSpec) {
        LazyRow(
            state = runtime.listState,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScrollEdgeContentFade(
                    visibility = edgeVisibility,
                    edgeWidth = ScheduleCalendarEdgeFadeWidth,
                    backwardEdgeInset = backwardInset,
                )
                .focusProperties { canFocus = focusEnabled }
                .focusRequester(runtime.focusRequester)
                .onFocusChanged { focusState ->
                    onFocusChanged(focusState.isFocused || focusState.hasFocus)
                }
                .scheduleDayTileKeyNavigation(
                    onMovePrevious = { runtime.moveSelectedDay(-1) },
                    onMoveNext = { runtime.moveSelectedDay(1) },
                    onExitUp = onExitUp,
                    onExitDown = onExitDown,
                )
                .focusable(),
            horizontalArrangement = Arrangement.spacedBy(ScheduleDayGap),
        ) {
            val entries = runtime.entries
            items(
                count = entries.size,
                key = { entries[it].key },
                contentType = { entries[it].type },
            ) { index ->
                val entry = entries[index]
                when {
                    entry.type == ScheduleCalendarEntryType.Month -> ScheduleCalendarEmptySlot(ScheduleMonthInlineLabelWidth)
                    entry.key == clippedDayKey -> ScheduleCalendarEmptySlot(runtime.dayWidth(entry.dayIndex))
                    else -> ScheduleCalendarDayEntry(runtime, entry.dayIndex, showFocusedSelection)
                }
            }
        }
    }
}

// A trailing counter without its date can be mistaken for part of the pinned month.
// Preserve the scroll distance, but do not expose that fragment as a clickable date.
internal fun scheduleCounterOnlyVisible(offset: Int, size: Int, monthEnd: Int): Boolean {
    val visible = offset + size - monthEnd
    return visible in 1..(size / 2)
}

@Composable
private fun ScheduleCalendarEmptySlot(width: Dp) {
    Box(Modifier.width(width).height(ScheduleDayTileHeight))
}

@Composable
private fun ScheduleCalendarDayEntry(
    runtime: ScheduleCalendarRuntime,
    index: Int,
    showFocusedSelection: Boolean,
) {
    val group = runtime.dayGroups.getOrNull(index) ?: return
    ScheduleDayTile(
        group = group,
        today = group.date == runtime.today,
        modifier = Modifier.width(runtime.dayWidth(index)),
        dayInput = runtime.dayInput,
        selected = group.epochDay == runtime.navigationEpochDay,
        focused = showFocusedSelection && group.epochDay == runtime.navigationEpochDay,
        weekday = runtime.calendar.weekday(index),
        onClick = { runtime.selectDayAt(index, moveFocus = false) },
    )
}

@Composable
private fun ScheduleCalendarEmptyState() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(ScheduleDayTileHeight),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = uiText(R.string.ui_no_upcoming_releases_yet),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ScheduleCalendarDayTile
@Composable
private fun ScheduleDayTile(
    group: ScheduleDayGroup,
    today: Boolean,
    selected: Boolean,
    focused: Boolean,
    weekday: String,
    modifier: Modifier,
    dayInput: Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dayColor = yummyActionContentColor(selected = selected, focused = focused)
    val background = when {
        focused -> colors.primary
        selected -> colors.primaryContainer
        else -> colors.surface
    }
    val label = if (today) uiText(R.string.ux_today) else weekday
    val weekend = group.date.dayOfWeek.value >= 6 && !focused && !selected
    val weekendColor = if (isLightAppearance()) colors.error else Color(0xFFFF858D)
    val date = buildAnnotatedString {
        val labelColor = if (weekend) weekendColor else dayColor
        withStyle(SpanStyle(color = labelColor, fontWeight = FontWeight.Medium)) { append(label) }
        append(" ")
        append(group.date.dayOfMonth.toString())
    }
    Row(
        modifier = modifier.height(ScheduleDayTileHeight)
            .semantics { this.selected = selected }
            .focusProperties { canFocus = false }
            .then(dayInput)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(vertical = ScheduleTileInset)
            .clip(ScheduleTileShape)
            .background(background)
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        Text(
            text = date,
            modifier = Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.titleSmall,
            autoSize = ScheduleDateSize,
            fontWeight = FontWeight.Bold,
            lineHeight = 1.2.em,
            color = dayColor,
            maxLines = 1,
        )
        ScheduleCount(group.items.size)
    }
}

@Composable
internal fun ScheduleCount(count: Int) {
    Box(
        modifier = Modifier.width(if (count >= 100) 26.dp else 21.dp).height(21.dp)
            .background(Color(0xFF173B32), YummyRadii.pillShape)
            .padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelMedium,
            lineHeight = 1.1.em,
            autoSize = ScheduleCountSize,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            color = Color(0xFF78E0B0),
        )
    }
}

internal fun Modifier.scheduleDayTileKeyNavigation(
    onMovePrevious: () -> Boolean,
    onMoveNext: () -> Boolean,
    onExitUp: () -> Boolean,
    onExitDown: () -> Boolean,
): Modifier = navigationKeyPolicy { event ->
    if (event.type != KeyEventType.KeyDown) return@navigationKeyPolicy false
    when (event.key.toVisualGridDirectionOrNull()) {
        VisualGridDirection.Left -> onMovePrevious()
        VisualGridDirection.Right -> onMoveNext()
        VisualGridDirection.Up -> onExitUp()
        VisualGridDirection.Down -> onExitDown()
        null -> return@navigationKeyPolicy false
    }
    true
}

internal data class ScheduleCalendarMonthOverlay(
    val chips: List<ScheduleCalendarMonthChip>,
)

internal data class ScheduleCalendarMonthChip(
    val key: String,
    val monthKey: String,
    val title: String,
    val offsetPx: Float,
)

private data class VisibleScheduleCalendarEntry(
    val entryIndex: Int,
    val item: VisibleScheduleCalendarItem,
    val entry: ScheduleCalendarEntry,
)

private const val ScheduleCalendarBoundaryFadeWidthFraction = 0.34f

internal fun ScheduleCalendarMonthChip.isFixedAtMonthSlot(): Boolean {
    return offsetPx == 0f
}

internal fun scheduleCalendarBoundaryFadeWidthPx(itemWidthPx: Float): Float {
    return itemWidthPx * ScheduleCalendarBoundaryFadeWidthFraction
}

internal fun scheduleCalendarMonthLayerEdgeVisibility(
    edgeVisibility: HorizontalScrollEdgeVisibility,
): HorizontalScrollEdgeVisibility {
    return edgeVisibility.copy(backward = false, backwardFraction = 0f)
}

@Composable
internal fun rememberScheduleCalendarMonthOverlay(
    runtime: ScheduleCalendarRuntime,
) = remember(
    runtime.listState,
    runtime.entries,
    runtime.dayGroups,
    runtime.monthSlotWidthPx,
) {
    derivedStateOf {
        resolveScheduleCalendarMonthOverlay(
            dayGroups = runtime.dayGroups,
            entries = runtime.entries,
            visibleItems = runtime.listState.layoutInfo.visibleItemsInfo.map { item ->
                VisibleScheduleCalendarItem(
                    index = item.index,
                    offsetPx = item.offset,
                    sizePx = item.size,
                )
            },
            fallbackDayIndex = runtime.selectedDayIndex(),
            monthSlotWidthPx = runtime.monthSlotWidthPx,
            viewportEndPx = runtime.listState.layoutInfo.viewportSize.width,
        )
    }
}

internal fun resolveScheduleCalendarMonthOverlay(
    dayGroups: List<ScheduleDayGroup>,
    entries: List<ScheduleCalendarEntry>,
    visibleItems: List<VisibleScheduleCalendarItem>,
    fallbackDayIndex: Int,
    monthSlotWidthPx: Float,
    viewportEndPx: Int,
): ScheduleCalendarMonthOverlay? {
    if (dayGroups.isEmpty()) return null
    val visibleEntries = visibleScheduleCalendarEntries(entries, visibleItems)
    val fallbackMonthEntryIndex = fallbackScheduleCalendarMonthEntryIndex(
        dayGroups = dayGroups,
        entries = entries,
        fallbackDayIndex = fallbackDayIndex,
    )
    if (visibleEntries.isEmpty()) {
        return entries.getOrNull(fallbackMonthEntryIndex ?: -1)
            ?.scheduleCalendarMonthOverlay(offsetPx = 0f)
    }
    val physicalMonthChips = visibleEntries
        .filter { visible ->
            visible.entry.type == ScheduleCalendarEntryType.Month &&
                visible.item.offsetPx >= 0 &&
                visible.item.offsetPx < viewportEndPx
        }
        .map { visible -> visible.entry.scheduleCalendarMonthChip(visible.item.offsetPx.toFloat()) }
    val currentMonthEntryIndex = currentScheduleCalendarMonthEntryIndex(
        entries = entries,
        visibleEntries = visibleEntries,
        fallbackMonthEntryIndex = fallbackMonthEntryIndex,
    ) ?: return null
    val currentMonth = entries.getOrNull(currentMonthEntryIndex) ?: return null
    val physicalCurrentMonth = visibleEntries.entryAt(currentMonthEntryIndex)
    val pinnedCurrentMonthChip = if (physicalCurrentMonth.isVisibleMonthHeader(viewportEndPx)) {
        null
    } else {
        val currentOffsetPx = pinnedScheduleCalendarMonthOffset(
            entries = entries,
            visibleEntries = visibleEntries,
            currentMonthEntryIndex = currentMonthEntryIndex,
            physicalCurrentMonth = physicalCurrentMonth,
            monthSlotWidthPx = monthSlotWidthPx,
        )
        currentMonth
            .takeIf { currentOffsetPx > -monthSlotWidthPx }
            ?.scheduleCalendarMonthChip(currentOffsetPx)
    }
    val chips = buildList {
        pinnedCurrentMonthChip?.let(::add)
        addAll(physicalMonthChips)
    }.distinctBy { chip -> chip.key }
    return chips
        .takeIf { it.isNotEmpty() }
        ?.let(::ScheduleCalendarMonthOverlay)
}

private fun visibleScheduleCalendarEntries(
    entries: List<ScheduleCalendarEntry>,
    visibleItems: List<VisibleScheduleCalendarItem>,
): List<VisibleScheduleCalendarEntry> {
    return visibleItems
        .mapNotNull { item ->
            val entry = entries.getOrNull(item.index) ?: return@mapNotNull null
            if (item.offsetPx + item.sizePx <= 0) return@mapNotNull null
            VisibleScheduleCalendarEntry(
                entryIndex = item.index,
                item = item,
                entry = entry,
            )
        }
        .sortedBy { visible -> visible.item.offsetPx }
}

private fun currentScheduleCalendarMonthEntryIndex(
    entries: List<ScheduleCalendarEntry>,
    visibleEntries: List<VisibleScheduleCalendarEntry>,
    fallbackMonthEntryIndex: Int?,
): Int? {
    return visibleEntries
        .lastOrNull { visible -> visible.entry.startsMonth && visible.item.offsetPx <= 0 }
        ?.entryIndex
        ?: entries.monthEntryIndexAtOrBefore(visibleEntries.first().entryIndex)
        ?: fallbackMonthEntryIndex
}

private fun pinnedScheduleCalendarMonthOffset(
    entries: List<ScheduleCalendarEntry>,
    visibleEntries: List<VisibleScheduleCalendarEntry>,
    currentMonthEntryIndex: Int,
    physicalCurrentMonth: VisibleScheduleCalendarEntry?,
    monthSlotWidthPx: Float,
): Float {
    val nextMonthOffset = entries.monthEntryIndexAfter(currentMonthEntryIndex)
        ?.let(visibleEntries::entryAt)
        ?.monthPushOffset(monthSlotWidthPx)
    if (nextMonthOffset != null) return nextMonthOffset
    if (physicalCurrentMonth?.item?.offsetPx?.let { offset -> offset < 0 } == true) return 0f
    return physicalCurrentMonth?.monthPushOffset(monthSlotWidthPx) ?: 0f
}

private fun List<VisibleScheduleCalendarEntry>.entryAt(
    entryIndex: Int,
): VisibleScheduleCalendarEntry? = firstOrNull { visible -> visible.entryIndex == entryIndex }

private fun VisibleScheduleCalendarEntry?.isVisibleMonthHeader(viewportEndPx: Int): Boolean {
    val offsetPx = this?.item?.offsetPx ?: return false
    return offsetPx in 0 until viewportEndPx
}

private fun VisibleScheduleCalendarEntry.monthPushOffset(monthSlotWidthPx: Float): Float? {
    val offsetPx = item.offsetPx
    if (offsetPx >= monthSlotWidthPx) return null
    return (offsetPx - monthSlotWidthPx)
        .coerceAtLeast(-monthSlotWidthPx)
        .coerceAtMost(0f)
}

private fun ScheduleCalendarEntry.scheduleCalendarMonthOverlay(
    offsetPx: Float,
): ScheduleCalendarMonthOverlay = ScheduleCalendarMonthOverlay(
    chips = listOf(scheduleCalendarMonthChip(offsetPx)),
)

private fun List<ScheduleCalendarEntry>.monthEntryIndexAtOrBefore(
    entryIndex: Int,
): Int? = indices.lastOrNull { index -> index <= entryIndex && this[index].startsMonth }

private fun List<ScheduleCalendarEntry>.monthEntryIndexAfter(
    entryIndex: Int,
): Int? = indices.firstOrNull { index -> index > entryIndex && this[index].startsMonth }

private fun fallbackScheduleCalendarMonthEntryIndex(
    dayGroups: List<ScheduleDayGroup>,
    entries: List<ScheduleCalendarEntry>,
    fallbackDayIndex: Int,
): Int? {
    val fallbackGroup = dayGroups.getOrNull(fallbackDayIndex.coerceIn(dayGroups.indices)) ?: return null
    return entries.indices.firstOrNull { index ->
        entries[index].startsMonth &&
            entries[index].monthKey == fallbackGroup.scheduleMonthKey()
    }
}

private fun ScheduleCalendarEntry.scheduleCalendarMonthChip(
    offsetPx: Float,
): ScheduleCalendarMonthChip {
    return ScheduleCalendarMonthChip(
        key = key,
        monthKey = monthKey,
        title = title,
        offsetPx = offsetPx,
    )
}
