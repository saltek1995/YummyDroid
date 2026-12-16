package me.yummydroid.app.ui

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.AnimeDetailsExtras
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.animeShareIntent
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.formatDuration
import me.yummydroid.app.formatRating
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyColors

// DetailsHeroRuntime
@Composable
internal fun DetailsHeroModern(
    model: DetailsHeroModel,
    actions: DetailsHeroActions,
    modifier: Modifier = Modifier,
    focusGridState: VisualFocusGridState? = null,
) {
    val localHeroFocusGridState = rememberVisualFocusGridState(
        size = DETAILS_HERO_FOCUS_GRAPH_SIZE,
        key = model.details.id,
    )
    Box(modifier = modifier) {
        model.details.backdropUrl?.let { backdrop ->
            PosterImage(
                url = backdrop,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(heroBackdropScrim()),
            )
        }
        DetailsHeroSiteLayout(
            model = model,
            actions = actions,
            heroFocusGridState = focusGridState ?: localHeroFocusGridState,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding(),
        )
    }
}

@Composable
private fun heroBackdropScrim(): Brush {
    val background = MaterialTheme.colorScheme.background
    return remember(background) {
        Brush.verticalGradient(
            colors = listOf(
                Color.Black.copy(alpha = 0.18f),
                background.copy(alpha = 0.48f),
                background.copy(alpha = 0.86f),
            ),
        )
    }
}
// DetailsHeroSiteLayout
@Composable
internal fun DetailsHeroSiteLayout(
    model: DetailsHeroModel,
    actions: DetailsHeroActions,
    heroFocusGridState: VisualFocusGridState,
    modifier: Modifier = Modifier,
) {
    val windowSize = currentWindowSizeDp()
    val responsiveWindowSize = currentResponsiveWindowSizeDp()
    BoxWithConstraints(modifier = modifier) {
        val geometry = resolveDetailsHeroLayoutGeometry(
            maxWidth = maxWidth,
            windowHeight = windowSize.height,
            responsiveWidth = responsiveWindowSize.width,
            responsiveHeight = responsiveWindowSize.height,
            fontScale = LocalDensity.current.fontScale,
        )
        DetailsHeroLayout(model, actions, heroFocusGridState, geometry)
    }
}

@Composable
internal fun DetailsHeroLayout(
    model: DetailsHeroModel,
    actions: DetailsHeroActions,
    focusGridState: VisualFocusGridState,
    geometry: DetailsHeroLayoutGeometry,
) {
    // Keep the poster viewer and status picker alive when the controls move to the side.
    val latestModel by rememberUpdatedState(model)
    val latestActions by rememberUpdatedState(actions)
    val poster = remember(model.details.id, focusGridState) {
        movableContentOf<Dp> { width -> HeroPoster(latestModel, latestActions, focusGridState, width) }
    }
    val marks = remember(model.details.id, focusGridState) {
        movableContentOf<Dp> { width -> HeroMarks(latestModel, latestActions, focusGridState, width) }
    }
    val wide = geometry.expanded
    val compact = wide && geometry.compact
    val details = model.details
    Row(
        modifier = Modifier.fillMaxWidth().padding(geometry.horizontalPadding, geometry.verticalPadding),
        horizontalArrangement = Arrangement.spacedBy(geometry.gap),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (compact) 7.dp else 10.dp)) {
            DetailsHeroHeader(model, actions, focusGridState, geometry, poster)
            DetailsHeroActionPanel(model, actions, focusGridState)
            if (wide) HeroProgress(model) else marks(geometry.markMaxWidth)
            DetailsHeroFactRows(
                details = details,
                apiEpisodeCount = model.apiEpisodeCount,
                compact = compact,
                onGenreFilterSelected = { actions.onGenreFilterSelected(details.id, it) },
                onYearFilterSelected = { actions.onYearFilterSelected(details.id, it) },
                onStudioFilterSelected = { actions.onStudioFilterSelected(details.id, it) },
                onCreatorFilterSelected = { actions.onCreatorFilterSelected(details.id, it) },
                heroFocusGridState = focusGridState,
            )
        }
        if (wide) {
            Column(Modifier.width(geometry.posterWidth), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                poster(geometry.posterWidth)
                marks(geometry.markMaxWidth)
            }
        }
    }
}

@Composable
private fun DetailsHeroHeader(
    model: DetailsHeroModel,
    actions: DetailsHeroActions,
    focusGridState: VisualFocusGridState,
    geometry: DetailsHeroLayoutGeometry,
    poster: @Composable (Dp) -> Unit,
) {
    val wide = geometry.expanded
    val compact = wide && geometry.compact
    val details = model.details
    val fullWidthTitle = !wide && currentWindowSizeDp().width / LocalDensity.current.fontScale < 300.dp
    if (fullWidthTitle) HeroTitle(details.title, compact, isWide = false)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(geometry.gap)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (wide) 7.dp else 4.dp)) {
            DetailsHeroHeading(
                details = details,
                compact = compact,
                isWide = wide,
                showTitle = !fullWidthTitle,
                detailsExtras = model.detailsExtras,
                auth = model.auth,
                showHeroRating = model.showHeroRating,
                onSetAnimeRating = actions.onSetAnimeRating,
                onRegisterModalInputActionHandler = actions.onRegisterModalInputActionHandler,
                interactive = model.interactive,
                heroFocusGridState = focusGridState,
            )
            if (!wide) HeroProgress(model)
        }
        if (!wide) poster(geometry.posterWidth)
    }
}

@Composable
private fun HeroProgress(model: DetailsHeroModel) =
    DetailsHeroProgressSummary(model.episodeSummary, model.downloadedSummary, model.episodeAvailabilitySummary)

