package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import me.yummydroid.app.AnimeDetailsExtras
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummySizes

// DetailsHeroRuntime
@Composable
internal fun DetailsHeroModern(
    model: DetailsHeroModel,
    actions: DetailsHeroActions,
    modifier: Modifier = Modifier,
    focusGridState: VisualFocusGridState? = null,
) {
    val heroFocusGridState = focusGridState ?: rememberVisualFocusGridState(
        size = DetailsFactFocus(model.details).heroSize,
        key = model.details.id,
    )
    DetailsHeroSiteLayout(
        model = model,
        actions = actions,
        heroFocusGridState = heroFocusGridState,
        modifier = modifier.fillMaxWidth(),
    )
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
    val artwork = rememberDetailsBackdrop(model.details, model.showBackdrop)
    BoxWithConstraints(modifier = modifier) {
        val offset = ((windowSize.width - maxWidth) / 2).coerceAtLeast(0.dp)
        val cutout = currentTopCutout()?.let { it.copy(left = it.left - offset, right = it.right - offset) }
        val leftCutout = windowCutouts().firstOrNull { it.left <= 16.dp && it.right < windowSize.width / 2 && it.top > 0.dp }
        val geometry = resolveDetailsHeroLayoutGeometry(
            maxWidth = maxWidth,
            windowHeight = windowSize.height,
            responsiveWidth = responsiveWindowSize.width,
            responsiveHeight = responsiveWindowSize.height,
            fontScale = LocalDensity.current.fontScale,
            cutout = cutout,
            leftCutout = leftCutout?.let { it.copy(left = it.left - offset, right = it.right - offset) },
            rightCutout = currentRightCutout()?.let { it.copy(left = it.left - offset, right = it.right - offset) },
            hasArtwork = artwork != null,
            television = isTelevisionWindow(),
        )
        if (geometry.mobilePortrait) {
            if (artwork != null) MobileDetailsArtwork(artwork, geometry, Modifier.matchParentSize())
        } else {
            DetailsBackdrop(artwork, geometry)
        }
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
    val details = model.details
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    ClientTitleHeader(
        details = details,
        online = model.online,
        whileStarted = { block ->
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { block() }
        },
        apiEpisodeCount = model.apiEpisodeCount,
        geometry = geometry,
        interactive = model.interactive,
        filters = titleCatalogFilters(focusModifier = { Modifier.factTarget(focusGridState, it) }) {
            actions.onTitleCatalog(details.id, it)
        },
        episodeSummary = model.episodeSummary,
        downloadedSummary = model.downloadedSummary,
        episodeAvailabilitySummary = model.episodeAvailabilitySummary,
        rating = {
            DetailsHeroRating(
                details = details,
                detailsExtras = model.detailsExtras,
                auth = model.auth,
                showHeroRating = model.showHeroRating,
                onSetAnimeRating = actions.onSetAnimeRating,
                onRegisterModalInputActionHandler = actions.onRegisterModalInputActionHandler,
                interactive = model.interactive,
                heroFocusGridState = focusGridState,
            )
        },
        externalRating = { HeroExternalRatingItem(it) },
        posterModifier = { playbackBeside -> Modifier.heroPosterFocus(focusGridState, playbackBeside) },
        posterViewer = { url, dismiss ->
            ScreenshotViewerDialog(
                screenshots = listOf(url),
                initialIndex = 0,
                onDismiss = dismiss,
                description = details.title,
                onRegisterInputActionHandler = actions.onRegisterModalInputActionHandler,
            )
        },
        actions = { fullWidth -> DetailsHeroActionPanel(model, actions, focusGridState, fullWidth) },
        headingModifier = {
            Modifier.factTarget(focusGridState, DetailsHeroFocusIndex.Titles).heightIn(min = YummySizes.actionSize)
        },
    )
}

private fun Modifier.heroPosterFocus(focusGridState: VisualFocusGridState, playbackBeside: Boolean): Modifier =
    navigationKeyPolicy { event ->
        // The tall poster overlaps the year, the score and the action row.
        playbackBeside && event.type == KeyEventType.KeyDown &&
            event.key.toVisualGridDirectionOrNull() == VisualGridDirection.Left &&
            focusGridState.requestFocusAt(DetailsHeroFocusIndex.PrimaryAction)
    }.visualFocusGridItem(
        state = focusGridState,
        index = DetailsHeroFocusIndex.Poster,
        horizontal = true,
        vertical = true,
        blockKey = DetailsFocusBlockKey.HeroPoster,
        blockEntryIndex = DetailsHeroFocusIndex.Poster,
        blockedDirections = setOf(if (playbackBeside) VisualGridDirection.Right else VisualGridDirection.Left),
    )

internal data class DetailsHeroActions(
    val onOpenLogin: () -> Unit,
    val onTitleCatalog: (Long, BrowseFilters) -> Unit,
    val onSelectListMark: (UserAnimeListMark?) -> Unit,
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
    val onOpenMaterials: (() -> Unit)? = null,
    val onOpenSubscriptions: (() -> Unit)? = null,
)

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
    val online: Boolean = true,
    val showBackdrop: Boolean = true,
)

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
    fillPrimary: Boolean = false,
) {
    val policy = resolveDetailsHeroActionPolicy(
        watchVideo = model.watchVideo,
        resumeTarget = model.resumeTarget,
        downloadAvailable = model.canDownload && model.downloadVideos.isNotEmpty(),
        downloadVideo = model.downloadVideos.firstOrNull(),
        hasWatchProgress = model.hasWatchProgress,
    )
    var resetFocusPending by remember(model.details.id, model.auth.profile?.id, model.interactive) {
        mutableStateOf(false)
    }
    val focus = rememberDetailsHeroActionFocus(
        policy = policy,
        focusRequestNonce = model.activeFocusRequestNonce,
        heroFocusGridState = heroFocusGridState,
    )
    DetailsHeroResetFocusEffect(
        pending = resetFocusPending,
        onComplete = { resetFocusPending = false },
        showReset = policy.showReset,
        interactive = model.interactive,
        primaryFocusIndex = policy.primaryFocusIndex,
        primaryRequester = focus.primaryRequester,
        heroFocusGridState = heroFocusGridState,
    )
    AndroidTitleActions(
        model, policy, actions, focus, fullWidth = fillPrimary,
        onReset = {
            resetFocusPending = true
            actions.onResetWatchProgress()
        },
    )
}

