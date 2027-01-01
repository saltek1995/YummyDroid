package me.yummydroid.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.isTelevisionDevice
import me.yummydroid.app.contentContext
import me.yummydroid.app.newEpisodes
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.ui.components.clearFocusAfterTouch

@Composable
private fun ScheduleCalendarFocusEffect(
    runtime: ScheduleCalendarRuntime,
    focusRequestNonce: Long,
    focusEnabled: Boolean,
) {
    val shouldRequestFocus = shouldHandleScheduleCalendarFocusRequest(
        focusEnabled = focusEnabled,
        focusRequestNonce = focusRequestNonce,
        handledFocusRequestNonce = runtime.handledFocusRequestNonce,
        hasDays = runtime.dayGroups.isNotEmpty(),
    )
    UiControlEffect(
        focusRequestNonce,
        runtime.dayKeys,
        enabled = shouldRequestFocus,
    ) {
        val targetIndex = runtime.selectedDayIndex().coerceIn(runtime.dayGroups.indices)
        runtime.scrollToDayStart(targetIndex)
        withFrameNanos { }
        if (runtime.focusRequester.requestFocusSafely()) runtime.handledFocusRequestNonce = focusRequestNonce
    }
}

@Composable
internal fun rememberScheduleDays(
    state: LoadState<List<ScheduleAnime>>,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): LoadState<ScheduleDays> = remember(state, zone, locale) {
    when (state) {
        LoadState.Loading -> LoadState.Loading
        is LoadState.Error -> state
        is LoadState.Ready -> LoadState.Ready(ScheduleDays(state.data, zone, locale))
    }
}

internal fun YummyDroidUiState.myWeekSchedule(today: LocalDate, zone: ZoneId): List<ScheduleDayGroup> =
    newEpisodes(schedule.readyListOrEmpty(), today, zone).weeklyScheduleDays()

internal fun upcomingScheduleItems(
    items: List<ScheduleAnime>,
    nowSeconds: Long = System.currentTimeMillis() / 1000L,
): List<ScheduleAnime> = items.filter { item -> item.nextEpisodeAtSeconds > nowSeconds }

// BrowseScheduleGrid
@Composable
internal fun ScheduleSection(
    state: LoadState<ScheduleDays>,
    refreshing: Boolean = false,
    refreshError: String? = null,
    viewer: YummyDroidUiState,
    gridState: LazyGridState,
    focusFirstRequest: FocusFirstRequest,
    focusCurrentRequestNonce: Long,
    calendarFocusRequestNonce: Long = 0L,
    contentFocusEnabled: Boolean = true,
    showCalendarInGrid: Boolean = true,
    selectedEpochDay: Long,
    onSelectedEpochDayChange: (Long) -> Unit,
    currentFocusedIndex: () -> Int,
    onFocusedIndexChange: (Int) -> Unit,
    pinnedTopPadding: Dp = 0.dp,
    contentBottomPadding: Dp = 0.dp,
    onRegisterBackToTopHandler: ((HomeBackToTopHandler?) -> Unit)? = null,
    onRetry: () -> Unit,
    onExitHorizontalDirection: (VisualGridDirection) -> Boolean = { true },
    onExitUp: () -> Boolean = { false },
    onExitDown: () -> Boolean = { false },
    onOpenAnime: (Long) -> Unit,
) {
    val profile = viewer.auth.profile?.id
    var scope by rememberSaveable(profile, viewer.contentSessionRevision) { mutableStateOf(ScheduleScope.All) }
    val paging = PagingUiState(canLoadMore = false).displayPaging(refreshing, refreshError)
    if (state !is LoadState.Ready || state.data.groups.isEmpty()) {
        val status = BrowseResultStatus(state, paging)
        val empty = scheduleEmptyState(
            ScheduleScope.All, (state as? LoadState.Ready)?.data?.empty == true, onRetry,
        )
        ClientBrowsePane(
            status, empty, onRetry, Modifier.padding(top = pinnedTopPadding, bottom = contentBottomPadding),
            fallback = onExitUp,
        ) {
            Modifier.statusActionFocus(
                status.error ?: empty.message, focusCurrentRequestNonce,
                contentFocusEnabled && (status.error != null || focusCurrentRequestNonce > 0L), onExitUp,
            )
        }
        return
    }
    val days = state.data
    val today = LocalDate.now(days.zone)
    val listing = remember(
        days, today, scope, profile, viewer.cardAnimeMarksReady, viewer.cardAnimeMarksComplete,
        viewer.historyAnime, viewer.historyProgress, viewer.historyStartedThrough, viewer.cardAnimeMarks,
        viewer.shelfResume, viewer.playbackProgress, viewer.detailsContentContext, viewer.contentContext(),
    ) {
        val access = ScheduleAccess(scope, profile != null, viewer.cardAnimeMarksReady, viewer.cardAnimeMarksComplete)
        ScheduleListing(days, access, viewer.cardAnimeMarks, today, viewer::newEpisodes)
    }
    ScheduleReadySection(
        page = remember(listing, selectedEpochDay) { listing.page(selectedEpochDay) },
        refresh = paging, onRetry = onRetry,
        onSelectScope = { scope = it },
        gridState = gridState,
        focusFirstRequest = focusFirstRequest,
        focusCurrentRequestNonce = focusCurrentRequestNonce,
        calendarFocusRequestNonce = calendarFocusRequestNonce,
        contentFocusEnabled = contentFocusEnabled,
        showCalendarInGrid = showCalendarInGrid,
        selectedEpochDay = selectedEpochDay,
        onSelectedEpochDayChange = onSelectedEpochDayChange,
        currentFocusedIndex = currentFocusedIndex,
        onFocusedIndexChange = onFocusedIndexChange,
        pinnedTopPadding = pinnedTopPadding,
        contentBottomPadding = contentBottomPadding,
        onRegisterBackToTopHandler = onRegisterBackToTopHandler,
        onExitHorizontalDirection = onExitHorizontalDirection,
        onExitUp = onExitUp,
        onExitDown = onExitDown,
        onOpenAnime = onOpenAnime,
    )
}

