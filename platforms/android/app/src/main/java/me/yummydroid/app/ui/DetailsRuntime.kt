package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.dp
import me.yummydroid.app.AnimeDetailsExtras
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.VideoVariant

// DetailsContentRuntime
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DetailsContentRuntime(
    model: DetailsContentModel,
    actions: DetailsContentActions,
) {
    val presentation = rememberDetailsContentPresentation(model)
    val focusGridState = rememberVisualFocusGridState(
        size = presentation.focusLayout.size,
        key = model.details.id,
    )
    val layerFocusState = rememberDetailsLayerFocusState()
    DetailsBackToTopEffect(model.screenUiState, model.interactive, focusGridState)
    DetailsContentFocusEffects(
        model = model,
        actions = actions,
        presentation = presentation,
        focusGridState = focusGridState,
        layerFocusState = layerFocusState,
    )
    CompositionLocalProvider(LocalBringIntoViewSpec provides DetailsBringIntoViewSpec) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .wrapContentWidth()
                .widthIn(max = 1280.dp)
                .fillMaxSize()
                .onFocusChanged { focusState ->
                    layerFocusState.hasFocus = focusState.isFocused || focusState.hasFocus
                }
                .detailsVerticalScroll(model.screenUiState.scrollState, focusGridState),
        ) {
            DetailsContentSections(model, actions, presentation, focusGridState)
        }
    }
}

// DetailsScreenRuntime
internal class DetailsScreenUiState(
    val comments: DetailsDiscussionState = DetailsDiscussionState(),
    val visit: Int = 0,
) {
    val scrollState = ScrollState(0)
    var onBackToTop: ((withFocus: Boolean) -> Boolean)? = null
    val recommendationsScrollState = LazyListState()
    var relatedExpanded by mutableStateOf(false)
    var retainedFocusKey by mutableStateOf<Any?>(null)
    var suppressInitialFocusOnReactivation by mutableStateOf(false)
}

@Composable
private fun DetailsBackToTopEffect(
    screen: DetailsScreenUiState,
    interactive: Boolean,
    focusGrid: VisualFocusGridState,
) {
    if (!interactive) return
    val controller = LocalAppNavigationController.current
    val window = LocalView.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val grid by rememberUpdatedState(focusGrid)
    DisposableEffect(screen, controller, window, focusManager) {
        val scroll = screen.scrollState
        screen.onBackToTop = handle@{ withFocus ->
            // A dialog has its own Back handling. Never move the page behind it.
            if (!controller.ownsFocus(window)) return@handle true
            if (controller.isActive(UiControlOperation.NavigationSerial, screen)) return@handle true
            if (scroll.value == 0) return@handle false
            controller.invalidateFocus()
            focusManager.clearFocus(force = true)
            controller.launch(scope, screen, UiControlOperation.NavigationSerial) {
                scroll.animateScrollTo(0, tween(240))
                // Wait for the hero to be placed before its new focus can request relocation.
                withFrameNanos { }
                if (withFocus) {
                    grid.requestFirstAvailableFocus()
                } else {
                    grid.forgetLastFocus()
                    screen.retainedFocusKey = null
                }
            }
            true
        }
        onDispose {
            screen.onBackToTop = null
            controller.cancel(screen, UiControlOperation.NavigationSerial)
        }
    }
}