@Composable
private fun DetailsHeroResetFocusEffect(
    pending: Boolean,
    onComplete: () -> Unit,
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
        pending, showReset, interactive, inputMode.inputMode,
        enabled = pending && !showReset && interactive,
    ) {
        if (inputMode.inputMode == InputMode.Touch) {
            onComplete()
            return@UiControlEffect
        }
        repeat(8) {
            withFrameNanos { }
            val focused = heroFocusGridState?.let { grid ->
                grid.requestFocusAt(primaryFocusIndex) || grid.requestFirstAvailableFocus()
            } ?: primaryRequester?.requestFocusSafely() ?: false
            if (focused) {
                onComplete()
                return@UiControlEffect
            }
        }
    }
}

@Composable
private fun HeroExternalRatingItem(entry: ExternalRatingDisplay) {
    val icon = when (entry.provider) {
        RatingProvider.WorldArt -> R.drawable.ic_rating_world_art
        RatingProvider.Kinopoisk -> R.drawable.ic_rating_kinopoisk
        RatingProvider.Shikimori -> R.drawable.ic_rating_shikimori
        RatingProvider.MyAnimeList -> R.drawable.ic_rating_mal
        RatingProvider.Anilibria -> R.drawable.ic_rating_anilibria
    }
    val textStyle = MaterialTheme.typography.labelLarge.withoutFontPadding()
    Row(
        modifier = Modifier.heightIn(min = 26.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            painter = painterResource(id = icon),
            contentDescription = entry.title,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(entry.provider.size * 0.85f),
        )
        Text(
            text = entry.value,
            style = textStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

private fun Modifier.factTarget(focus: VisualFocusGridState?, index: Int): Modifier =
    if (focus == null) this else heroFactFocusItem(focus, index, DetailsFocusBlockKey.HeroFacts)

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

@Composable
internal fun HeroRatingBadge(
    rating: Double,
    userRating: Int? = null,
    enabled: Boolean,
    onClick: () -> Unit,
    heroFocusGridState: VisualFocusGridState?,
) {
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
    DetailsRatingBadge(rating, enabled, onClick, modifier = focusModifier, userRating = userRating)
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
    ClientTitleRatingDialog(
        selected = ratingSummary.userRating,
        onDismiss = onDismiss,
        onSelected = onSelected,
    ) { initial ->
        val grid = rememberVisualFocusGridState(size = 10, key = detailsId to ratingSummary.userRating)
        val input = LocalInputModeManager.current
        UiControlEffect(
            grid, operation = UiControlOperation.RestoreFocus,
            enabled = input.inputMode != InputMode.Touch,
        ) {
            withFrameNanos { }
            grid.requester(initial - 1)?.requestFocusSafely()
        }
        val target: TitleRatingTarget = { value, _ ->
            Modifier.visualFocusGridItem(state = grid, index = value - 1, vertical = true)
        }
        target
    }
}

@Composable
internal fun titleRatingSummary(
    details: AnimeDetails,
    extras: LoadState<AnimeDetailsExtras>,
): AnimeRatingSummary {
    val summary = (extras as? LoadState.Ready)?.data?.rating ?: AnimeRatingSummary(userRating = details.userRating)
    val rating = animeCardUserRating(details.id, summary.userRating, LocalAnimeCardRatings.current)
    return if (summary.userRating == rating) summary else summary.copy(userRating = rating)
}

@Composable
private fun DetailsHeroRating(
    details: AnimeDetails,
    detailsExtras: LoadState<AnimeDetailsExtras>,
    auth: AuthUiState,
    showHeroRating: Boolean,
    onSetAnimeRating: (Int?) -> Unit,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    interactive: Boolean,
    heroFocusGridState: VisualFocusGridState? = null,
) {
    val summary = titleRatingSummary(details, detailsExtras)
    ClientTitleRating(
        animeId = details.id,
        viewerId = auth.profile?.id,
        score = details.rating,
        canRate = showHeroRating && auth.profile != null,
        interactive = interactive,
        modalInput = { open, dismiss ->
            DetailsHeroRatingDialogInputEffect(open, dismiss, onRegisterModalInputActionHandler)
        },
        badge = { score, enabled, show ->
            HeroRatingBadge(score, summary.userRating, enabled, show, heroFocusGridState)
        },
    ) { dismiss ->
        DetailsHeroRatingDialog(true, details.id, summary, dismiss) { value ->
            dismiss()
            onSetAnimeRating(value)
        }
    }
}

internal fun androidx.compose.ui.text.TextStyle.withoutFontPadding(): androidx.compose.ui.text.TextStyle =
    copy(platformStyle = PlatformTextStyle(includeFontPadding = false))



internal fun ratingScaleColorForValue(value: Int, light: Boolean = false): Color {
    return ratingColorForSiteScale(value.coerceIn(1, 10).toDouble(), light)
}