@Composable
private fun rememberScheduleBatch(params: ScheduleReadyParams, data: SchedulePage): MutableIntState? {
    // On a fresh TV page the calendar alone can consume a whole frame. Keep the
    // complete grid and focus tree, then populate the two visible rows in order.
    // A restored or already displayed grid never re-enters this initial stage.
    val context = LocalContext.current
    val batch = remember(params.gridState) {
        val atStart = params.gridState.firstVisibleItemIndex == 0 && params.gridState.firstVisibleItemScrollOffset == 0
        if (params.showCalendarInGrid && atStart && context.isTelevisionDevice() && data.visibleItems.isNotEmpty()) {
            mutableIntStateOf(0)
        } else null
    }
    if (batch != null) {
        LaunchedEffect(batch) {
            withFrameNanos { batch.intValue = 1 }
            withFrameNanos { batch.intValue = 2 }
        }
    }
    return batch
}

// BrowseScheduleReadyContent
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun ScheduleReadyContent(
    params: ScheduleReadyParams,
    data: SchedulePage,
    layout: ScheduleReadyLayout,
    actions: ScheduleReadyActions,
    focusController: BrowseGridFocusController,
    internalCalendarFocusRequestNonce: Long,
    suppressCalendarFocusAfterBackToTop: Boolean,
) {
    val batch = rememberScheduleBatch(params, data)
    val posterWidth = layout.grid.posterWidthPx()
    BrowsePosterPrefetch(
        gridState = params.gridState,
        items = data.visibleItems,
        posterUrl = { it.anime.posterUrl },
        columnsCount = layout.columnsCount,
        posterWidthPx = posterWidth,
        enabled = params.contentFocusEnabled,
        leadingItemCount = layout.leadingGridItemCount,
    )
    BrowseGridScrollLocalProvider(touchOverscrollEnabled = layout.touchOverscrollEnabled) {
        ClientBrowseGrid(
            grid = layout.grid,
            state = params.gridState,
            modifier = Modifier
                .browseTouchBounceOverscroll(
                    enabled = layout.touchOverscrollEnabled,
                    gridState = params.gridState,
                )
                .focusGroup(),
            padding = PaddingValues(
                start = layout.grid.padding,
                top = layout.gridTopContentPadding,
                end = layout.grid.padding,
                bottom = layout.gridBottomContentPadding,
            ),
            lead = if (!params.showCalendarInGrid) null else BrowseLead("schedule-calendar") {
                ScheduleCalendarLead(
                    params, data, layout.filterFocusRequester, layout.calendarWidth, actions,
                    internalCalendarFocusRequestNonce, suppressCalendarFocusAfterBackToTop,
                )
            },
            paging = params.refresh,
            enabled = params.contentFocusEnabled,
            onLoadMore = {}, onRetry = params.onRetry, retryInput = Modifier,
            titles = data.titles,
            schedule = data.posters,
            preparing = { index -> batch != null && batch.intValue < if (index < layout.columnsCount) 1 else 2 },
            navigation = BrowseGridNavigation(
                focusController, layout.itemFocusRequesters, LocalBrowseSelection.current ?: remember(params.gridState) { BrowseGridSelection() },
                params.gridTab, params.focusFirstRequest, params.focusCurrentRequestNonce,
                onSide = params.onExitHorizontalDirection, onUp = actions::requestCalendarFocus,
                onDown = params.onExitDown, beforeExit = LocalAppNavigationController.current::scrollFocusedRegion,
                emptyTarget = layout.filterFocusRequester.takeIf { data.filterEmpty },
            ),
            open = { _, anime -> params.onOpenAnime(anime.id) },
        )
    }
}