@Composable
internal fun DetailsScreenModern(
    state: YummyDroidUiState,
    screenUiState: DetailsScreenUiState,
    interactive: Boolean,
    activeFocusRequestNonce: Long,
    retainedFocusRequestNonce: Long = 0L,
    onRefresh: () -> Unit,
    onRetrySimilar: () -> Unit = {},
    onOpenAnime: (Long) -> Unit,
    onOpenLogin: () -> Unit,
    onTitleCatalog: (Long, BrowseFilters) -> Unit,
    onSelectVideoGroup: (String) -> Unit,
    onPlayVideo: (VideoVariant) -> Unit,
    onPlayVideoAt: (VideoVariant, Long) -> Unit,
    onSelectAnimeListMark: (UserAnimeListMark?) -> Unit,
    onToggleFavorite: () -> Unit,
    onSetAnimeRating: (Int?) -> Unit,
    onAddAnimeComment: (String) -> Unit,
    onToggleVideoSubscription: (VideoVariant) -> Unit,
    onResolveSampledDownloadQualities: suspend (Set<String>, List<VideoVariant>) -> Map<String, List<PreferredQuality>>,
    onDownloadAllVideos: (DownloadPlan) -> Unit,
    onResetAnimeWatchProgress: (Long) -> Unit,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    onRegisterDpadFocusRecoveryHandler: ((() -> Boolean)?) -> Unit = {},
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        DetailsStateContent(
            state = state.details,
            onRetry = onRefresh,
            emptyMessage = uiText(UiStringKey.AnimeCardNotFound),
        ) { details ->
            val context = LocalContext.current
            DetailsContentRuntime(
                model = DetailsContentModel(
                    details = details,
                    screenUiState = screenUiState,
                    interactive = interactive,
                    activeFocusRequestNonce = activeFocusRequestNonce,
                    retainedFocusRequestNonce = retainedFocusRequestNonce,
                    settings = state.settings,
                    videos = state.videos,
                    voiceEdit = state.voiceEdit,
                    selectedGroup = state.selectedVideoGroup,
                    auth = state.auth,
                    animeMark = state.animeMark,
                    detailsExtras = state.detailsExtras,
                    commentSubmission = state.commentSubmission,
                    forcedOfflineMode = state.offlineTitleMode,
                    networkUnavailable = state.networkUnavailable,
                    playbackProgress = state.playbackProgress,
                    playbackHistory = state.playbackHistory,
                ),
                actions = DetailsContentActions(
                    onOpenAnime = onOpenAnime,
                    onOpenLogin = onOpenLogin,
                    onTitleCatalog = onTitleCatalog,
                    onSelectVideoGroup = onSelectVideoGroup,
                    onPlayVideo = { video ->
                        if (video.isExternalVideo) context.openExternalVideo(video) else onPlayVideo(video)
                    },
                    onPlayVideoAt = { video, position ->
                        if (video.isExternalVideo) context.openExternalVideo(video) else onPlayVideoAt(video, position)
                    },
                    onSelectAnimeListMark = onSelectAnimeListMark,
                    onToggleFavorite = onToggleFavorite,
                    onSetAnimeRating = onSetAnimeRating,
                    onAddAnimeComment = onAddAnimeComment,
                    onToggleVideoSubscription = onToggleVideoSubscription,
                    onResolveSampledDownloadQualities = onResolveSampledDownloadQualities,
                    onDownloadAllVideos = onDownloadAllVideos,
                    onResetAnimeWatchProgress = onResetAnimeWatchProgress,
                    onRegisterModalInputActionHandler = onRegisterModalInputActionHandler,
                    onRegisterDpadFocusRecoveryHandler = onRegisterDpadFocusRecoveryHandler,
                    onRetry = onRefresh,
                    onRetrySimilar = onRetrySimilar,
                ),
            )
        }
        if (state.offlineTitleMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .avoidCornerCutout(atStart = false)
                    .padding(16.dp),
            ) {
                OfflineModeChip()
            }
        }
    }
}

// DetailsBringIntoViewPolicy
@OptIn(ExperimentalFoundationApi::class)
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
internal val DetailsBringIntoViewSpec = object : BringIntoViewSpec {
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override val scrollAnimationSpec: AnimationSpec<Float> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessHigh,
    )

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val space = containerSize - size
        // A tall item may cover the viewport at any offset between its two edges.
        if (space <= 0f) return offset - offset.coerceIn(space, 0f)
        val guard = minOf(containerSize * 0.06f, 56f, space / 2f)
        return offset - offset.coerceIn(guard, space - guard)
    }
}

private class DetailsScrollBounds {
    var viewport: LayoutCoordinates? = null
    fun pageDistance(focused: LayoutCoordinates?, direction: VisualGridDirection): Float {
        val parent = viewport?.takeIf { it.isAttached } ?: return 0f
        val child = focused?.takeIf { it.isAttached } ?: return 0f
        val height = parent.size.height
        if (height <= 0 || child.size.height <= height) return 0f
        val bounds = parent.localBoundingBoxOf(child, clipBounds = false)
        val step = height * 0.6f
        return when (direction) {
            VisualGridDirection.Up -> bounds.top.coerceIn(-step, 0f)
            VisualGridDirection.Down -> (bounds.bottom - height).coerceIn(0f, step)
            else -> 0f
        }
    }
}

internal fun Modifier.detailsVerticalScroll(scroll: ScrollState, focusGrid: VisualFocusGridState): Modifier = composed {
    val bounds = remember { DetailsScrollBounds() }
    val controller = LocalAppNavigationController.current
    val scope = rememberCoroutineScope()
    onPlaced { bounds.viewport = it }
        .navigationKeyPolicy { event ->
            if (event.type != KeyEventType.KeyDown) return@navigationKeyPolicy false
            val direction = event.key.toVisualGridDirectionOrNull() ?: return@navigationKeyPolicy false
            val distance = bounds.pageDistance(focusGrid.focusedCoordinates, direction)
            if (kotlin.math.abs(distance) < 0.5f) return@navigationKeyPolicy false
            controller.launch(scope, scroll, UiControlOperation.ContentScrollLatest) {
                scroll.animateScrollBy(distance, tween(120))
            }
        }
        .focusGroup()
        .navigationVerticalScroll(scroll)
}

