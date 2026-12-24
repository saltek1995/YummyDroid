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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.constrainHeight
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
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

private val posterControlWidth = YummySizes.actionSize * 2 + YummySpacing.sm
private val actionSlot = YummySizes.actionSize + YummySpacing.sm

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
            modifier = Modifier.fillMaxWidth(),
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
        val offset = ((windowSize.width - maxWidth) / 2).coerceAtLeast(0.dp)
        val cutout = currentTopCutout()?.let { it.copy(left = it.left - offset, right = it.right - offset) }
        val geometry = resolveDetailsHeroLayoutGeometry(
            maxWidth = maxWidth,
            windowHeight = windowSize.height,
            responsiveWidth = responsiveWindowSize.width,
            responsiveHeight = responsiveWindowSize.height,
            fontScale = LocalDensity.current.fontScale,
            cutout = cutout,
            rightCutout = currentRightCutout()?.let { it.copy(left = it.left - offset, right = it.right - offset) },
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
    // Move the poster and its controls together so an open viewer or picker survives resizing.
    val latestModel by rememberUpdatedState(model)
    val latestActions by rememberUpdatedState(actions)
    val posterTop by rememberUpdatedState(geometry.posterTopInset)
    val poster = remember(model.details.id, focusGridState) {
        movableContentOf<Dp> { width ->
            Column(Modifier.width(width).padding(top = posterTop), verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                HeroPoster(latestModel, latestActions, focusGridState, width)
                HeroMarks(latestModel, latestActions, focusGridState, width)
            }
        }
    }
    val wide = geometry.expanded
    val compact = wide && geometry.compact
    val details = model.details
    val facts = details.heroFactContent(model.apiEpisodeCount, compact)
    val metadata: @Composable () -> Unit = {
        HeroMetadata(facts, focusGridState) { actions.onYearFilterSelected(details.id, it) }
    }
    val tagsAndCredits: @Composable () -> Unit = {
        HeroTagsAndCredits(
            facts, focusGridState,
            genreSelected = { actions.onGenreFilterSelected(details.id, it) },
            studioSelected = { actions.onStudioFilterSelected(details.id, it) },
            creatorSelected = { actions.onCreatorFilterSelected(details.id, it) },
        )
    }
    val infoWidth = geometry.contentWidth - geometry.posterWidth - geometry.gap - geometry.posterEndInset
    val alignButtons = model.showMarkPanel && infoWidth >= posterControlWidth
    val besideActions = wide || alignButtons
    val fullWidthTitle = geometry.fullWidthTitle
    val spacing = if (compact) YummySpacing.sm else YummySpacing.md
    Column(
        modifier = Modifier.fillMaxWidth().padding(
            start = geometry.horizontalPadding, end = geometry.horizontalPadding,
            top = geometry.topPadding, bottom = geometry.verticalPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) {
        if (infoWidth >= 320.dp && !fullWidthTitle) {
            WideHeroOverview(
                geometry = geometry,
                showMarks = model.showMarkPanel,
                description = details.description.trim(),
                poster = poster,
            ) {
                DetailsHeroHeader(model, actions, focusGridState, geometry, showTitle = true)
                metadata()
                tagsAndCredits()
                DetailsHeroActionPanel(model, actions, focusGridState, alignWithMarks = alignButtons)
            }
            return@Column
        }
        if (fullWidthTitle) {
            HeroTitle(details.title, geometry)
            DetailsHeroAlternateTitles(details, compact = true)
        }
        Layout(
            modifier = Modifier.fillMaxWidth().padding(end = geometry.posterEndInset),
            content = {
                DetailsHeroHeader(model, actions, focusGridState, geometry, showTitle = !fullWidthTitle)
                Box {
                    DetailsHeroActionPanel(model, actions, focusGridState, alignWithMarks = alignButtons)
                }
                poster(geometry.posterWidth)
                Box { if (fullWidthTitle) HeroProgress(model) else metadata() }
            },
        ) { (headerSlot, controlsSlot, posterSlot, summarySlot), constraints ->
            val width = constraints.maxWidth
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val inset = YummySpacing.sm.roundToPx()
            val gap = if (alignButtons) inset else geometry.gap.roundToPx()
            val maxCoverWidth = geometry.posterWidth.roundToPx()
            val leftWidth = (width - maxCoverWidth - gap).coerceAtLeast(0)
            val header = headerSlot.measure(loose.copy(maxWidth = leftWidth))
            // A short title should not leave a tall blank column next to a large poster.
            val summaryHeight = if (leftWidth >= 120.dp.roundToPx()) summarySlot.maxIntrinsicHeight(leftWidth) else null
            val coverWidth = if (summaryHeight == null || fullWidthTitle) maxCoverWidth else {
                (((header.height + inset + summaryHeight) * 2 + 2) / 3)
                    .coerceIn(posterControlWidth.roundToPx(), maxCoverWidth)
            }
            val cover = posterSlot.measure(loose.copy(maxWidth = coverWidth))
            // Share a row with the marks only if the actions can still align with them.
            val rowGap = (if (alignButtons) YummySpacing.sm else spacing).roundToPx()
            val lastAlignedTop = cover.height - if (alignButtons) YummySizes.actionSize.roundToPx() else 0
            val belowCover = !besideActions || header.height + rowGap > lastAlignedTop
            val controlsWidth = if (belowCover) width else (width - cover.width - gap).coerceAtLeast(0)
            val controls = controlsSlot.measure(loose.copy(maxWidth = controlsWidth))
            val controlsTop = when {
                belowCover -> maxOf(header.height, cover.height) + rowGap
                alignButtons -> maxOf(header.height + rowGap, cover.height - controls.height)
                else -> header.height + rowGap
            }
            // Use spare space above the actions only if the entire summary fits beside the poster.
            val room = controlsTop - header.height - 2 * inset
            val beside = summaryHeight != null && summaryHeight in 1..room
            val summary = summarySlot.measure(loose.copy(maxWidth = if (beside) leftWidth else width))
            val actionsY = if (beside) maxOf(controlsTop, header.height + summary.height + 2 * inset) else controlsTop
            val bottom = maxOf(cover.height, actionsY + controls.height)
            val summaryTop = if (beside) header.height + inset else bottom + spacing.roundToPx()
            val height = if (summary.height > 0) maxOf(bottom, summaryTop + summary.height) else bottom
            layout(width, constraints.constrainHeight(height)) {
                header.placeRelative(0, 0)
                controls.placeRelative(0, actionsY)
                cover.placeRelative(width - cover.width, 0)
                summary.placeRelative(0, summaryTop)
            }
        }
        if (fullWidthTitle) metadata()
        tagsAndCredits()
        DetailsDescriptionSection(details.description)
    }
}

/** Keep the start of the synopsis beside the cover and let later lines use the full width. */
@Composable
private fun WideHeroOverview(
    geometry: DetailsHeroLayoutGeometry,
    showMarks: Boolean,
    description: String,
    poster: @Composable (Dp) -> Unit,
    content: @Composable () -> Unit,
) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodyLarge
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val width = constraints.maxWidth
        val gap = YummySpacing.md.roundToPx()
        val maxCoverWidth = geometry.posterWidth.roundToPx()
        val coverEnd = geometry.posterEndInset.roundToPx()
        val infoWidth = width - maxCoverWidth - coverEnd - gap
        fun column(w: Int) = constraints.copy(minWidth = w, maxWidth = w, minHeight = 0)
        val info = subcompose("overview") {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) { content() }
        }.single().measure(column(infoWidth))

        val textTop = info.height + gap
        val extraHeight = geometry.posterTopInset.roundToPx() + if (showMarks) actionSlot.roundToPx() else 0
        val lines = if (description.isNotEmpty() && textTop < maxCoverWidth * 3 / 2 + extraHeight + gap) {
            measurer.measure(description, style, constraints = Constraints(maxWidth = infoWidth))
        } else null
        // Short synopses should not leave a hole between the action row and the episodes.
        val contentHeight = if (lines == null) info.height else textTop + lines.size.height
        val coverWidth = ((contentHeight - extraHeight) * 2 / 3)
            .coerceIn(posterControlWidth.roundToPx(), maxCoverWidth)
        val cover = subcompose("poster") { poster(coverWidth.toDp()) }.single().measure(column(coverWidth))

        val overlap = cover.height + gap - textTop
        val body = if (description.isEmpty()) null else subcompose("synopsis") {
            if (lines == null || overlap <= 0) {
                DetailsDescriptionSection(description)
            } else {
                val firstWideLine = (0 until lines.lineCount).firstOrNull { lines.getLineTop(it) >= overlap }
                val split = firstWideLine?.let(lines::getLineStart) ?: description.length
                // The two visual fragments form a single reading target for accessibility.
                Column(Modifier.clearAndSetSemantics { text = AnnotatedString(description) }) {
                    Text(
                        text = description.substring(0, split).removeSuffix("\n").removeSuffix("\r"),
                        modifier = Modifier.width((width - cover.width - coverEnd - gap).toDp()),
                        style = style,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (split < description.length) {
                        Text(
                            text = description.substring(split),
                            modifier = Modifier.fillMaxWidth(),
                            style = style,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }.single().measure(column(width))

        val bottom = if (body == null) info.height else textTop + body.height
        layout(width, maxOf(cover.height, bottom)) {
            info.placeRelative(0, 0)
            cover.placeRelative(width - cover.width - coverEnd, 0)
            body?.placeRelative(0, textTop)
        }
    }
}

@Composable
private fun DetailsHeroHeader(
    model: DetailsHeroModel,
    actions: DetailsHeroActions,
    focusGridState: VisualFocusGridState,
    geometry: DetailsHeroLayoutGeometry,
    showTitle: Boolean,
) {
    val wide = geometry.expanded
    val compact = wide && geometry.compact
    val details = model.details
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (wide) 7.dp else 4.dp)) {
        if (showTitle) {
            HeroTitle(details.title, geometry)
            DetailsHeroAlternateTitles(details, compact = compact || !wide)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            DetailsHeroRatingAndStats(
                details = details,
                detailsExtras = model.detailsExtras,
                auth = model.auth,
                showHeroRating = model.showHeroRating,
                onSetAnimeRating = actions.onSetAnimeRating,
                onRegisterModalInputActionHandler = actions.onRegisterModalInputActionHandler,
                interactive = model.interactive,
                heroFocusGridState = focusGridState,
                compact = compact || !wide,
            )
            if (showTitle) HeroProgress(model)
        }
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
    alignWithMarks: Boolean,
) {
    val context = LocalContext.current
    val shareError = uiText(UiStringKey.CouldNotShareAnimeLink)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val secondaryCount = listOf(policy.showDownload, policy.showReset, actions.onJumpEpisodes != null, true).count { it }
        val density = LocalDensity.current
        val buttonPx = with(density) { YummySizes.actionSize.roundToPx() }
        val gapPx = with(density) { YummySpacing.sm.roundToPx() }
        val widthPx = constraints.maxWidth
        val secondaryWidthPx = buttonPx * secondaryCount + gapPx * (secondaryCount - 1)
        val primaryWidthPx = widthPx - secondaryWidthPx - gapPx
        val splitIcons = alignWithMarks && widthPx < secondaryWidthPx
        val secondaryActions: @Composable () -> Unit = {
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
        val spacing = Arrangement.spacedBy(YummySpacing.sm)
        if (policy.primaryVideo == null || primaryWidthPx < buttonPx) {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                DetailsHeroPrimaryAction(
                    policy, actions, focus, Modifier.widthIn(min = YummySizes.actionSize),
                    availablePx = widthPx,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    maxItemsInEachRow = if (splitIcons) 2 else secondaryCount,
                    horizontalArrangement = spacing,
                    verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                ) { secondaryActions() }
            }
        } else {
            Row(horizontalArrangement = spacing, verticalAlignment = Alignment.CenterVertically) {
                DetailsHeroPrimaryAction(
                    policy, actions, focus,
                    Modifier.widthIn(min = YummySizes.actionSize, max = with(density) { primaryWidthPx.toDp() }),
                    availablePx = primaryWidthPx,
                )
                secondaryActions()
            }
        }
    }
}
@Composable
private fun DetailsHeroPrimaryAction(
    policy: DetailsHeroActionPolicy,
    actions: DetailsHeroActions,
    focus: DetailsHeroActionFocus,
    modifier: Modifier,
    availablePx: Int,
) {
    val primaryVideo = policy.primaryVideo ?: return
    val resumeTarget = policy.resumeTarget
    val actionText = uiText(if (resumeTarget != null) UiStringKey.Continue else UiStringKey.Watch5af041)
    val textStyle = LocalTextStyle.current.copy(fontWeight = FontWeight.Bold)
    val textWidth = rememberTextMeasurer().measure(actionText, textStyle, maxLines = 1).size.width
    val iconSize = 24.dp
    val sidePadding = 12.dp
    val labelGap = 6.dp
    val iconOnly = with(LocalDensity.current) {
        textWidth + iconSize.roundToPx() + sidePadding.roundToPx() * 2 + labelGap.roundToPx() > availablePx
    }
    ShelfActionSurface(
        modifier = with(focus) { modifier.actionModifier(DetailsHeroFocusIndex.PrimaryAction) }.heightIn(min = YummySizes.actionSize),
        primary = true,
        enabled = true,
        loading = false,
        onClick = {
            if (resumeTarget != null) actions.onPlayVideoAt(resumeTarget.video, resumeTarget.positionMs)
            else actions.onPlayVideo(primaryVideo)
        },
    ) { _, _ ->
        Row(
            Modifier.padding(horizontal = sidePadding, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(labelGap, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.PlayArrow, if (iconOnly) actionText else null, Modifier.size(iconSize))
            if (!iconOnly) Text(actionText, style = textStyle, maxLines = 1)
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
    alignWithMarks: Boolean = false,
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
    DetailsHeroActionButtons(model.details.id, policy, actions, dialogState, focus, alignWithMarks)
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
)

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
private fun HeroMetadata(
    content: DetailsHeroFactContent,
    focus: VisualFocusGridState,
    yearSelected: (Int) -> Unit,
) {
    if (content.year == null && content.facts.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyMedium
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
                    .dpadClickable(YummyRadii.actionShape) { yearSelected(year) }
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
}

@Composable
private fun HeroTagsAndCredits(
    content: DetailsHeroFactContent,
    focus: VisualFocusGridState,
    genreSelected: (FilterOption) -> Unit,
    studioSelected: (FilterOption) -> Unit,
    creatorSelected: (FilterOption) -> Unit,
) {
    val details = content.details
    if (details.genreTags.isEmpty() && content.studios.isEmpty() && content.creators.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        if (details.genreTags.isNotEmpty()) FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            details.genreTags.take(detailsHeroFactLimits(false).genres).forEachIndexed { index, genre ->
                val shape = YummyRadii.actionShape
                Text(
                    genre.title, color = colors.onSurface, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.factTarget(focus, DetailsHeroFocusIndex.FactGenreStart + index)
                        .background(colors.surface, shape).dpadClickable(shape) { genreSelected(genre) }
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                )
            }
        }
        if (content.studios.isNotEmpty() || content.creators.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                AdaptiveCredits(uiText(UiStringKey.Studio), content.studios, focus, DetailsHeroFocusIndex.FactStudioStart, studioSelected)
                AdaptiveCredits(uiText(UiStringKey.Director), content.creators, focus, DetailsHeroFocusIndex.FactCreatorStart, creatorSelected)
            }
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
                    .dpadClickable(YummyRadii.actionShape) { onSelected(option) }.padding(vertical = 5.dp),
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
@Composable
private fun HeroTitle(title: String, geometry: DetailsHeroLayoutGeometry) {
    val style = when {
        !geometry.expanded -> MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 26.sp)
        geometry.compact -> MaterialTheme.typography.headlineSmall
        else -> MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 36.sp)
    }.copy(fontWeight = FontWeight.Black)
    if (geometry.titleMinHeight <= 0.dp) {
        Text(title, style = style)
        return
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val firstWidth = minOf(maxWidth - geometry.titleStart, geometry.titleWidth).coerceAtLeast(0.dp)
        if (firstWidth == 0.dp) {
            Text(title, modifier = Modifier.padding(top = geometry.titleMinHeight), style = style)
            return@BoxWithConstraints
        }
        if (firstWidth >= maxWidth) {
            Text(title, style = style)
            return@BoxWithConstraints
        }
        val measurer = rememberTextMeasurer()
        val lines = measurer.measure(
            title, style, maxLines = 2,
            constraints = Constraints(maxWidth = with(LocalDensity.current) { firstWidth.roundToPx() }),
        )
        val split = if (lines.lineCount > 1) lines.getLineStart(1) else title.length
        // Only the first line shares space with the camera. Start the rest below its lower edge.
        Column(Modifier.clearAndSetSemantics { text = AnnotatedString(title) }) {
            Text(
                title.substring(0, split).removeSuffix("\n").removeSuffix("\r"),
                modifier = Modifier.padding(start = geometry.titleStart)
                    .width(firstWidth).heightIn(min = geometry.titleMinHeight),
                style = style, maxLines = 1,
            )
            if (split < title.length) {
                Text(title.substring(split), modifier = Modifier.fillMaxWidth(), style = style)
            }
        }
    }
}

// DetailsHeroLayoutGeometry
internal data class DetailsHeroLayoutGeometry(
    val expanded: Boolean,
    val compact: Boolean,
    val horizontalPadding: Dp,
    val verticalPadding: Dp,
    val topPadding: Dp,
    val posterTopInset: Dp,
    val posterEndInset: Dp,
    val fullWidthTitle: Boolean,
    val titleStart: Dp,
    val titleWidth: Dp,
    val titleMinHeight: Dp,
    val gap: Dp,
    val posterWidth: Dp,
    val contentWidth: Dp,
)

internal fun resolveDetailsHeroLayoutGeometry(
    maxWidth: Dp,
    windowHeight: Dp,
    responsiveWidth: Dp = maxWidth,
    responsiveHeight: Dp = windowHeight,
    fontScale: Float = 1f,
    cutout: TopCutout? = null,
    rightCutout: DpRect? = null,
): DetailsHeroLayoutGeometry {
    // In a low window show playback actions before the episode counts, in one row when possible.
    val shortLandscape = windowHeight < 400.dp && minOf(maxWidth, responsiveWidth) >= 460.dp
    val expanded = shortLandscape ||
        (minOf(maxWidth, responsiveWidth) >= 600.dp && maxWidth >= 600.dp * fontScale.coerceIn(1f, 1.4f))
    val compact = !expanded || shortLandscape || responsiveHeight < 460.dp
    val horizontalPadding = if (maxWidth < 340.dp) 12.dp else 16.dp
    val posterWidth = if (expanded) {
        val minimum = if (shortLandscape) posterControlWidth else 168.dp
        minOf(maxWidth * 0.27f, windowHeight * 0.38f, 216.dp).coerceAtLeast(minimum)
    } else {
        // Two 48 dp controls with an 8 dp gap sit directly under the thumbnail.
        minOf(maxWidth * 0.26f, windowHeight * 0.30f, 132.dp).coerceAtLeast(posterControlWidth)
    }
    val verticalPadding = if (responsiveHeight < 460.dp) 12.dp else 16.dp
    val camera = cutout?.takeIf {
        it.bottom > verticalPadding && it.right > horizontalPadding && it.left < maxWidth - horizontalPadding
    }
    val gap = if (!expanded) YummySpacing.sm else if (compact) YummySpacing.md else YummySpacing.lg
    val minTitleWidth = 120.dp * fontScale
    val titleBefore = camera != null && camera.left - horizontalPadding >= minTitleWidth + 4.dp
    val titleAfter = camera != null && !titleBefore &&
        maxWidth - horizontalPadding - posterWidth - gap - camera.right >= minTitleWidth + 4.dp
    val fitsBesideCamera = titleBefore || titleAfter
    // Keep the poster and its actions aligned while scrolling. The synopsis and episodes
    // below the poster retain the full available width.
    val posterEndInset = rightCutout?.takeIf {
        it.top >= 56.dp && it.top < verticalPadding + posterWidth * 1.5f + actionSlot
    }?.let { (maxWidth - horizontalPadding - it.left + 4.dp).coerceAtLeast(0.dp) } ?: 0.dp
    val fullWidthTitle = !expanded && (maxWidth - horizontalPadding * 2 - posterWidth - posterEndInset - gap) / fontScale < 216.dp
    val posterBlocked = camera != null && titleBefore && !fullWidthTitle &&
        maxWidth - camera.right - horizontalPadding < posterWidth + 4.dp
    return DetailsHeroLayoutGeometry(
        expanded = expanded,
        compact = compact,
        horizontalPadding = horizontalPadding,
        verticalPadding = verticalPadding,
        topPadding = if (camera != null && !fitsBesideCamera) camera.bottom + 4.dp else verticalPadding,
        posterTopInset = if (camera != null && posterBlocked) camera.bottom + 4.dp - verticalPadding else 0.dp,
        posterEndInset = posterEndInset,
        fullWidthTitle = fullWidthTitle,
        titleStart = if (titleAfter) (camera.right + 4.dp - horizontalPadding).coerceAtLeast(0.dp) else 0.dp,
        titleWidth = if (titleBefore) camera.left - horizontalPadding - 4.dp else Dp.Infinity,
        titleMinHeight = if (camera != null && fitsBesideCamera) camera.bottom - verticalPadding else 0.dp,
        gap = gap,
        posterWidth = posterWidth,
        contentWidth = (maxWidth - horizontalPadding * 2).coerceAtLeast(0.dp),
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
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (episodeSummary.isNotBlank()) {
            Text(
                text = episodeSummary,
                style = MaterialTheme.typography.labelLarge,
                color = YummyColors.watched,
                maxLines = 2,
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
    val shape = YummyRadii.actionShape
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
    val selected = ratingSummary.userRating
    var focusedRating by remember(detailsId, selected) { mutableStateOf<Int?>(null) }
    ShelfDialog(
        icon = Icons.Default.Star,
        maxPanelWidth = 460.dp,
        scrollBody = true,
        onDismissRequest = onDismiss,
        title = {
            FlowRow(
                itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(uiText(UiStringKey.RateAnime))
                (focusedRating ?: selected)?.let { score ->
                    Text(
                        text = "$score/10",
                        color = ratingScaleColorForValue(score),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
        text = {
            val dialogFocusGridState = rememberVisualFocusGridState(size = 10, key = detailsId to selected)
            val input = LocalInputModeManager.current
            UiControlEffect(
                dialogFocusGridState, operation = UiControlOperation.RestoreFocus,
                enabled = input.inputMode != InputMode.Touch,
            ) {
                withFrameNanos { }
                val focusIndex = (selected ?: 1).coerceIn(1, 10) - 1
                dialogFocusGridState.requester(focusIndex)?.requestFocusSafely()
            }
            RatingScale(
                selected = selected,
                focusedRating = focusedRating,
                onFocusChanged = { value, focused ->
                    if (focused) focusedRating = value
                    else if (focusedRating == value) focusedRating = null
                },
                onSelected = onSelected,
                focusGridState = dialogFocusGridState,
            )
        },
        confirmButton = null,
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
            autoSize = TextAutoSize.StepBased(10.sp, textStyle.fontSize),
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
private fun RatingScale(
    selected: Int?,
    focusedRating: Int?,
    onFocusChanged: (Int, Boolean) -> Unit,
    onSelected: (Int) -> Unit,
    focusGridState: VisualFocusGridState,
) {
    val filledRating = focusedRating ?: selected ?: 0
    val fillAlpha = if (focusedRating != null) 0.24f else 0.16f
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.70f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.58f)),
        shape = YummyRadii.actionShape,
    ) {
        Row(Modifier.fillMaxWidth().height(48.dp)) {
            for (value in 1..10) {
                val active = value <= filledRating
                val color = ratingScaleColorForValue(value)
                val shape = ratingScaleItemShape(value)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .visualFocusGridItem(state = focusGridState, index = value - 1, vertical = true)
                        .background(if (active) color.copy(alpha = fillAlpha) else Color.Transparent, shape)
                        .semantics { this.selected = value == selected }
                        .onFocusChanged { onFocusChanged(value, it.isFocused) }
                        .dpadClickable(shape) { onSelected(value) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (active) Icons.Default.Star else Icons.Outlined.StarOutline,
                        contentDescription = "${uiText(UiStringKey.Rating)} $value",
                        modifier = Modifier.size(20.dp),
                        tint = if (active) color else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (value < 10) RatingScaleDivider()
            }
        }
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
    1 -> RoundedCornerShape(topStart = YummyRadii.action, bottomStart = YummyRadii.action)
    10 -> RoundedCornerShape(topEnd = YummyRadii.action, bottomEnd = YummyRadii.action)
    else -> RoundedCornerShape(0.dp)
}

internal fun ratingScaleColorForValue(value: Int): Color {
    return ratingColorForSiteScale(value.coerceIn(1, 10).toDouble())
}