@Composable
private fun ScheduleCalendarLead(
    params: ScheduleReadyParams,
    data: SchedulePage,
    filterFocusRequester: FocusRequester,
    calendarWidth: Dp,
    actions: ScheduleReadyActions,
    internalFocusRequestNonce: Long,
    suppressFocusAfterBackToTop: Boolean,
) {
    val focusEnabled = params.contentFocusEnabled && !suppressFocusAfterBackToTop
    ClientScheduleControls(
        page = data,
        onSelectScope = params.onSelectScope,
        entry = filterFocusRequester,
        onSelectDay = actions::selectDay,
        layout = ScheduleLayout.Strip(
            width = calendarWidth,
            focusEnabled = focusEnabled,
            dayInput = Modifier.clearFocusAfterTouch(navigable = false),
            focusEffect = { runtime ->
                ScheduleCalendarFocusEffect(
                    runtime, params.calendarFocusRequestNonce * 1_000_000L + internalFocusRequestNonce, focusEnabled,
                )
            },
            onSide = params.onExitHorizontalDirection,
            onUp = params.onExitUp,
            requestCalendar = actions::requestCalendarFocus,
            requestContent = actions::requestContentFocus,
        ),
    )
}

@Composable
private fun ScheduleDaySelectionEffect(
    params: ScheduleReadyParams,
    data: SchedulePage,
    actions: ScheduleReadyActions,
) {
    LaunchedEffect(data.dayGroupKeys, data.retainedEpochDay, params.selectedEpochDay) {
        if (params.selectedEpochDay != data.retainedEpochDay) {
            params.onSelectedEpochDayChange(data.retainedEpochDay)
        }
        if (data.dayGroups.isEmpty()) actions.updateFocusedIndex(-1)
        else if (params.selectedEpochDay !in data.dayGroupKeys) actions.updateFocusedIndex(0)
    }
}

@Composable
private fun ScheduleBackToTopRegistrationEffect(
    params: ScheduleReadyParams,
    data: SchedulePage,
    actions: ScheduleReadyActions,
) {
    val latestActions by rememberUpdatedState(actions)
    DisposableEffect(data.visibleItems.size, params.onRegisterBackToTopHandler) {
        val register = params.onRegisterBackToTopHandler
        if (register != null && data.visibleItems.isNotEmpty()) {
            register(
                HomeBackToTopHandler(
                    section = BrowseSection.Schedule,
                    canHandle = { latestActions.canHandleBackToTop() },
                    handle = { latestActions.handleBackToTop(it) },
                ),
            )
        } else {
            register?.invoke(null)
        }
        onDispose { register?.invoke(null) }
    }
}

