package me.yummydroid.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.data.Anime

// BrowseAnimeGridContent
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun AnimeGridContent(
    params: AnimeGridParams,
    animes: List<Anime>,
    layout: AnimeGridLayout,
    focusController: BrowseGridFocusController,
) {
    if (params.header != null) {
        val grid = params.gridState
        SideEffect(grid) {
            // Before remeasure, anchor the top to index 0 instead of the first poster's key.
            if (!grid.isScrollInProgress && grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0) {
                grid.requestScrollToItem(0)
            }
        }
    }
    val navigation = BrowseGridNavigation(
        focusController, layout.itemFocusRequesters, LocalBrowseSelection.current ?: remember(params.gridState) { BrowseGridSelection() },
        params.gridTab, params.focusFirstRequest, params.focusCurrentRequestNonce,
        onSide = params.onExitHorizontalDirection,
        onUp = { params.header?.focus?.requestFocusSafely() == true || params.onExitUp() },
        onDown = params.onExitDown, beforeExit = LocalAppNavigationController.current::scrollFocusedRegion,
    )
    ShelfScrollViewport {
        BrowseGridScrollLocalProvider(touchOverscrollEnabled = layout.touchOverscrollEnabled) {
            ClientBrowseGrid(
                grid = layout.grid,
                state = params.gridState,
                padding = PaddingValues(
                    start = layout.grid.padding,
                    top = layout.topContentPadding,
                    end = layout.grid.padding,
                    bottom = layout.bottomContentPadding,
                ),
                modifier = Modifier
                    .browseTouchBounceOverscroll(
                        enabled = layout.touchOverscrollEnabled,
                        gridState = params.gridState,
                    )
                    .focusGroup(),
                titles = animes,
                lead = params.header?.let { header -> BrowseLead("resume") { header.content() } },
                paging = params.pagingState,
                enabled = params.contentFocusEnabled,
                onLoadMore = params.onLoadMore,
                onRetry = params.onLoadMore,
                navigation = navigation,
            ) { _, anime -> params.onOpenAnime(anime.id) }
        }
    }
}