// DetailsContentFocus
internal class DetailsLayerFocusState {
    var hasFocus by mutableStateOf(false)
}

@Composable
internal fun rememberDetailsLayerFocusState(): DetailsLayerFocusState = remember {
    DetailsLayerFocusState()
}

@Composable
internal fun DetailsContentFocusEffects(
    model: DetailsContentModel,
    actions: DetailsContentActions,
    presentation: DetailsContentPresentation,
    focusGridState: VisualFocusGridState,
    layerFocusState: DetailsLayerFocusState,
) {
    RetainDetailsFocusKeyEffect(model.screenUiState, focusGridState)
    RegisterDetailsFocusRecoveryEffect(model.screenUiState, actions, focusGridState, layerFocusState)
    RequestDetailsFocusEffect(model, presentation, focusGridState)
}

@Composable
private fun RetainDetailsFocusKeyEffect(
    screenUiState: DetailsScreenUiState,
    focusGridState: VisualFocusGridState,
) {
    val lastFocusedDetailsKey = focusGridState.lastFocusedKey
    LaunchedEffect(lastFocusedDetailsKey) {
        if (lastFocusedDetailsKey != null) {
            screenUiState.retainedFocusKey = lastFocusedDetailsKey
        }
    }
}

@Composable
private fun RegisterDetailsFocusRecoveryEffect(
    screenUiState: DetailsScreenUiState,
    actions: DetailsContentActions,
    focusGridState: VisualFocusGridState,
    layerFocusState: DetailsLayerFocusState,
) {
    fun recoverFirstDetailsFocusIfMissing(): Boolean {
        if (layerFocusState.hasFocus && focusGridState.focusedIndex != null) return false
        val restored = focusGridState.requestFocusByKey(screenUiState.retainedFocusKey) == true ||
            focusGridState.requestRetainedOrFirstAvailableFocus()
        if (restored) screenUiState.suppressInitialFocusOnReactivation = false
        return restored
    }

    DisposableEffect(focusGridState, actions.onRegisterDpadFocusRecoveryHandler) {
        actions.onRegisterDpadFocusRecoveryHandler(::recoverFirstDetailsFocusIfMissing)
        onDispose { actions.onRegisterDpadFocusRecoveryHandler(null) }
    }
}

@Composable
private fun RequestDetailsFocusEffect(
    model: DetailsContentModel,
    presentation: DetailsContentPresentation,
    focusGridState: VisualFocusGridState,
) {
    val screenUiState = model.screenUiState
    val detailsId = model.details.id
    val focusLayoutSize = presentation.focusLayout.size
    val inputMode = LocalInputModeManager.current
    val shouldRestore = model.retainedFocusRequestNonce > 0L &&
        (screenUiState.retainedFocusKey != null || screenUiState.suppressInitialFocusOnReactivation)
    UiControlEffect(
        model.retainedFocusRequestNonce,
        detailsId,
        focusLayoutSize,
        operation = UiControlOperation.RestoreFocus,
        enabled = shouldRestore,
    ) {
        repeat(8) {
            withFrameNanos { }
            val retained = screenUiState.retainedFocusKey
            val restored = when {
                retained != null -> focusGridState.requestFocusByKey(retained) == true
                inputMode.inputMode == InputMode.Keyboard -> focusGridState.requestRetainedOrFirstAvailableFocus()
                else -> focusGridState.requestLastFocusedFocus()
            }
            if (restored) {
                screenUiState.suppressInitialFocusOnReactivation = false
                return@UiControlEffect
            }
        }
    }
}

// DetailsFocusLayoutPolicy
internal fun buildDetailsFocusLayout(
    counts: DetailsFocusCounts,
    order: List<DetailsFocusBlock> = defaultDetailsSectionOrder,
): DetailsFocusLayout {
    val offlineThreadsOffset = counts.hero.coerceAtLeast(DETAILS_HERO_FOCUS_GRAPH_SIZE)
    var nextIndex = offlineThreadsOffset + counts.offlineActions
    val offsets = mutableMapOf<DetailsFocusBlock, Int>()

    for (block in order) {
        val count = when (block) {
            DetailsFocusBlock.Screenshots -> counts.screenshots
            DetailsFocusBlock.RelatedAnime -> counts.relatedAnime
            DetailsFocusBlock.Recommendations -> counts.recommendations
            DetailsFocusBlock.Comments -> counts.comments
        }
        offsets[block] = nextIndex
        nextIndex += count.coerceAtLeast(0)
    }

    return DetailsFocusLayout(
        size = nextIndex,
        offlineThreadsOffset = offlineThreadsOffset,
        offsets = offsets,
        order = offsets.keys.toList(),
    )
}