@Composable
private fun ScheduleFocusedIndexEffect(
    params: ScheduleReadyParams,
    data: SchedulePage,
    actions: ScheduleReadyActions,
) {
    LaunchedEffect(data.visibleItems.size) {
        actions.updateFocusedIndex(
            normalizedScheduleFocusedIndex(
                itemCount = data.visibleItems.size,
                currentIndex = params.currentFocusedIndex(),
            ),
        )
    }
}

// BrowseScheduleReadyGrid
@Composable
internal fun ScheduleReadyGridRoot(params: ScheduleReadyParams) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val data = params.page
        val layout = rememberScheduleReadyLayout(params, data, maxWidth, maxHeight)
        ScheduleReadyCoordinator(params, data, layout)
    }
}

// BrowseScheduleReadyRuntime
@Composable
internal fun ScheduleReadyCoordinator(
    params: ScheduleReadyParams,
    data: SchedulePage,
    layout: ScheduleReadyLayout,
) {
    val focusScope = rememberCoroutineScope()
    val uiControls = LocalAppNavigationController.current
    var internalCalendarFocusRequestNonce by remember { mutableLongStateOf(0L) }
    var suppressCalendarFocusAfterBackToTop by remember(data.scheduleDayKey) { mutableStateOf(false) }
    val updateFocusedIndex = { index: Int ->
        if (params.currentFocusedIndex() != index) params.onFocusedIndexChange(index)
    }
    val focusController = browseGridFocusController(
        gridState = params.gridState,
        itemFocusRequesters = layout.itemFocusRequesters,
        itemCount = data.visibleItems.size,
        columns = layout.columnsCount,
        leadingGridItemCount = layout.leadingGridItemCount,
        currentFocusedIndex = params.currentFocusedIndex,
        updateFocusedIndex = updateFocusedIndex,
        protectedTopPx = layout.focusedGridTopInsetPx,
        protectedBottomPx = layout.focusedGridBottomInsetPx,
        focusedItemHeightPx = layout.focusedGridItemHeightPx,
        focusScope = focusScope,
    )
    val actions = ScheduleReadyActions(
        params = params,
        data = data,
        layout = layout,
        focusController = focusController,
        focusScope = focusScope,
        uiControls = uiControls,
        setSuppressCalendarFocusAfterBackToTop = { suppressCalendarFocusAfterBackToTop = it },
        incrementCalendarFocusNonce = { internalCalendarFocusRequestNonce += 1L },
    )

    ScheduleDaySelectionEffect(params, data, actions)
    ScheduleBackToTopRegistrationEffect(params, data, actions)
    ScheduleFocusedIndexEffect(params, data, actions)
    ScheduleReadyContent(
        params = params,
        data = data,
        layout = layout,
        actions = actions,
        focusController = focusController,
        internalCalendarFocusRequestNonce = internalCalendarFocusRequestNonce,
        suppressCalendarFocusAfterBackToTop = suppressCalendarFocusAfterBackToTop,
    )
}

// BrowseScheduleReadySection
@Composable
internal fun ScheduleReadySection(
    page: SchedulePage,
    refresh: PagingUiState = PagingUiState(canLoadMore = false),
    onRetry: () -> Unit = {},
    onSelectScope: (ScheduleScope) -> Unit,
    gridState: LazyGridState,
    focusFirstRequest: FocusFirstRequest,
    focusCurrentRequestNonce: Long,
    calendarFocusRequestNonce: Long = 0L,
    contentFocusEnabled: Boolean = true,
    showCalendarInGrid: Boolean = true,
    selectedEpochDay: Long,
    onSelectedEpochDayChange: (Long) -> Unit,
    currentFocusedIndex: () -> Int,
    onFocusedIndexChange: (Int) -> Unit,
    pinnedTopPadding: Dp = 0.dp,
    contentBottomPadding: Dp = 0.dp,
    onRegisterBackToTopHandler: ((HomeBackToTopHandler?) -> Unit)? = null,
    onExitHorizontalDirection: (VisualGridDirection) -> Boolean = { true },
    onExitUp: () -> Boolean = { false },
    onExitDown: () -> Boolean = { false },
    onOpenAnime: (Long) -> Unit,
) {
    ScheduleReadyGridRoot(
        ScheduleReadyParams(
            page = page,
            refresh = refresh, onRetry = onRetry,
            onSelectScope = onSelectScope,
            gridTab = LocalGridTabPage.current,
            gridState = gridState,
            focusFirstRequest = focusFirstRequest,
            focusCurrentRequestNonce = focusCurrentRequestNonce,
            calendarFocusRequestNonce = calendarFocusRequestNonce,
            contentFocusEnabled = contentFocusEnabled,
            showCalendarInGrid = showCalendarInGrid,
            selectedEpochDay = selectedEpochDay,
            onSelectedEpochDayChange = onSelectedEpochDayChange,
            currentFocusedIndex = currentFocusedIndex,
            onFocusedIndexChange = onFocusedIndexChange,
            pinnedTopPadding = pinnedTopPadding,
            contentBottomPadding = contentBottomPadding,
            onRegisterBackToTopHandler = onRegisterBackToTopHandler,
            onExitHorizontalDirection = onExitHorizontalDirection,
            onExitUp = onExitUp,
            onExitDown = onExitDown,
            onOpenAnime = onOpenAnime,
        ),
    )
}