@Composable
private fun HeroPoster(
    model: DetailsHeroModel,
    actions: DetailsHeroActions,
    focusGridState: VisualFocusGridState,
    width: Dp,
) {
    var posterViewerOpen by remember(model.details.posterUrl) { mutableStateOf(false) }
    LaunchedEffect(model.interactive) {
        if (!model.interactive) posterViewerOpen = false
    }
    DetailsPoster(
        posterUrl = model.details.posterUrl,
        title = model.details.title,
        onClick = model.details.posterUrl
            .takeIf { it.isNotBlank() }
            ?.let { { posterViewerOpen = true } },
        modifier = Modifier
            .width(width)
            .visualFocusGridItem(
                state = focusGridState,
                index = DetailsHeroFocusIndex.Poster,
                horizontal = true,
                vertical = true,
                blockKey = DetailsFocusBlockKey.HeroPoster,
                blockEntryIndex = DetailsHeroFocusIndex.Poster,
                blockedDirections = setOf(VisualGridDirection.Right),
            ),
    )
    if (model.interactive && posterViewerOpen) {
        ScreenshotViewerDialog(
            screenshots = listOf(model.details.posterUrl),
            initialIndex = 0,
            onDismiss = { posterViewerOpen = false },
            onRegisterInputActionHandler = actions.onRegisterModalInputActionHandler,
        )
    }
}