internal fun detailsExpandedListFocusCount(itemCount: Int, expanded: Boolean): Int {
    if (itemCount <= 0) return 0
    return 1 + if (expanded) itemCount else 0
}

internal fun detailsCommentsFocusItemCount(
    extrasReady: Boolean,
    commentCount: Int,
    isAuthorized: Boolean,
    expanded: Boolean,
    hasPagingError: Boolean = false,
): Int {
    if (!extrasReady) return 0
    if (!expanded) return 1
    return CommentSectionLayout(isAuthorized, commentCount.coerceAtLeast(0), hasPagingError).size
}

internal fun detailsHorizontalEdgeNavigationIsBlocked(
    localIndex: Int,
    itemCount: Int,
    direction: VisualGridDirection,
): Boolean {
    if (itemCount <= 0) return false
    return when (direction) {
        VisualGridDirection.Left -> localIndex == 0
        VisualGridDirection.Right -> localIndex == itemCount - 1
        VisualGridDirection.Up,
        VisualGridDirection.Down -> false
    }
}

internal fun detailsHorizontalEdgeBlockedDirections(
    localIndex: Int,
    itemCount: Int,
): Set<VisualGridDirection> {
    val blockLeft = detailsHorizontalEdgeNavigationIsBlocked(localIndex, itemCount, VisualGridDirection.Left)
    val blockRight = detailsHorizontalEdgeNavigationIsBlocked(localIndex, itemCount, VisualGridDirection.Right)
    return when {
        blockLeft && blockRight -> DetailsBothHorizontalEdgeDirections
        blockLeft -> DetailsLeftHorizontalEdgeDirection
        blockRight -> DetailsRightHorizontalEdgeDirection
        else -> emptySet()
    }
}

private val DetailsLeftHorizontalEdgeDirection = setOf(VisualGridDirection.Left)
private val DetailsRightHorizontalEdgeDirection = setOf(VisualGridDirection.Right)
private val DetailsBothHorizontalEdgeDirections = setOf(VisualGridDirection.Left, VisualGridDirection.Right)

// DetailsFocusModels
internal data class DetailsFocusLayout(
    val size: Int,
    val offlineThreadsOffset: Int,
    private val offsets: Map<DetailsFocusBlock, Int>,
    val order: List<DetailsFocusBlock>,
) {
    fun offset(block: DetailsFocusBlock): Int = offsets.getValue(block)
}

internal data class DetailsFocusCounts(
    val screenshots: Int,
    val relatedAnime: Int,
    val recommendations: Int,
    val comments: Int,
    val offlineActions: Int = 0,
    val hero: Int = DETAILS_HERO_FOCUS_GRAPH_SIZE,
)

internal object DetailsFocusBlockKey {
    const val Community = "details:community"
    const val HeroPoster = "details:hero-poster"
    const val HeroActions = "details:hero-actions"
    const val HeroStats = "details:hero-stats"
    const val HeroFacts = "details:hero-facts"
    const val HeroMarks = "details:hero-marks"
    const val Screenshots = "details:screenshots"
    const val RelatedAnime = "details:related-anime"
    const val Recommendations = "details:recommendations"
    const val Comments = "details:comments"
}

// DetailsFocusResolver
internal data class DetailsCommentFocus(
    val expanded: Boolean,
    val count: Int = 0,
    val failed: Boolean = false,
)

internal fun resolveDetailsFocusLayout(
    details: AnimeDetails,
    auth: AuthUiState,
    detailsExtras: LoadState<AnimeDetailsExtras>,
    forcedOfflineMode: Boolean,
    relatedExpanded: Boolean,
    comments: DetailsCommentFocus,
    offlineActions: Int = 0,
    order: List<DetailsFocusBlock> = defaultDetailsSectionOrder,
): DetailsFocusLayout {
    val extras = (detailsExtras as? LoadState.Ready)?.data
    return buildDetailsFocusLayout(
        DetailsFocusCounts(
            hero = DetailsFactFocus(details).heroSize,
            screenshots = details.screenshots.size.coerceAtMost(DetailsScreenshotLimit),
            relatedAnime = detailsExpandedListFocusCount(details.relatedAnime.size, relatedExpanded),
            offlineActions = offlineActions,
            recommendations = when {
                forcedOfflineMode -> 0
                extras?.similar?.failed == true -> 1
                else -> extras?.recommendations?.size ?: 0
            },
            comments = if (forcedOfflineMode) {
                0
            } else {
                detailsCommentsFocusItemCount(
                    extrasReady = extras != null,
                    commentCount = comments.count,
                    isAuthorized = auth.profile != null,
                    expanded = comments.expanded,
                    hasPagingError = comments.failed,
                )
            },
        ),
        order = order,
    )
}