// BrowseScheduleReadyState
internal data class ScheduleReadyParams(
    val page: SchedulePage,
    val onSelectScope: (ScheduleScope) -> Unit,
    val gridState: LazyGridState,
    val focusFirstRequest: FocusFirstRequest,
    val focusCurrentRequestNonce: Long,
    val calendarFocusRequestNonce: Long,
    val contentFocusEnabled: Boolean,
    val showCalendarInGrid: Boolean,
    val selectedEpochDay: Long,
    val onSelectedEpochDayChange: (Long) -> Unit,
    val currentFocusedIndex: () -> Int,
    val onFocusedIndexChange: (Int) -> Unit,
    val pinnedTopPadding: Dp,
    val contentBottomPadding: Dp,
    val onRegisterBackToTopHandler: ((HomeBackToTopHandler?) -> Unit)?,
    val onExitHorizontalDirection: (VisualGridDirection) -> Boolean,
    val onExitUp: () -> Boolean,
    val onExitDown: () -> Boolean,
    val onOpenAnime: (Long) -> Unit,
    val gridTab: GridTabPage? = null,
    val refresh: PagingUiState = PagingUiState(canLoadMore = false),
    val onRetry: () -> Unit = {},
)

internal data class ScheduleReadyLayout(
    val grid: AdaptiveGrid,
    val filterFocusRequester: FocusRequester,
    val touchOverscrollEnabled: Boolean,
    val itemFocusRequesters: GridFocusRequesters,
    val focusedGridTopInsetPx: Float,
    val focusedGridBottomInsetPx: Float,
    val focusedGridItemHeightPx: Float,
    val leadingGridItemCount: Int,
    val gridTopContentPadding: Dp,
    val gridBottomContentPadding: Dp,
    val calendarWidth: Dp,
) {
    val columnsCount: Int get() = grid.columns
}