@Composable
private fun HeroMarks(
    model: DetailsHeroModel,
    actions: DetailsHeroActions,
    focusGridState: VisualFocusGridState,
    markMaxWidth: Dp,
) {
    if (model.showMarkPanel) {
        AnimeMarkPanelModern(
            auth = model.auth,
            animeMark = model.animeMark,
            onOpenLogin = actions.onOpenLogin,
            onSelectListMark = actions.onSelectListMark,
            onToggleFavorite = actions.onToggleFavorite,
            onRetry = actions.onRetry,
            focusGridState = focusGridState,
            focusIndexOffset = DetailsHeroFocusIndex.MarkStart,
            focusBlockKey = DetailsFocusBlockKey.HeroMarks,
            maxWidth = markMaxWidth,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

internal data class DetailsHeroActions(
    val onOpenLogin: () -> Unit,
    val onGenreFilterSelected: (Long, FilterOption) -> Unit,
    val onYearFilterSelected: (Long, Int) -> Unit,
    val onStudioFilterSelected: (Long, FilterOption) -> Unit,
    val onCreatorFilterSelected: (Long, FilterOption) -> Unit,
    val onSelectListMark: (UserAnimeListMark) -> Unit,
    val onToggleFavorite: () -> Unit,
    val onRetry: () -> Unit,
    val onSetAnimeRating: (Int?) -> Unit,
    val onPlayVideo: (VideoVariant) -> Unit,
    val onPlayVideoAt: (VideoVariant, Long) -> Unit,
    val onResolveSampledDownloadQualities: suspend (
        Set<String>,
        List<VideoVariant>,
    ) -> Map<String, List<PreferredQuality>>,
    val onDownloadAllVideos: (DownloadPlan) -> Unit,
    val onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    val onResetWatchProgress: () -> Unit,
    val onJumpEpisodes: (() -> Unit)? = null,
)

internal const val DETAILS_HERO_FOCUS_GRAPH_SIZE = 80

internal object DetailsHeroFocusIndex {
    const val PrimaryAction = 0
    const val DownloadAction = 1
    const val ResetAction = 2
    const val RatingBadge = 3
    const val Poster = 4
    const val ShareAction = 5
    const val EpisodesAction = 6
    const val MarkStart = 24
    const val FactGenreStart = 32
    const val FactYear = 40
    const val FactStudioStart = 41
    const val FactCreatorStart = 47
}

internal data class DetailsHeroModel(
    val details: AnimeDetails,
    val interactive: Boolean,
    val activeFocusRequestNonce: Long,
    val watchVideo: VideoVariant?,
    val resumeTarget: HeroResumeTarget?,
    val downloadVideos: List<VideoVariant>,
    val downloadedSummary: String?,
    val episodeAvailabilitySummary: String? = null,
    val episodeSummary: String,
    val apiEpisodeCount: Int,
    val auth: AuthUiState,
    val animeMark: LoadState<UserAnimeMark?>,
    val detailsExtras: LoadState<AnimeDetailsExtras>,
    val showMarkPanel: Boolean,
    val showHeroRating: Boolean,
    val defaultDownloadQuality: PreferredQuality,
    val canDownload: Boolean,
    val hasWatchProgress: Boolean,
)

// DetailsHeroActionButtons
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailsHeroActionButtons(
    animeId: Long,
    policy: DetailsHeroActionPolicy,
    actions: DetailsHeroActions,
    dialogState: DetailsHeroActionDialogState,
    focus: DetailsHeroActionFocus,
) {
    val context = LocalContext.current
    val shareError = uiText(UiStringKey.CouldNotShareAnimeLink)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val secondaryCount = listOf(policy.showDownload, policy.showReset, actions.onJumpEpisodes != null, true).count { it }
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val compactActions = maxWidth < 56.dp * secondaryCount + 148.dp * scale
        FlowRow(
            modifier = if (maxWidth < 540.dp) Modifier.fillMaxWidth() else Modifier.widthIn(max = 56.dp * secondaryCount + 224.dp * scale),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            policy.primaryVideo?.let {
                DetailsHeroPrimaryAction(
                    policy,
                    actions,
                    focus,
                    if (compactActions) Modifier.widthIn(min = 48.dp, max = 88.dp).weight(1f) else Modifier.weight(1f),
                    compactActions,
                )
            }
            actions.onJumpEpisodes?.let { jump ->
                DialogActionIconButton(
                    icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                    label = uiText(UiStringKey.Episodes),
                    modifier = with(focus) { Modifier.actionModifier(DetailsHeroFocusIndex.EpisodesAction) },
                    onClick = jump,
                )
            }
            if (policy.showDownload) {
                DialogActionIconButton(
                    icon = Icons.Filled.Download,
                    label = uiText(UiStringKey.Download),
                    modifier = with(focus) { Modifier.actionModifier(DetailsHeroFocusIndex.DownloadAction) },
                    onClick = dialogState::openDownload,
                )
            }
            if (policy.showReset) {
                DialogActionIconButton(
                    icon = Icons.Filled.RestartAlt,
                    label = uiText(UiStringKey.ResetWatchProgress),
                    modifier = with(focus) { Modifier.actionModifier(DetailsHeroFocusIndex.ResetAction) },
                    onClick = dialogState::openReset,
                )
            }
            DialogActionIconButton(
                icon = Icons.Filled.Share,
                label = uiText(UiStringKey.ShareAnimeLink),
                modifier = with(focus) { Modifier.actionModifier(DetailsHeroFocusIndex.ShareAction) },
                onClick = {
                    try {
                        context.startActivity(animeShareIntent(animeId))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, shareError, Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
    }
}
@Composable
private fun DetailsHeroPrimaryAction(
    policy: DetailsHeroActionPolicy,
    actions: DetailsHeroActions,
    focus: DetailsHeroActionFocus,
    modifier: Modifier,
    iconOnly: Boolean = false,
) {
    val primaryVideo = policy.primaryVideo ?: return
    val resumeTarget = policy.resumeTarget
    ShelfActionSurface(
        modifier = with(focus) { modifier.actionModifier(DetailsHeroFocusIndex.PrimaryAction) }.heightIn(min = 48.dp),
        primary = true,
        enabled = true,
        loading = false,
        onClick = {
            if (resumeTarget != null) actions.onPlayVideoAt(resumeTarget.video, resumeTarget.positionMs)
            else actions.onPlayVideo(primaryVideo)
        },
    ) { _, _ ->
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val actionText = uiText(if (resumeTarget != null) UiStringKey.Continue else UiStringKey.Watch5af041)
            Icon(Icons.Default.PlayArrow, if (iconOnly) actionText else null)
            if (!iconOnly) Text(actionText, fontWeight = FontWeight.Bold)
        }
    }
}
// DetailsHeroActionDialogs
@Composable
internal fun DetailsHeroActionDialogs(
    model: DetailsHeroModel,
    policy: DetailsHeroActionPolicy,
    actions: DetailsHeroActions,
    state: DetailsHeroActionDialogState,
) {
    val selectedDownloadVideo = policy.selectedDownloadVideo
    if (model.interactive && state.downloadOpen && selectedDownloadVideo != null) {
        DownloadPlanDialog(
            animeId = model.details.id,
            animeTitle = model.details.title,
            videos = model.downloadVideos,
            selectedVideo = selectedDownloadVideo,
            selected = model.defaultDownloadQuality,
            onResolveSampledQualities = actions.onResolveSampledDownloadQualities,
            onConfirm = { plan ->
                state.downloadOpen = false
                actions.onDownloadAllVideos(plan)
            },
            onDismiss = { state.downloadOpen = false },
        )
    }
    if (model.interactive && state.resetOpen) {
        ResetWatchProgressDialog(
            onConfirm = {
                state.confirmReset()
                actions.onResetWatchProgress()
            },
            onDismiss = { state.resetOpen = false },
        )
    }
}

@Composable
private fun ResetWatchProgressDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    ShelfDialog(
        icon = Icons.Default.RestartAlt,
        maxPanelWidth = 420.dp,
        scrollBody = true,
        onDismissRequest = onDismiss,
        title = { Text(uiText(UiStringKey.ResetWatchProgress)) },
        text = { Text(uiText(UiStringKey.DeleteWatchProgressForAllEpisodesOfThisAnime)) },
        confirmButton = {
            DialogActionButton(
                text = uiText(UiStringKey.Reset),
                primary = true,
                onClick = onConfirm,
            )
        },
        dismissButton = {
            DialogActionButton(text = uiText(UiStringKey.Cancel), onClick = onDismiss)
        },
    )
}
// DetailsHeroActionDialogState
internal class DetailsHeroActionDialogState {
    var downloadOpen by mutableStateOf(false)
    var resetOpen by mutableStateOf(false)
    var resetFocusPending by mutableStateOf(false)
        private set

    fun confirmReset() {
        resetOpen = false
        resetFocusPending = true
    }

    fun completeResetFocus() {
        resetFocusPending = false
    }

    fun openDownload() {
        resetOpen = false
        downloadOpen = true
    }

    fun openReset() {
        downloadOpen = false
        resetOpen = true
    }

    fun closeAll() {
        downloadOpen = false
        resetOpen = false
        resetFocusPending = false
    }

    fun handleInput(action: InputAction): Boolean {
        if (action != InputAction.Back) return false
        return when {
            downloadOpen -> {
                downloadOpen = false
                true
            }
            resetOpen -> {
                resetOpen = false
                true
            }
            else -> false
        }
    }
}

@Composable
internal fun rememberDetailsHeroActionDialogState(
    interactive: Boolean,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
): DetailsHeroActionDialogState {
    val state = remember { DetailsHeroActionDialogState() }
    LaunchedEffect(interactive) {
        if (!interactive) state.closeAll()
    }
    val inputActionHandler by rememberUpdatedState { action: InputAction -> state.handleInput(action) }
    DisposableEffect(interactive, state.downloadOpen, state.resetOpen, onRegisterModalInputActionHandler) {
        if (interactive && (state.downloadOpen || state.resetOpen)) {
            onRegisterModalInputActionHandler { action -> inputActionHandler(action) }
        } else {
            onRegisterModalInputActionHandler(null)
        }
        onDispose { onRegisterModalInputActionHandler(null) }
    }
    return state
}
// DetailsHeroActionFocus
internal class DetailsHeroActionFocus(
    val primaryRequester: FocusRequester,
    private val gridState: VisualFocusGridState?,
    private val primaryFocusIndex: Int,
) {
    fun Modifier.actionModifier(index: Int): Modifier {
        val state = gridState ?: return if (index == primaryFocusIndex) {
            focusRequester(primaryRequester)
        } else {
            this
        }
        return visualFocusGridItem(
            state = state,
            index = index,
            horizontal = true,
            vertical = true,
            blockKey = DetailsFocusBlockKey.HeroActions,
            blockEntryIndex = index,
        )
    }
}

@Composable
internal fun rememberDetailsHeroActionFocus(
    policy: DetailsHeroActionPolicy,
    focusRequestNonce: Long,
    heroFocusGridState: VisualFocusGridState?,
): DetailsHeroActionFocus {
    val primaryVideoId = policy.primaryVideo?.id ?: -1L
    val resumeVideoId = policy.resumeTarget?.video?.id ?: -1L
    val internalRequester = remember { FocusRequester() }
    val primaryRequester = heroFocusGridState?.requester(policy.primaryFocusIndex) ?: internalRequester
    val inputModeManager = LocalInputModeManager.current

    UiControlEffect(
        focusRequestNonce,
        primaryVideoId,
        resumeVideoId,
        policy.showReset,
        inputModeManager.inputMode,
        operation = UiControlOperation.RestoreFocus,
        enabled = focusRequestNonce > 0L && inputModeManager.inputMode != InputMode.Touch,
    ) {
        repeat(4) {
            withFrameNanos { }
            val focused = heroFocusGridState?.requestFocusAt(policy.primaryFocusIndex)
                ?: primaryRequester.requestFocusSafely()
            if (focused) return@UiControlEffect
        }
    }
    return DetailsHeroActionFocus(primaryRequester, heroFocusGridState, policy.primaryFocusIndex)
}
// DetailsHeroActions
@Composable
internal fun DetailsHeroActionPanel(
    model: DetailsHeroModel,
    actions: DetailsHeroActions,
    heroFocusGridState: VisualFocusGridState? = null,
) {
    val policy = resolveDetailsHeroActionPolicy(
        watchVideo = model.watchVideo,
        resumeTarget = model.resumeTarget,
        downloadAvailable = model.canDownload && model.downloadVideos.isNotEmpty(),
        hasWatchProgress = model.hasWatchProgress,
    )
    val dialogState = rememberDetailsHeroActionDialogState(
        interactive = model.interactive,
        onRegisterModalInputActionHandler = actions.onRegisterModalInputActionHandler,
    )
    val focus = rememberDetailsHeroActionFocus(
        policy = policy,
        focusRequestNonce = model.activeFocusRequestNonce,
        heroFocusGridState = heroFocusGridState,
    )
    DetailsHeroResetFocusEffect(
        state = dialogState,
        showReset = policy.showReset,
        interactive = model.interactive,
        primaryFocusIndex = policy.primaryFocusIndex,
        primaryRequester = focus.primaryRequester,
        heroFocusGridState = heroFocusGridState,
    )
    DetailsHeroActionButtons(model.details.id, policy, actions, dialogState, focus)
    DetailsHeroActionDialogs(model, policy, actions, dialogState)
}

@Composable
private fun DetailsHeroResetFocusEffect(
    state: DetailsHeroActionDialogState,
    showReset: Boolean,
    interactive: Boolean,
    primaryFocusIndex: Int,
    primaryRequester: FocusRequester?,
    heroFocusGridState: VisualFocusGridState?,
) {
    val inputMode = LocalInputModeManager.current
    // Wait for the reset action to actually disappear: progress updates can arrive
    // after the dialog closes. Cancellation deliberately leaves focus on Reset.
    UiControlEffect(
        state.resetFocusPending, showReset, interactive, inputMode.inputMode,
        enabled = state.resetFocusPending && !showReset && interactive,
    ) {
        if (inputMode.inputMode == InputMode.Touch) {
            state.completeResetFocus()
            return@UiControlEffect
        }
        repeat(8) {
            withFrameNanos { }
            val focused = heroFocusGridState?.let { grid ->
                grid.requestFocusAt(primaryFocusIndex) || grid.requestFirstAvailableFocus()
            } ?: primaryRequester?.requestFocusSafely() ?: false
            if (focused) {
                state.completeResetFocus()
                return@UiControlEffect
            }
        }
    }
}

internal data class DetailsHeroActionPolicy(
    val primaryVideo: VideoVariant?,
    val resumeTarget: HeroResumeTarget?,
    val selectedDownloadVideo: VideoVariant?,
    val showDownload: Boolean,
    val showReset: Boolean,
) {
    val primaryFocusIndex: Int
        get() = when {
            primaryVideo != null -> DetailsHeroFocusIndex.PrimaryAction
            showReset -> DetailsHeroFocusIndex.ResetAction
            else -> DetailsHeroFocusIndex.ShareAction
        }
}

internal fun resolveDetailsHeroActionPolicy(
    watchVideo: VideoVariant?,
    resumeTarget: HeroResumeTarget?,
    downloadAvailable: Boolean,
    hasWatchProgress: Boolean,
): DetailsHeroActionPolicy = DetailsHeroActionPolicy(
    primaryVideo = watchVideo,
    resumeTarget = resumeTarget,
    selectedDownloadVideo = resumeTarget?.video ?: watchVideo,
    showDownload = watchVideo != null && downloadAvailable,
    showReset = hasWatchProgress,
)

// DetailsHeroExternalRatings
internal data class ExternalRatingDisplay(
    val iconResId: Int,
    val iconSize: Dp,
    val title: String,
    val value: String,
)

internal fun detailsHeroExternalRatingDisplays(ratingDetails: RatingDetails): List<ExternalRatingDisplay> {
    return buildList {
        ratingDetails.worldArt?.let {
            add(ExternalRatingDisplay(R.drawable.ic_rating_world_art, 26.dp, "World Art", formatRating(it)))
        }
        ratingDetails.kinopoisk?.let {
            add(ExternalRatingDisplay(R.drawable.ic_rating_kinopoisk, 18.dp, "Kinopoisk", formatRating(it)))
        }
        ratingDetails.shikimori?.let {
            add(ExternalRatingDisplay(R.drawable.ic_rating_shikimori, 18.dp, "Shikimori", formatRating(it)))
        }
        ratingDetails.myAnimeList?.let {
            add(ExternalRatingDisplay(R.drawable.ic_rating_mal, 33.dp, "MyAnimeList", formatRating(it)))
        }
        ratingDetails.aniDub?.let {
            add(ExternalRatingDisplay(R.drawable.ic_rating_anilibria, 20.dp, "Anilibria", formatRating(it)))
        }
    }
}
@Composable
internal fun HeroExternalRatingBadges(ratingDetails: RatingDetails) {
    detailsHeroExternalRatingDisplays(ratingDetails).forEach { entry ->
        HeroExternalRatingItem(entry = entry)
    }
}

@Composable
private fun HeroExternalRatingItem(entry: ExternalRatingDisplay) {
    val textStyle = MaterialTheme.typography.labelLarge.withoutFontPadding()
    Row(
        modifier = Modifier.heightIn(min = 26.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            painter = painterResource(id = entry.iconResId),
            contentDescription = entry.title,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(entry.iconSize * 0.85f),
        )
        Text(
            text = entry.value,
            style = textStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Black,
            maxLines = 1,
        )
    }
}

internal fun RatingDetails.hasExternalRatings(): Boolean {
    return detailsHeroExternalRatingDisplays(this).isNotEmpty()
}
// DetailsHeroFacts
internal data class DetailsHeroFact(
    val label: UiStringKey,
    val value: String,
)

private data class DetailsHeroFactContent(
    val details: AnimeDetails,
    val year: Int?,
    val studios: List<FilterOption>,
    val creators: List<FilterOption>,
    val facts: List<DetailsHeroFact>,
) {
    val isEmpty: Boolean
        get() = details.genreTags.isEmpty() &&
            year == null && studios.isEmpty() && creators.isEmpty() && facts.isEmpty()
}

internal data class DetailsHeroFactLimits(
    val genres: Int,
    val linkedOptions: Int,
    val plainFacts: Int,
)

internal fun detailsHeroFactLimits(compact: Boolean): DetailsHeroFactLimits =
    if (compact) {
        DetailsHeroFactLimits(genres = 4, linkedOptions = 3, plainFacts = 5)
    } else {
        DetailsHeroFactLimits(genres = 8, linkedOptions = 6, plainFacts = 8)
    }

@Composable
internal fun DetailsHeroFactRows(
    details: AnimeDetails,
    apiEpisodeCount: Int,
    compact: Boolean,
    onGenreFilterSelected: (FilterOption) -> Unit,
    onYearFilterSelected: (Int) -> Unit,
    onStudioFilterSelected: (FilterOption) -> Unit,
    onCreatorFilterSelected: (FilterOption) -> Unit,
    heroFocusGridState: VisualFocusGridState? = null,
) {
    val content = details.heroFactContent(apiEpisodeCount, compact)
    if (content.isEmpty) return
    AdaptiveTitleFacts(content, heroFocusGridState, onGenreFilterSelected, onYearFilterSelected, onStudioFilterSelected, onCreatorFilterSelected)
}

@Composable
private fun AdaptiveTitleFacts(
    content: DetailsHeroFactContent,
    focus: VisualFocusGridState?,
    genreSelected: (FilterOption) -> Unit,
    yearSelected: (Int) -> Unit,
    studioSelected: (FilterOption) -> Unit,
    creatorSelected: (FilterOption) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyMedium
    val details = content.details
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            content.year?.let { year ->
                val label = uiText(UiStringKey.Year92264e)
                Text(
                    year.toString(), color = colors.primary, fontWeight = FontWeight.Bold, style = style,
                    modifier = Modifier.factTarget(focus, DetailsHeroFocusIndex.FactYear)
                        .semantics { contentDescription = "$label $year" }
                        .dpadClickable(RoundedCornerShape(6.dp)) { yearSelected(year) }
                        .padding(vertical = 5.dp),
                )
            }
            content.facts.forEach { fact ->
                val label = uiText(fact.label)
                Row(
                    Modifier.semantics(mergeDescendants = true) { contentDescription = "$label ${fact.value}" },
                    horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    val icon = when (fact.label) {
                        UiStringKey.EpisodeCount -> Icons.Default.VideoLibrary
                        UiStringKey.Duration -> Icons.Default.Schedule
                        else -> null
                    }
                    if (icon != null) Icon(icon, null, Modifier.size(16.dp), colors.onSurfaceVariant)
                    Text(fact.value, color = colors.onSurfaceVariant, style = style)
                }
            }
        }
        if (details.genreTags.isNotEmpty()) FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            details.genreTags.take(detailsHeroFactLimits(false).genres).forEachIndexed { index, genre ->
                val shape = RoundedCornerShape(10.dp)
                Text(
                    genre.title, color = colors.onSurface, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.factTarget(focus, DetailsHeroFocusIndex.FactGenreStart + index)
                        .background(colors.surface, shape).dpadClickable(shape) { genreSelected(genre) }
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            AdaptiveCredits(uiText(UiStringKey.Studio), content.studios, focus, DetailsHeroFocusIndex.FactStudioStart, studioSelected)
            AdaptiveCredits(uiText(UiStringKey.Director), content.creators, focus, DetailsHeroFocusIndex.FactCreatorStart, creatorSelected)
        }
    }
}

private fun Modifier.factTarget(focus: VisualFocusGridState?, index: Int): Modifier =
    if (focus == null) this else heroFactFocusItem(focus, index, DetailsFocusBlockKey.HeroFacts)

@Composable
private fun AdaptiveCredits(
    label: String, options: List<FilterOption>, focus: VisualFocusGridState?, start: Int, onSelected: (FilterOption) -> Unit,
) {
    if (options.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        options.forEachIndexed { index, option ->
            Text(
                option.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.factTarget(focus, start + index)
                    .dpadClickable(RoundedCornerShape(6.dp)) { onSelected(option) }.padding(vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun AnimeDetails.heroFactContent(apiEpisodeCount: Int, compact: Boolean): DetailsHeroFactContent {
    val limits = detailsHeroFactLimits(compact)
    return DetailsHeroFactContent(
        details = this,
        year = year?.takeIf { it > 0 },
        studios = studios.take(limits.linkedOptions),
        creators = creators.take(limits.linkedOptions),
        facts = heroFacts(apiEpisodeCount).take(limits.plainFacts),
    )
}

@Composable
private fun AnimeDetails.heroFacts(apiEpisodeCount: Int): List<DetailsHeroFact> {
    val duration = when {
        durationSeconds >= 3600 -> uiText(
            if (apiEpisodeCount > 1) R.string.ux_total_duration else R.string.ux_hours_minutes,
            durationSeconds / 3600, durationSeconds / 60 % 60,
        )
        else -> formatDuration(durationSeconds)
    }
    return buildList {
        add(DetailsHeroFact(UiStringKey.Type, type))
        add(DetailsHeroFact(UiStringKey.AgeRating, minAge))
        add(DetailsHeroFact(UiStringKey.Status, status))
        if (apiEpisodeCount > 1) add(DetailsHeroFact(UiStringKey.EpisodeCount, apiEpisodeCount.toString()))
        if (durationSeconds > 0 && duration != null) add(DetailsHeroFact(UiStringKey.Duration, duration))
    }.filter { it.value.isPresentFactValue() }
}
// DetailsHeroHeading
@Composable
internal fun DetailsHeroHeading(
    details: AnimeDetails,
    compact: Boolean,
    isWide: Boolean,
    detailsExtras: LoadState<AnimeDetailsExtras>,
    auth: AuthUiState,
    showHeroRating: Boolean,
    onSetAnimeRating: (Int?) -> Unit,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    interactive: Boolean,
    heroFocusGridState: VisualFocusGridState?,
    showTitle: Boolean = true,
) {
    val compactHeading = compact || !isWide
    if (showTitle) HeroTitle(details.title, compact, isWide)
    DetailsHeroAlternateTitles(details = details, compact = compactHeading)
    DetailsHeroRatingAndStats(
        details = details,
        detailsExtras = detailsExtras,
        auth = auth,
        showHeroRating = showHeroRating,
        onSetAnimeRating = onSetAnimeRating,
        onRegisterModalInputActionHandler = onRegisterModalInputActionHandler,
        interactive = interactive,
        heroFocusGridState = heroFocusGridState,
        compact = compactHeading,
    )
}

@Composable
private fun HeroTitle(title: String, compact: Boolean, isWide: Boolean) {
    Text(
        text = title,
        style = when {
            !isWide -> MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 26.sp)
            compact -> MaterialTheme.typography.headlineSmall
            else -> MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 36.sp)
        },
        fontWeight = FontWeight.Black,
    )
}

// DetailsHeroLayoutGeometry
internal data class DetailsHeroLayoutGeometry(
    val expanded: Boolean,
    val compact: Boolean,
    val horizontalPadding: Dp,
    val verticalPadding: Dp,
    val gap: Dp,
    val posterWidth: Dp,
    val markMaxWidth: Dp,
)

internal fun resolveDetailsHeroLayoutGeometry(
    maxWidth: Dp,
    windowHeight: Dp,
    responsiveWidth: Dp = maxWidth,
    responsiveHeight: Dp = windowHeight,
    fontScale: Float = 1f,
): DetailsHeroLayoutGeometry {
    val expanded = minOf(maxWidth, responsiveWidth) >= 600.dp && maxWidth >= 600.dp * fontScale.coerceIn(1f, 1.4f)
    val compact = !expanded || responsiveHeight < 460.dp
    val horizontalPadding = if (maxWidth < 340.dp) 12.dp else 16.dp
    val posterWidth = if (expanded) {
        minOf(maxWidth * 0.27f, windowHeight * 0.38f, 216.dp).coerceAtLeast(168.dp)
    } else {
        minOf(maxWidth * 0.26f, windowHeight * 0.30f, 132.dp)
    }
    return DetailsHeroLayoutGeometry(
        expanded = expanded,
        compact = compact,
        horizontalPadding = horizontalPadding,
        verticalPadding = if (responsiveHeight < 460.dp) 12.dp else 16.dp,
        gap = if (compact) 14.dp else 20.dp,
        posterWidth = posterWidth,
        markMaxWidth = if (expanded) posterWidth else (maxWidth - horizontalPadding * 2).coerceAtLeast(0.dp),
    )
}

private fun Modifier.heroFactFocusItem(
    state: VisualFocusGridState,
    index: Int,
    blockKey: Any?,
): Modifier = visualFocusGridItem(
    state = state,
    index = index,
    horizontal = true,
    vertical = true,
    blockKey = blockKey,
    blockEntryIndex = index,
)

// DetailsHeroProgressSummary
@Composable
internal fun DetailsHeroProgressSummary(
    episodeSummary: String,
    downloadedSummary: String?,
    episodeAvailabilitySummary: String? = null,
) {
    if (episodeAvailabilitySummary == null && episodeSummary.isBlank() && downloadedSummary == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (episodeSummary.isNotBlank()) {
            Text(
                text = episodeSummary,
                style = MaterialTheme.typography.labelLarge,
                color = YummyColors.watched,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        episodeAvailabilitySummary?.let { summary ->
            Text(
                text = summary,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        downloadedSummary?.let { summary ->
            Text(
                text = summary,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
// DetailsHeroRatingBadge
@Composable
internal fun HeroRatingBadge(
    rating: Double,
    userRating: Int? = null,
    enabled: Boolean,
    onClick: () -> Unit,
    heroFocusGridState: VisualFocusGridState?,
) {
    val shape = RoundedCornerShape(8.dp)
    val ratingColor = ratingColorForSiteScale(rating)
    val textStyle = MaterialTheme.typography.titleLarge.withoutFontPadding()
    val focusModifier = if (enabled && heroFocusGridState != null) {
        Modifier.visualFocusGridItem(
            state = heroFocusGridState,
            index = DetailsHeroFocusIndex.RatingBadge,
            horizontal = true,
            vertical = true,
            blockKey = DetailsFocusBlockKey.HeroStats,
            blockEntryIndex = DetailsHeroFocusIndex.RatingBadge,
        )
    } else {
        Modifier
    }
    Surface(
        modifier = Modifier
            .then(focusModifier)
            .semantics { contentDescription = ratingAccessibilityDescription(formatRating(rating), userRating) }
            .then(if (enabled) Modifier.dpadClickable(shape, onClick) else Modifier),
        shape = shape,
        color = Color.Transparent,
        contentColor = ratingColor,
    ) {
        Row(
            modifier = Modifier.heightIn(min = 26.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                if (userRating != null) Icons.Default.Star else Icons.Outlined.StarOutline,
                contentDescription = null,
                modifier = Modifier.size(25.dp),
                tint = ratingColor,
            )
            Text(
                text = formatRating(rating),
                style = textStyle,
                fontWeight = FontWeight.Black,
            )
        }
    }
}
internal fun ratingColorForSiteScale(rating: Double): Color = when {
    rating < 5.0 -> Color(0xFFFF6666)
    rating < 7.0 -> Color(0xFFF2B800)
    else -> Color(0xFF3CCE7B)
}
// DetailsHeroRatingDialog
@Composable
internal fun DetailsHeroRatingDialogInputEffect(
    open: Boolean,
    onDismiss: () -> Unit,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
) {
    val ratingDialogInputHandler by rememberUpdatedState { action: InputAction ->
        if (action == InputAction.Back && open) {
            onDismiss()
            true
        } else {
            false
        }
    }
    DisposableEffect(open, onRegisterModalInputActionHandler) {
        if (open) {
            onRegisterModalInputActionHandler { action -> ratingDialogInputHandler(action) }
        } else {
            onRegisterModalInputActionHandler(null)
        }
        onDispose { onRegisterModalInputActionHandler(null) }
    }
}

@Composable
internal fun DetailsHeroRatingDialog(
    open: Boolean,
    detailsId: Long,
    ratingSummary: AnimeRatingSummary?,
    onDismiss: () -> Unit,
    onSelected: (Int?) -> Unit,
) {
    if (!open || ratingSummary == null) return
    ShelfDialog(
        icon = Icons.Default.Star,
        maxPanelWidth = 580.dp,
        scrollBody = true,
        onDismissRequest = onDismiss,
        title = { Text(uiText(UiStringKey.RateAnime)) },
        text = {
            val dialogFocusGridState = rememberVisualFocusGridState(size = 10, key = detailsId to ratingSummary.userRating)
            val input = LocalInputModeManager.current
            UiControlEffect(
                dialogFocusGridState, operation = UiControlOperation.RestoreFocus,
                enabled = input.inputMode != InputMode.Touch,
            ) {
                withFrameNanos { }
                val focusIndex = (ratingSummary.userRating ?: 1).coerceIn(1, 10) - 1
                dialogFocusGridState.requester(focusIndex)?.requestFocusSafely()
            }
            RatingScale(
                selected = ratingSummary.userRating,
                onSelected = onSelected,
                focusGridState = dialogFocusGridState,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { DialogActionButton(text = uiText(UiStringKey.Close), onClick = onDismiss) },
    )
}
// DetailsHeroRatings
@Composable
internal fun DetailsHeroAlternateTitles(
    details: AnimeDetails,
    compact: Boolean,
) {
    val alternateTitle = details.otherTitles
        .filter { it.isPresentFactValue() && !it.equals(details.title, ignoreCase = true) }
        .take(if (compact) 2 else 3)
        .joinToString("  ·  ")
    if (alternateTitle.isBlank()) return
    Text(
        text = alternateTitle,
        style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun DetailsHeroRatingAndStats(
    details: AnimeDetails,
    detailsExtras: LoadState<AnimeDetailsExtras>,
    auth: AuthUiState,
    showHeroRating: Boolean,
    onSetAnimeRating: (Int?) -> Unit,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    interactive: Boolean,
    compact: Boolean,
    heroFocusGridState: VisualFocusGridState? = null,
) {
    var ratingDialogOpen by remember(details.id) { mutableStateOf(false) }
    LaunchedEffect(interactive) {
        if (!interactive) ratingDialogOpen = false
    }
    val payloadSummary = (detailsExtras as? LoadState.Ready)?.data?.rating
    val userRating = animeCardUserRating(
        details.id,
        if (payloadSummary != null) payloadSummary.userRating else details.userRating,
        LocalAnimeCardRatings.current,
    )
    val ratingSummary = payloadSummary?.let { if (it.userRating == userRating) it else it.copy(userRating = userRating) }
    val canRate = showHeroRating && auth.profile != null && ratingSummary != null
    DetailsHeroRatingDialogInputEffect(
        open = interactive && ratingDialogOpen,
        onDismiss = { ratingDialogOpen = false },
        onRegisterModalInputActionHandler = onRegisterModalInputActionHandler,
    )
    DetailsHeroMetrics(
        details = details,
        userRating = userRating,
        canRate = canRate,
        compact = compact,
        heroFocusGridState = heroFocusGridState,
        onOpenRatingDialog = { ratingDialogOpen = true },
    )
    DetailsHeroRatingDialog(
        open = interactive && ratingDialogOpen,
        detailsId = details.id,
        ratingSummary = ratingSummary,
        onDismiss = { ratingDialogOpen = false },
        onSelected = { rating ->
            ratingDialogOpen = false
            onSetAnimeRating(rating)
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailsHeroMetrics(
    details: AnimeDetails,
    userRating: Int?,
    canRate: Boolean,
    compact: Boolean,
    heroFocusGridState: VisualFocusGridState?,
    onOpenRatingDialog: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        details.rating?.let { rating ->
            HeroRatingBadge(
                rating = rating,
                userRating = userRating,
                enabled = canRate,
                heroFocusGridState = heroFocusGridState,
                onClick = onOpenRatingDialog,
            )
        }
        HeroMetricItem(
            icon = Icons.Default.Visibility,
            text = localizedViews(details.views),
        )
        details.listsCount.takeIf { it > 0L }?.let { count ->
            HeroMetricItem(
                icon = Icons.AutoMirrored.Filled.FormatListBulleted,
                text = localizedViews(count),
            )
        }
        HeroExternalRatingBadges(ratingDetails = details.ratingDetails)
    }
}

@Composable
private fun HeroMetricItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
) {
    val textStyle = MaterialTheme.typography.labelLarge.withoutFontPadding()
    Row(
        modifier = Modifier.heightIn(min = 26.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(19.dp),
        )
        Text(
            text = text,
            style = textStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Black,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun androidx.compose.ui.text.TextStyle.withoutFontPadding(): androidx.compose.ui.text.TextStyle =
    copy(platformStyle = PlatformTextStyle(includeFontPadding = false))

// DetailsRatingScale
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RatingScale(
    selected: Int?,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    leftExitRequester: FocusRequester? = null,
    focusGridState: VisualFocusGridState? = null,
    focusIndexOffset: Int = 0,
) {
    val shape = RoundedCornerShape(8.dp)
    var focusedRating by remember { mutableStateOf<Int?>(null) }
    val internalFocusGridState = rememberVisualFocusGridState(size = 10)
    val effectiveFocusGridState = focusGridState ?: internalFocusGridState
    val effectiveFocusIndexOffset = if (focusGridState == null) 0 else focusIndexOffset
    Surface(
        modifier = modifier
            .fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.70f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.58f)),
        shape = shape,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val split = maxWidth < 490.dp
            Column {
                for (values in if (split) listOf(1..5, 6..10) else listOf(1..10)) {
                    Row(Modifier.fillMaxWidth().height(48.dp)) {
                        RatingScaleItems(
                            values = values,
                            selected = selected,
                            focusedRating = focusedRating,
                            focusGridState = effectiveFocusGridState,
                            focusIndexOffset = effectiveFocusIndexOffset,
                            verticalFocusEnabled = split || focusGridState != null,
                            leftExitRequester = leftExitRequester,
                            onFocusChanged = { value, focused ->
                                focusedRating = when {
                                    focused -> value
                                    focusedRating == value -> null
                                    else -> focusedRating
                                }
                            },
                            onSelected = onSelected,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.RatingScaleItems(
    values: IntRange,
    selected: Int?,
    focusedRating: Int?,
    focusGridState: VisualFocusGridState,
    focusIndexOffset: Int,
    verticalFocusEnabled: Boolean,
    leftExitRequester: FocusRequester?,
    onFocusChanged: (Int, Boolean) -> Unit,
    onSelected: (Int) -> Unit,
) {
    val filledRating = focusedRating ?: selected
    val fillAlpha = if (focusedRating != null) 0.24f else 0.16f
    values.forEach { value ->
        RatingScaleItem(
            value = value,
            active = filledRating != null && value <= filledRating,
            fillAlpha = fillAlpha,
            focusGridState = focusGridState,
            focusIndex = focusIndexOffset + value - 1,
            verticalFocusEnabled = verticalFocusEnabled,
            leftExitRequester = leftExitRequester,
            onFocusChanged = onFocusChanged,
            onSelected = onSelected,
        )
        if (value < values.last) RatingScaleDivider()
    }
}

@Composable
private fun RowScope.RatingScaleItem(
    value: Int,
    active: Boolean,
    fillAlpha: Float,
    focusGridState: VisualFocusGridState,
    focusIndex: Int,
    verticalFocusEnabled: Boolean,
    leftExitRequester: FocusRequester?,
    onFocusChanged: (Int, Boolean) -> Unit,
    onSelected: (Int) -> Unit,
) {
    val siteScaleColor = ratingScaleColorForValue(value)
    val itemShape = ratingScaleItemShape(value)
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .visualFocusGridItem(
                state = focusGridState,
                index = focusIndex,
                vertical = verticalFocusEnabled,
                leftExit = leftExitRequester,
            )
            .background(
                color = if (active) siteScaleColor.copy(alpha = fillAlpha) else Color.Transparent,
                shape = itemShape,
            )
            .onFocusChanged { onFocusChanged(value, it.isFocused) }
            .dpadClickable(itemShape) { onSelected(value) },
        contentAlignment = Alignment.Center,
    ) {
        val label = "${uiText(UiStringKey.Rating)} $value"
        Text(
            text = value.toString(),
            modifier = Modifier.semantics { contentDescription = label },
            color = if (active) siteScaleColor else MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
private fun RatingScaleDivider() {
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .width(1.dp)
            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.34f)),
    )
}

private fun ratingScaleItemShape(value: Int) = when (value) {
    1 -> RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)
    10 -> RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp)
    else -> RoundedCornerShape(0.dp)
}

internal fun ratingScaleColorForValue(value: Int): Color {
    return ratingColorForSiteScale(value.coerceIn(1, 10).toDouble())
}