@Composable
private fun AnimeGridBackToTopRegistrationEffect(
    params: AnimeGridParams,
    animes: List<Anime>,
    layout: AnimeGridLayout,
    actions: AnimeGridActions,
) {
    val latestActions by rememberUpdatedState(actions)
    DisposableEffect(animes.size, layout.columnsCount, params.onRegisterBackToTopHandler) {
        val register = params.onRegisterBackToTopHandler
        if (register != null && animes.isNotEmpty() && layout.columnsCount > 0) {
            register(
                HomeBackToTopHandler(
                    section = params.backToTopSection,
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
internal fun AnimeGridCoordinator(
    params: AnimeGridParams,
    animes: List<Anime>,
    layout: AnimeGridLayout,
) {
    BrowsePosterPrefetch(
        gridState = params.gridState,
        items = animes,
        posterUrl = { it.posterUrl },
        columnsCount = layout.columnsCount,
        posterWidthPx = layout.grid.posterWidthPx(),
        enabled = params.contentFocusEnabled,
        leadingItemCount = params.leadingItems,
    )
    val focusScope = rememberCoroutineScope()
    val uiControls = LocalAppNavigationController.current
    val updateFocusedIndex = { index: Int ->
        if (params.currentFocusedIndex() != index) params.onFocusedIndexChange(index)
    }
    val focusController = browseGridFocusController(
        gridState = params.gridState,
        itemFocusRequesters = layout.itemFocusRequesters,
        itemCount = animes.size,
        columns = layout.columnsCount,
        leadingGridItemCount = params.leadingItems,
        currentFocusedIndex = params.currentFocusedIndex,
        updateFocusedIndex = updateFocusedIndex,
        protectedTopPx = layout.focusedTopInsetPx,
        protectedBottomPx = layout.focusedBottomInsetPx,
        focusedItemHeightPx = layout.focusedItemHeightPx,
        focusScope = focusScope,
    )
    AnimeGridBackToTopRegistrationEffect(
        params, animes, layout, AnimeGridActions(params, focusController, focusScope, uiControls),
    )
    AnimeGridContent(params, animes, layout, focusController)
}

// BrowseAnimeGridSection
@Composable
internal fun AnimeGridSection(
    contentState: LoadState<List<Anime>>,
    pagingState: PagingUiState,
    gridState: LazyGridState,
    contentTopPadding: Dp = 0.dp,
    contentBottomPadding: Dp = 0.dp,
    focusFirstRequest: FocusFirstRequest,
    focusCurrentRequestNonce: Long,
    contentFocusEnabled: Boolean = true,
    currentFocusedIndex: () -> Int,
    onFocusedIndexChange: (Int) -> Unit,
    backToTopSection: BrowseSection,
    onRegisterBackToTopHandler: ((HomeBackToTopHandler?) -> Unit)? = null,
    empty: BrowseEmptyState,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onExitHorizontalDirection: (VisualGridDirection) -> Boolean = { true },
    onExitUp: () -> Boolean = { false },
    onExitDown: () -> Boolean = { false },
    onOpenAnime: (Long) -> Unit,
) {
    AnimeGridRoot(
        AnimeGridParams(
            contentState = contentState,
            pagingState = pagingState,
            gridState = gridState,
            contentTopPadding = contentTopPadding,
            contentBottomPadding = contentBottomPadding,
            focusFirstRequest = focusFirstRequest,
            focusCurrentRequestNonce = focusCurrentRequestNonce,
            contentFocusEnabled = contentFocusEnabled,
            currentFocusedIndex = currentFocusedIndex,
            onFocusedIndexChange = onFocusedIndexChange,
            backToTopSection = backToTopSection,
            header = if (backToTopSection == BrowseSection.Catalog) LocalShelfHeader.current else null,
            gridTab = LocalGridTabPage.current,
            onRegisterBackToTopHandler = onRegisterBackToTopHandler,
            empty = empty,
            onRetry = onRetry,
            onLoadMore = onLoadMore,
            onExitHorizontalDirection = onExitHorizontalDirection,
            onExitUp = onExitUp,
            onExitDown = onExitDown,
            onOpenAnime = onOpenAnime,
        ),
    )
}

@Composable
private fun AnimeGridRoot(params: AnimeGridParams) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val animes = params.contentState.readyListOrEmpty()
        val layout = rememberAnimeGridLayout(params, maxWidth, maxHeight)
        if (animes.isNotEmpty()) {
            AnimeGridCoordinator(params, animes, layout)
        } else {
            val status = BrowseResultStatus(params.contentState, params.pagingState)
            ClientBrowsePane(
                status, params.empty, params.onRetry,
                modifier = Modifier.padding(
                    top = BrowseGridTopContentPadding + params.contentTopPadding, bottom = params.contentBottomPadding,
                ),
                lead = params.header?.let { BrowseLead("resume") { it.content() } },
                gutter = layout.grid.padding,
                fallback = { params.header?.focus?.requestFocusSafely() == true || params.onExitUp() },
            ) {
                Modifier.statusActionFocus(
                    status.error ?: params.empty.message, params.focusCurrentRequestNonce,
                    params.contentFocusEnabled && (status.error != null || params.focusCurrentRequestNonce > 0L),
                ) { params.header?.focus?.requestFocusSafely() == true || params.onExitUp() }
            }
        }
    }
}

// BrowseAnimeGridState
internal data class AnimeGridParams(
    val contentState: LoadState<List<Anime>>,
    val pagingState: PagingUiState,
    val gridState: LazyGridState,
    val contentTopPadding: Dp,
    val contentBottomPadding: Dp,
    val focusFirstRequest: FocusFirstRequest,
    val focusCurrentRequestNonce: Long,
    val contentFocusEnabled: Boolean,
    val currentFocusedIndex: () -> Int,
    val onFocusedIndexChange: (Int) -> Unit,
    val backToTopSection: BrowseSection,
    val onRegisterBackToTopHandler: ((HomeBackToTopHandler?) -> Unit)?,
    val empty: BrowseEmptyState,
    val onRetry: () -> Unit,
    val onLoadMore: () -> Unit,
    val onExitHorizontalDirection: (VisualGridDirection) -> Boolean,
    val onExitUp: () -> Boolean,
    val onExitDown: () -> Boolean,
    val onOpenAnime: (Long) -> Unit,
    val header: ShelfHeader? = null,
    val gridTab: GridTabPage? = null,
) {
    val leadingItems: Int get() = if (header != null) 1 else 0
}

internal data class AnimeGridLayout(
    val grid: AdaptiveGrid,
    val touchOverscrollEnabled: Boolean,
    val topContentPadding: Dp,
    val bottomContentPadding: Dp,
    val itemFocusRequesters: GridFocusRequesters,
    val focusedTopInsetPx: Float,
    val focusedBottomInsetPx: Float,
    val focusedItemHeightPx: Float,
) {
    val columnsCount: Int get() = grid.columns
}

@Composable
internal fun rememberAnimeGridLayout(
    params: AnimeGridParams,
    maxWidth: Dp,
    maxHeight: Dp,
): AnimeGridLayout {
    val responsiveWidth = currentResponsiveWindowSizeDp().width
    val adaptive = adaptiveGrid(maxWidth)
    val density = LocalDensity.current
    val overlay = LocalShelfOverlayInsets.current
    val top = params.contentTopPadding + overlay.calculateTopPadding()
    val bottom = params.contentBottomPadding + overlay.calculateBottomPadding()
    val focusedTopInset = browseGridFocusedCardTopInset(top, responsiveWidth)
    val focusedBottomInset = BrowseFocusedCardBottomGap + bottom
    val baseBottomPadding = if (bottom > 0.dp) {
        focusedBottomInset
    } else {
        24.dp + BrowseFocusedCardBottomGap
    }
    val itemFocusRequesters = remember(params.backToTopSection, adaptive.columns) {
        GridFocusRequesters()
    }
    val touch = browseUsesTouchInput()
    return AnimeGridLayout(
        grid = adaptive,
        touchOverscrollEnabled = touch,
        topContentPadding = BrowseGridTopContentPadding + top,
        bottomContentPadding = browseGridFocusedCardBottomPadding(
            touch = touch,
            maxHeight = maxHeight + overlay.calculateTopPadding() + overlay.calculateBottomPadding(),
            itemHeight = adaptive.itemHeight,
            topInset = focusedTopInset,
            bottomInset = focusedBottomInset,
            basePadding = baseBottomPadding,
        ),
        itemFocusRequesters = itemFocusRequesters,
        focusedTopInsetPx = with(density) { focusedTopInset.toPx() },
        focusedBottomInsetPx = with(density) { focusedBottomInset.toPx() },
        focusedItemHeightPx = with(density) {
            adaptive.itemHeight.toPx()
        },
    )
}

internal class AnimeGridActions(
    private val params: AnimeGridParams,
    private val focusController: BrowseGridFocusController,
    private val focusScope: CoroutineScope,
    private val uiControls: AppNavigationController,
) {
    fun canHandleBackToTop(): Boolean {
        return params.gridState.canHandleBrowseRootBackToTop(params.backToTopSection)
    }

    fun handleBackToTop(withFocus: Boolean): Boolean {
        if (!canHandleBackToTop()) return false
        focusController.cancelPendingRequest()
        uiControls.launch(focusScope, this, UiControlOperation.NavigationLatest) {
            if (withFocus) focusController.returnToFirstItem()
            else params.gridState.animateScrollToItem(0, 0)
        }
        return true
    }
}

// BrowseGridLayout
internal val BrowseTvScheduleBlockGap = 10.dp
private const val BrowseTouchBounceOverscrollResistance = 0.48f

internal fun browseGridFocusedCardTopInset(
    contentTopPadding: Dp,
    maxWidth: Dp,
): Dp {
    if (contentTopPadding <= 0.dp) return 0.dp
    return if (maxWidth >= 720.dp) {
        maxOf(contentTopPadding, 56.dp + BrowseFocusedCardBottomGap)
    } else {
        contentTopPadding
    }
}

internal fun browseGridFocusedCardBottomPadding(
    touch: Boolean,
    maxHeight: Dp,
    itemHeight: Dp,
    topInset: Dp,
    bottomInset: Dp,
    basePadding: Dp,
): Dp {
    // Only keyboard and D-pad navigation need room to center the last focused row.
    if (touch || maxHeight <= 0.dp) return basePadding
    val safeHeight = (maxHeight - topInset - bottomInset).coerceAtLeast(0.dp)
    if (itemHeight <= 0.dp || safeHeight <= 0.dp) return basePadding

    val targetCenter = topInset + safeHeight / 2f
    val requiredPadding = maxHeight - targetCenter - itemHeight / 2f
    return maxOf(basePadding, requiredPadding.coerceAtLeast(0.dp))
}

@Composable
internal fun Modifier.browseTouchBounceOverscroll(
    enabled: Boolean,
    gridState: LazyGridState,
): Modifier {
    if (!enabled) return this

    val scope = rememberCoroutineScope()
    val offsetPx = remember { mutableFloatStateOf(0f) }
    val reboundJobRef = remember { arrayOfNulls<Job>(1) }
    val reboundSpec = remember {
        spring<Float>(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        )
    }

    fun cancelRebound() {
        reboundJobRef[0]?.cancel()
        reboundJobRef[0] = null
    }

    fun startRebound() {
        val start = offsetPx.floatValue
        if (abs(start) <= 0.5f) {
            offsetPx.floatValue = 0f
            return
        }
        cancelRebound()
        reboundJobRef[0] = scope.launch {
            val animatable = Animatable(start)
            animatable.animateTo(0f, reboundSpec) {
                offsetPx.floatValue = value
            }
            offsetPx.floatValue = 0f
        }
    }

    fun consumePull(deltaY: Float): Float {
        if (deltaY == 0f) return 0f
        val current = offsetPx.floatValue
        val pullingPastTop = deltaY > 0f && !gridState.canScrollBackward
        val pullingPastBottom = deltaY < 0f && !gridState.canScrollForward
        if (!pullingPastTop && !pullingPastBottom) return 0f

        cancelRebound()
        offsetPx.floatValue = current + deltaY * BrowseTouchBounceOverscrollResistance
        return deltaY
    }

    fun consumeReturn(deltaY: Float): Float {
        val current = offsetPx.floatValue
        if (current == 0f || deltaY == 0f) return 0f
        val returnsFromTop = current > 0f && deltaY < 0f
        val returnsFromBottom = current < 0f && deltaY > 0f
        if (!returnsFromTop && !returnsFromBottom) return 0f

        cancelRebound()
        val proposed = current + deltaY
        val consumed = when {
            current > 0f && proposed < 0f -> -current
            current < 0f && proposed > 0f -> -current
            else -> deltaY
        }
        offsetPx.floatValue = current + consumed
        return consumed
    }

    val connection = remember(gridState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val consumedY = consumeReturn(available.y)
                return if (consumedY != 0f) Offset(x = 0f, y = consumedY) else Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val consumedY = consumePull(available.y)
                return if (consumedY != 0f) Offset(x = 0f, y = consumedY) else Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (offsetPx.floatValue == 0f) return Velocity.Zero
                startRebound()
                return Velocity(x = 0f, y = available.y)
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (offsetPx.floatValue == 0f) return Velocity.Zero
                startRebound()
                return Velocity(x = 0f, y = available.y)
            }
        }
    }

    return this
        .nestedScroll(connection)
        .graphicsLayer {
            translationY = offsetPx.floatValue
        }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun BrowseGridScrollLocalProvider(
    touchOverscrollEnabled: Boolean,
    content: @Composable () -> Unit,
) {
    // Keep the grid at one call site so switching between a remote and touch
    // does not dispose every poster, focus requester and image painter.
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides BrowseGridNoopBringIntoViewSpec,
        LocalOverscrollFactory provides if (touchOverscrollEnabled) LocalOverscrollFactory.current else null,
        content = content,
    )
}

@Composable
internal fun browseUsesTouchInput(): Boolean {
    val input = LocalInputModeManager.current
    if (LocalUiControlEffectsEnabled.current) return input.inputMode == InputMode.Touch
    // Input in the player or a modal must not relayout the covered catalogue.
    return remember(input) {
        Snapshot.withoutReadObservation { input.inputMode == InputMode.Touch }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
private val BrowseGridNoopBringIntoViewSpec = object : BringIntoViewSpec {
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override val scrollAnimationSpec: AnimationSpec<Float> = tween(durationMillis = 0)

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

// BrowseLazyGridState
@Composable
internal fun rememberBrowseRootLazyGridState(): LazyGridState {
    return rememberSaveable(
        saver = listSaver(
            save = { state ->
                listOf(
                    state.firstVisibleItemIndex,
                    state.firstVisibleItemScrollOffset,
                )
            },
            restore = { values ->
                LazyGridState(
                    firstVisibleItemIndex = values.getOrElse(0) { 0 },
                    firstVisibleItemScrollOffset = values.getOrElse(1) { 0 },
                )
            },
        ),
    ) {
        LazyGridState()
    }
}