@Composable
internal fun rememberScheduleReadyLayout(
    params: ScheduleReadyParams,
    data: SchedulePage,
    maxWidth: Dp,
    maxHeight: Dp,
): ScheduleReadyLayout {
    val responsiveWidth = currentResponsiveWindowSizeDp().width
    val adaptive = adaptiveGrid(maxWidth)
    val density = LocalDensity.current
    val focusedGridTopInset = browseGridFocusedCardTopInset(params.pinnedTopPadding, responsiveWidth)
    val focusedGridBottomInset = BrowseFocusedCardBottomGap + params.contentBottomPadding
    val baseBottomPadding = if (params.contentBottomPadding > 0.dp) {
        focusedGridBottomInset
    } else {
        24.dp + BrowseFocusedCardBottomGap
    }
    val itemFocusRequesters = remember(data.scheduleDayKey, adaptive.columns) {
        GridFocusRequesters()
    }
    val touch = browseUsesTouchInput()
    return ScheduleReadyLayout(
        filterFocusRequester = remember { FocusRequester() },
        grid = adaptive,
        touchOverscrollEnabled = touch,
        itemFocusRequesters = itemFocusRequesters,
        focusedGridTopInsetPx = with(density) { focusedGridTopInset.toPx() },
        focusedGridBottomInsetPx = with(density) { focusedGridBottomInset.toPx() },
        focusedGridItemHeightPx = with(density) {
            adaptive.itemHeight.toPx()
        },
        leadingGridItemCount = if (params.showCalendarInGrid) 1 else 0,
        gridTopContentPadding = if (params.showCalendarInGrid) {
            params.pinnedTopPadding
        } else {
            params.pinnedTopPadding + BrowseGridTopContentPadding
        },
        gridBottomContentPadding = browseGridFocusedCardBottomPadding(
            touch = touch,
            maxHeight = maxHeight,
            itemHeight = adaptive.itemHeight,
            topInset = focusedGridTopInset,
            bottomInset = focusedGridBottomInset,
            basePadding = baseBottomPadding,
        ),
        // Calendar spans all columns. LazyVerticalGrid rounds the two edge insets separately.
        calendarWidth = with(density) {
            (maxWidth.roundToPx() - 2 * adaptive.padding.roundToPx()).coerceAtLeast(0).toDp()
        },
    )
}

internal class ScheduleReadyActions(
    private val params: ScheduleReadyParams,
    private val data: SchedulePage,
    private val layout: ScheduleReadyLayout,
    private val focusController: BrowseGridFocusController,
    private val focusScope: CoroutineScope,
    private val uiControls: AppNavigationController,
    private val setSuppressCalendarFocusAfterBackToTop: (Boolean) -> Unit,
    private val incrementCalendarFocusNonce: () -> Unit,
) {
    fun updateFocusedIndex(index: Int) {
        if (params.currentFocusedIndex() != index) {
            params.onFocusedIndexChange(index)
        }
    }

    fun requestCalendarFocus(): Boolean {
        if (!params.showCalendarInGrid) return params.onExitUp()
        setSuppressCalendarFocusAfterBackToTop(false)
        focusController.cancelPendingRequest()
        uiControls.launch(focusScope, this, UiControlOperation.NavigationLatest) {
            if (params.gridState.firstVisibleItemIndex != 0 || params.gridState.firstVisibleItemScrollOffset != 0) {
                params.gridState.animateScrollToItem(0, 0)
            }
            withFrameNanos { }
            incrementCalendarFocusNonce()
        }
        return true
    }

    fun requestContentFocus(): Boolean {
        setSuppressCalendarFocusAfterBackToTop(false)
        if (data.visibleItems.isEmpty()) return false
        uiControls.cancel(UiControlOperation.NavigationLatest)
        return focusController.moveFocusTo(0)
    }

    fun canHandleBackToTop(): Boolean {
        return params.gridState.canHandleBrowseRootBackToTop(BrowseSection.Schedule)
    }

    fun handleBackToTop(withFocus: Boolean): Boolean {
        if (!canHandleBackToTop()) return false
        focusController.cancelPendingRequest()
        if (!withFocus || data.visibleItems.isEmpty()) {
            uiControls.launch(focusScope, this, UiControlOperation.NavigationLatest) {
                params.gridState.animateScrollToItem(0, 0)
            }
            return true
        }
        setSuppressCalendarFocusAfterBackToTop(true)
        uiControls.launch(focusScope, this, UiControlOperation.NavigationLatest) {
            try {
                focusController.returnToFirstItem()
            } finally {
                setSuppressCalendarFocusAfterBackToTop(false)
            }
        }
        return true
    }

    fun selectDay(epochDay: Long) {
        params.onSelectedEpochDayChange(epochDay)
        updateFocusedIndex(0)
        focusController.cancelPendingRequest()
        uiControls.launch(focusScope, this, UiControlOperation.ContentScrollLatest) {
            params.gridState.animateScrollToItem(0, 0)
        }
    }
}

internal fun normalizedScheduleFocusedIndex(itemCount: Int, currentIndex: Int): Int {
    return when {
        itemCount <= 0 -> -1
        currentIndex < 0 -> 0
        currentIndex >= itemCount -> itemCount - 1
        else -> currentIndex
    }
}
