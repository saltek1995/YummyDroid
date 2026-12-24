package me.yummydroid.app.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed as lazyItemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.yummydroid.app.AnimeCommentSubmission
import me.yummydroid.app.AnimeDetailsExtras
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.RelatedAnime
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.canShowVideoSubscriptions
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.matchingDubbingTitle
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.siteVoiceOrderIndex
import me.yummydroid.app.formatRating
import me.yummydroid.app.readyListOrEmpty
import me.yummydroid.app.ui.components.HorizontalScrollEdgeContentPadding
import me.yummydroid.app.ui.components.HorizontalScrollEdgeFrame
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyColors
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummyActionBorder
import me.yummydroid.app.ui.theme.yummyActionContentColor
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceBorder
import me.yummydroid.app.ui.theme.yummySurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

// DetailsDescriptionSection
@Composable
internal fun DetailsDescriptionSection(description: String) {
    val normalizedDescription = description.trim()
    if (normalizedDescription.isBlank()) return
    Text(
        text = normalizedDescription,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    )
}

// DetailsFactValue
private val MissingFactValues = setOf(
    "-",
    "\u2014",
    "\u0432\u0402\u201d",
)

internal fun String.isPresentFactValue(): Boolean {
    val normalized = trim()
    return normalized.isNotBlank() &&
        !normalized.equals("unknown", ignoreCase = true) &&
        !normalized.equals("null", ignoreCase = true) &&
        normalized !in MissingFactValues
}

// DetailsPoster
@Composable
internal fun DetailsPoster(
    posterUrl: String,
    title: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(8.dp)
    val interactiveModifier = if (onClick != null) {
        Modifier.dpadClickable(shape, onClick)
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .aspectRatio(2f / 3f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(interactiveModifier),
    ) {
        PosterImage(
            url = posterUrl,
            contentDescription = title,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

// DetailsContentModels
internal data class DetailsContentModel(
    val details: AnimeDetails,
    val screenUiState: DetailsScreenUiState,
    val interactive: Boolean,
    val activeFocusRequestNonce: Long,
    val retainedFocusRequestNonce: Long,
    val settings: AppSettings,
    val videos: LoadState<List<VideoVariant>>,
    val selectedGroup: String?,
    val auth: AuthUiState,
    val animeMark: LoadState<UserAnimeMark?>,
    val detailsExtras: LoadState<AnimeDetailsExtras>,
    val commentSubmission: AnimeCommentSubmission? = null,
    val forcedOfflineMode: Boolean,
    val playbackProgress: PlaybackProgress?,
    val playbackHistory: List<PlaybackProgress>,
)

internal data class DetailsContentActions(
    val onOpenAnime: (Long) -> Unit,
    val onOpenLogin: () -> Unit,
    val onGenreFilterSelected: (Long, FilterOption) -> Unit,
    val onYearFilterSelected: (Long, Int) -> Unit,
    val onStudioFilterSelected: (Long, FilterOption) -> Unit,
    val onCreatorFilterSelected: (Long, FilterOption) -> Unit,
    val onSelectVideoGroup: (String) -> Unit,
    val onPlayVideo: (VideoVariant) -> Unit,
    val onPlayVideoWithResumeChoice: (VideoVariant, Long) -> Unit,
    val onPlayVideoAt: (VideoVariant, Long) -> Unit,
    val onSelectAnimeListMark: (UserAnimeListMark) -> Unit,
    val onToggleFavorite: () -> Unit,
    val onSetAnimeRating: (Int?) -> Unit,
    val onAddAnimeComment: (String) -> Unit,
    val onLoadMoreAnimeComments: () -> Unit,
    val onToggleVideoSubscription: (VideoVariant) -> Unit,
    val onResolveSampledDownloadQualities: suspend (
        Set<String>,
        List<VideoVariant>,
    ) -> Map<String, List<PreferredQuality>>,
    val onDownloadAllVideos: (DownloadPlan) -> Unit,
    val onResetAnimeWatchProgress: (Long) -> Unit,
    val onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    val onRegisterDpadFocusRecoveryHandler: ((() -> Boolean)?) -> Unit,
    val onRetry: () -> Unit,
)

// DetailsContentPresentation
internal data class DetailsContentPresentation(
    val readyVideos: List<VideoVariant>,
    val playableVideos: List<VideoVariant>,
    val downloadedSummary: String?,
    val episodeAvailabilitySummary: String?,
    val episodeSummary: String,
    val apiEpisodeCount: Int,
    val watchVideo: VideoVariant?,
    val resumeTarget: HeroResumeTarget?,
    val hasWatchProgress: Boolean,
    val focusLayout: DetailsFocusLayout,
)

@Composable
internal fun rememberDetailsContentPresentation(model: DetailsContentModel): DetailsContentPresentation {
    val readyVideos = model.videos.readyListOrEmpty()
    val playableVideos = remember(readyVideos, model.forcedOfflineMode) {
        if (model.forcedOfflineMode) readyVideos.filter { it.isOfflineAvailable } else readyVideos
    }
    val downloadedVideos = remember(playableVideos, model.selectedGroup) {
        val voice = playableVideos.pickerVoiceKey(model.selectedGroup)
        playableVideos.filter { it.isOfflineAvailable && it.downloadPlanVoiceKey == voice }
    }
    val watchVideo = remember(playableVideos, model.selectedGroup) {
        playableVideos.heroStartVideo(model.selectedGroup)
    }
    val resumeTarget = remember(
        playableVideos,
        model.playbackProgress,
        model.playbackHistory,
        model.selectedGroup,
    ) {
        (listOfNotNull(model.playbackProgress) + model.playbackHistory)
            .resolveLatestResumeTarget(playableVideos, model.selectedGroup)
    }
    val focusLayout = rememberDetailsFocusLayout(model, playableVideos)
    val availabilityCount = remember(model.videos, model.forcedOfflineMode, downloadedVideos) {
        if (model.forcedOfflineMode && model.videos is LoadState.Ready) {
            downloadedVideos.distinctBy(VideoVariant::matchingEpisodeKey).size
        } else {
            episodeAvailabilityCount(model.videos, model.forcedOfflineMode)
        }
    }
    return DetailsContentPresentation(
        readyVideos = readyVideos,
        playableVideos = playableVideos,
        downloadedSummary = downloadedVideos.downloadedEpisodeSummary(),
        episodeAvailabilitySummary = availabilityCount?.takeIf { it != model.details.episodeAired }?.let { count ->
            uiText(
                if (model.forcedOfflineMode) UiStringKey.OfflineEpisodeAvailability
                else UiStringKey.EpisodeAvailability,
                count,
            )
        },
        episodeSummary = model.details.effectiveEpisodeSummary(),
        apiEpisodeCount = model.details.episodeCount,
        watchVideo = watchVideo,
        resumeTarget = resumeTarget,
        hasWatchProgress = model.playbackProgress != null || model.playbackHistory.isNotEmpty(),
        focusLayout = focusLayout,
    )
}

@Composable
private fun rememberDetailsFocusLayout(
    model: DetailsContentModel,
    readyVideos: List<VideoVariant>,
): DetailsFocusLayout {
    val details = model.details
    val screenUiState = model.screenUiState
    return remember(
        details.id,
        details.status,
        details.screenshots.size,
        details.relatedAnime.size,
        screenUiState.relatedExpanded,
        readyVideos,
        model.videos,
        model.detailsExtras,
        model.auth.profile,
        model.forcedOfflineMode,
        screenUiState.subscriptionsExpanded,
        screenUiState.commentsExpanded,
    ) {
        resolveDetailsFocusLayout(
            details = details,
            videos = model.videos,
            readyVideos = readyVideos,
            auth = model.auth,
            detailsExtras = model.detailsExtras,
            forcedOfflineMode = model.forcedOfflineMode,
            relatedExpanded = screenUiState.relatedExpanded,
            subscriptionsExpanded = screenUiState.subscriptionsExpanded,
            commentsExpanded = screenUiState.commentsExpanded,
        )
    }
}

// DetailsContentSections
@Composable
internal fun DetailsContentSections(
    model: DetailsContentModel,
    actions: DetailsContentActions,
    presentation: DetailsContentPresentation,
    focusGridState: VisualFocusGridState,
) {
    val episodes = remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val inputMode = LocalInputModeManager.current
    val jump: (() -> Unit)? = if (presentation.playableVideos.isEmpty() || (presentation.apiEpisodeCount <= 1 && presentation.playableVideos.size <= 1)) null else {
        {
            scope.launch {
                model.screenUiState.scrollState.animateScrollTo(episodes.intValue)
                if (inputMode.inputMode != InputMode.Touch) {
                    focusGridState.requester(presentation.focusLayout.offset(DetailsFocusBlock.Episodes))?.requestFocusSafely()
                }
            }
        }
    }
    DetailsOverviewSections(model, actions, presentation, focusGridState, jump)
    Box(Modifier.fillMaxWidth().onGloballyPositioned { episodes.intValue = it.positionInParent().y.toInt() }) {
        DetailsVideoSection(model, actions, presentation, focusGridState)
    }
    DetailsRelatedAnimeSection(
        relatedAnime = model.details.relatedAnime,
        expanded = model.screenUiState.relatedExpanded,
        onExpandedChange = { model.screenUiState.relatedExpanded = it },
        onOpenAnime = { animeId, focusKey -> model.openAnime(actions, animeId, focusKey) },
        focusGridState = focusGridState,
        focusIndexOffset = presentation.focusLayout.offset(DetailsFocusBlock.RelatedAnime),
        focusBlockKey = DetailsFocusBlockKey.RelatedAnime,
    )
    if (!model.forcedOfflineMode) {
        DetailsOnlineSections(model, actions, presentation, focusGridState)
    }
}

@Composable
private fun DetailsOverviewSections(
    model: DetailsContentModel,
    actions: DetailsContentActions,
    presentation: DetailsContentPresentation,
    focusGridState: VisualFocusGridState,
    jump: (() -> Unit)?,
) {
    val details = model.details
    DetailsHeroModern(
        model = model.toDetailsHeroModel(presentation),
        actions = actions.toDetailsHeroActions(details.id).copy(onJumpEpisodes = jump),
        focusGridState = focusGridState,
        modifier = Modifier.fillMaxWidth(),
    )
    DetailsScreenshotsSection(
        screenshots = details.screenshots,
        interactive = model.interactive,
        onRegisterInputActionHandler = actions.onRegisterModalInputActionHandler,
        focusGridState = focusGridState,
        focusIndexOffset = presentation.focusLayout.offset(DetailsFocusBlock.Screenshots),
        focusBlockKey = DetailsFocusBlockKey.Screenshots,
    )
}

private fun DetailsContentModel.toDetailsHeroModel(
    presentation: DetailsContentPresentation,
): DetailsHeroModel = DetailsHeroModel(
    details = details,
    interactive = interactive,
    activeFocusRequestNonce = activeFocusRequestNonce,
    watchVideo = presentation.watchVideo,
    resumeTarget = presentation.resumeTarget,
    downloadVideos = presentation.playableVideos,
    downloadedSummary = presentation.downloadedSummary,
    episodeAvailabilitySummary = presentation.episodeAvailabilitySummary,
    episodeSummary = presentation.episodeSummary,
    apiEpisodeCount = presentation.apiEpisodeCount,
    auth = auth,
    animeMark = animeMark,
    detailsExtras = detailsExtras,
    showMarkPanel = !forcedOfflineMode && auth.profile != null,
    showHeroRating = !forcedOfflineMode,
    defaultDownloadQuality = settings.defaultQuality,
    canDownload = !forcedOfflineMode,
    hasWatchProgress = presentation.hasWatchProgress,
)

internal fun episodeAvailabilityCount(
    videos: LoadState<List<VideoVariant>>,
    forcedOfflineMode: Boolean,
): Int? {
    val readyVideos = (videos as? LoadState.Ready)?.data ?: return null
    val availableVideos = if (forcedOfflineMode) {
        readyVideos.filter(VideoVariant::isOfflineAvailable)
    } else {
        readyVideos
    }
    return availableVideos.groupBy(VideoVariant::downloadPlanVoiceKey).values
        .maxOfOrNull { voiceVideos -> voiceVideos.distinctBy(VideoVariant::matchingEpisodeKey).size }
        ?: 0
}

private fun DetailsContentActions.toDetailsHeroActions(animeId: Long): DetailsHeroActions =
    DetailsHeroActions(
        onOpenLogin = onOpenLogin,
        onGenreFilterSelected = onGenreFilterSelected,
        onYearFilterSelected = onYearFilterSelected,
        onStudioFilterSelected = onStudioFilterSelected,
        onCreatorFilterSelected = onCreatorFilterSelected,
        onSelectListMark = onSelectAnimeListMark,
        onToggleFavorite = onToggleFavorite,
        onRetry = onRetry,
        onSetAnimeRating = onSetAnimeRating,
        onPlayVideo = onPlayVideo,
        onPlayVideoAt = onPlayVideoAt,
        onResolveSampledDownloadQualities = onResolveSampledDownloadQualities,
        onDownloadAllVideos = onDownloadAllVideos,
        onRegisterModalInputActionHandler = onRegisterModalInputActionHandler,
        onResetWatchProgress = { onResetAnimeWatchProgress(animeId) },
    )

@Composable
private fun DetailsVideoSection(
    model: DetailsContentModel,
    actions: DetailsContentActions,
    presentation: DetailsContentPresentation,
    focusGridState: VisualFocusGridState,
) {
    when (val videos = model.videos) {
        LoadState.Loading -> LoadingPane(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 80.dp),
        )
        is LoadState.Error -> ErrorPane(
            message = videos.message,
            onRetry = actions.onRetry,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp),
        )
        is LoadState.Ready -> VideoPickerModern(
            videos = presentation.playableVideos,
            selectedGroup = model.selectedGroup,
            playbackHistory = model.playbackHistory,
            onSelectGroup = actions.onSelectVideoGroup,
            onPlayVideo = actions.onPlayVideo,
            onPlayVideoWithResumeChoice = actions.onPlayVideoWithResumeChoice,
            forcedOfflineMode = model.forcedOfflineMode,
            modifier = Modifier.fillMaxWidth(),
            focusGridState = focusGridState,
            focusIndexOffset = presentation.focusLayout.offset(DetailsFocusBlock.Episodes),
            focusBlockKey = DetailsFocusBlockKey.Episodes,
        )
    }
}

@Composable
private fun DetailsOnlineSections(
    model: DetailsContentModel,
    actions: DetailsContentActions,
    presentation: DetailsContentPresentation,
    focusGridState: VisualFocusGridState,
) {
    val screenUiState = model.screenUiState
    if (model.details.canShowVideoSubscriptions()) {
        DetailsSubscriptionsSection(
            auth = model.auth,
            videos = presentation.readyVideos,
            expanded = screenUiState.subscriptionsExpanded,
            onExpandedChange = { screenUiState.subscriptionsExpanded = it },
            onToggleVideoSubscription = actions.onToggleVideoSubscription,
            focusGridState = focusGridState,
            focusIndexOffset = presentation.focusLayout.offset(DetailsFocusBlock.Subscriptions),
            focusBlockKey = DetailsFocusBlockKey.Subscriptions,
        )
    }
    val extras = when (val extrasState = model.detailsExtras) {
        is LoadState.Ready -> extrasState.data
        LoadState.Loading -> return
        is LoadState.Error -> {
            ErrorPane(
                message = extrasState.message,
                onRetry = actions.onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp),
            )
            return
        }
    }
    DetailsAnimeRowSection(
        title = uiText(UiStringKey.Similar),
        animes = extras.recommendations,
        onOpenAnime = { animeId, focusKey -> model.openAnime(actions, animeId, focusKey) },
        focusGridState = focusGridState,
        focusIndexOffset = presentation.focusLayout.offset(DetailsFocusBlock.Recommendations),
        focusBlockKey = DetailsFocusBlockKey.Recommendations,
        rowState = screenUiState.recommendationsScrollState,
    )
    DetailsCommentsSection(
        animeId = model.details.id,
        profileId = model.auth.profile?.id,
        submission = model.commentSubmission,
        comments = extras.comments,
        totalComments = model.details.commentsCount,
        commentsPaging = extras.commentsPaging,
        isAuthorized = model.auth.profile != null,
        scrollState = screenUiState.scrollState,
        expanded = screenUiState.commentsExpanded,
        onExpandedChange = { screenUiState.commentsExpanded = it },
        onAddAnimeComment = actions.onAddAnimeComment,
        onLoadMoreAnimeComments = actions.onLoadMoreAnimeComments,
        focusGridState = focusGridState,
        focusIndexOffset = presentation.focusLayout.offset(DetailsFocusBlock.Comments),
        focusBlockKey = DetailsFocusBlockKey.Comments,
    )
}

private fun DetailsContentModel.openAnime(
    actions: DetailsContentActions,
    animeId: Long,
    focusKey: Any?,
) {
    if (focusKey != null) screenUiState.retainedFocusKey = focusKey
    actions.onOpenAnime(animeId)
}

// DetailsScreenshotsSection
@Composable
internal fun DetailsScreenshotsSection(
    screenshots: List<String>,
    interactive: Boolean,
    onRegisterInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    focusGridState: VisualFocusGridState? = null,
    focusIndexOffset: Int = 0,
    focusBlockKey: Any? = null,
) {
    if (screenshots.isEmpty()) return
    val visibleScreenshots = remember(screenshots) { screenshots.take(24) }
    val rowState = remember(visibleScreenshots) { LazyListState() }
    var selectedIndex by remember(visibleScreenshots) { mutableStateOf<Int?>(null) }
    RegisterVirtualFocusRowEntry(rowState, focusGridState, focusIndexOffset, focusBlockKey)
    LaunchedEffect(interactive) {
        if (!interactive) selectedIndex = null
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HorizontalScrollEdgeFrame(
            state = rowState,
            modifier = Modifier.fillMaxWidth(),
        ) {
            LazyRow(
                state = rowState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = HorizontalScrollEdgeContentPadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                lazyItemsIndexed(
                    visibleScreenshots,
                    key = { index, screenshot -> "screenshot:$index:$screenshot" },
                ) { index, screenshot ->
                    ScreenshotThumbnail(
                        screenshot = screenshot,
                        index = index,
                        screenshotCount = visibleScreenshots.size,
                        focusGridState = focusGridState,
                        focusIndexOffset = focusIndexOffset,
                        focusBlockKey = focusBlockKey,
                        onClick = { selectedIndex = index },
                    )
                }
            }
        }
    }

    selectedIndex?.takeIf { interactive }?.let { index ->
        ScreenshotViewerDialog(
            screenshots = visibleScreenshots,
            initialIndex = index,
            onDismiss = { selectedIndex = null },
            onRegisterInputActionHandler = onRegisterInputActionHandler,
        )
    }
}

@Composable
private fun ScreenshotThumbnail(
    screenshot: String,
    index: Int,
    screenshotCount: Int,
    focusGridState: VisualFocusGridState?,
    focusIndexOffset: Int,
    focusBlockKey: Any?,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            .width(320.dp)
            .aspectRatio(16f / 9f)
            .visualFocusGridItemIfPresent(
                state = focusGridState,
                index = focusIndexOffset + index,
                blockKey = focusBlockKey,
                blockEntryIndex = focusIndexOffset,
                blockedDirections = detailsHorizontalEdgeBlockedDirections(index, screenshotCount),
            )
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .horizontalEdgeFocusHints(index, screenshotCount)
            .dpadClickable(shape, onClick = onClick)
            .navigationKeyPolicy { event ->
                val state = focusGridState ?: return@navigationKeyPolicy false
                if (event.type != KeyEventType.KeyDown) return@navigationKeyPolicy false
                val direction = event.key.toVisualGridDirectionOrNull()
                    ?: return@navigationKeyPolicy false
                if (detailsHorizontalEdgeNavigationIsBlocked(
                    localIndex = index,
                    itemCount = screenshotCount,
                    direction = direction,
                )) {
                    return@navigationKeyPolicy true
                }
                if (direction != VisualGridDirection.Up && direction != VisualGridDirection.Down) {
                    return@navigationKeyPolicy false
                }
                state.requestFocusTarget(
                    index = focusIndexOffset + index,
                    direction = direction,
                    exit = null,
                )
            },
    ) {
        PosterImage(
            url = screenshot,
            contentDescription = uiText(me.yummydroid.app.R.string.ui_screenshot_position, index + 1, screenshotCount),
            modifier = Modifier.fillMaxSize(),
        )
    }
}

// DetailsRelatedAnimeSection
@Composable
internal fun DetailsRelatedAnimeSection(
    relatedAnime: List<RelatedAnime>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onOpenAnime: (Long, Any?) -> Unit,
    focusGridState: VisualFocusGridState? = null,
    focusIndexOffset: Int = 0,
    focusBlockKey: Any? = null,
) {
    if (relatedAnime.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = YummySpacing.lg, vertical = YummySpacing.xs),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        AccordionHeader(
            title = uiText(UiStringKey.AnimeReleaseOrder),
            expanded = expanded,
            active = false,
            onClick = { onExpandedChange(!expanded) },
            sectionHeader = true,
            modifier = Modifier.relatedAnimeHeaderFocusModifier(
                focusGridState,
                focusIndexOffset,
                focusBlockKey,
            ),
        )
        if (expanded) {
            RelatedAnimeOrderList(
                relatedAnime = relatedAnime,
                onOpenAnime = onOpenAnime,
                focusGridState = focusGridState,
                focusIndexOffset = focusIndexOffset,
                focusBlockKey = focusBlockKey,
            )
        }
    }
}

private fun Modifier.relatedAnimeHeaderFocusModifier(
    focusGridState: VisualFocusGridState?,
    focusIndexOffset: Int,
    focusBlockKey: Any?,
): Modifier {
    if (focusGridState == null) return this
    return visualFocusGridItem(
        state = focusGridState,
        index = focusIndexOffset,
        horizontal = true,
        vertical = true,
        blockKey = focusBlockKey,
        blockEntryIndex = focusIndexOffset,
        focusKey = focusBlockKey?.let { "$it:header" },
    )
}

@Composable
private fun RelatedAnimeOrderList(
    relatedAnime: List<RelatedAnime>,
    onOpenAnime: (Long, Any?) -> Unit,
    focusGridState: VisualFocusGridState?,
    focusIndexOffset: Int,
    focusBlockKey: Any?,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = yummySurfaceColor(YummySurfaceRole.Panel),
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Panel),
        border = yummySurfaceBorder(YummySurfaceRole.Panel),
        shape = YummyRadii.smallShape,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = YummySpacing.lg, vertical = YummySpacing.md),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        ) {
            relatedAnime.forEachIndexed { index, related ->
                val itemFocusKey = detailsRelatedAnimeFocusKey(focusBlockKey, related.id)
                RelatedAnimeOrderRow(
                    index = index + 1,
                    relatedAnime = related,
                    onClick = { onOpenAnime(related.id, itemFocusKey) },
                    modifier = Modifier.relatedAnimeItemFocusModifier(
                        focusGridState = focusGridState,
                        focusIndex = focusIndexOffset + index + 1,
                        focusBlockKey = focusBlockKey,
                        itemFocusKey = itemFocusKey,
                    ),
                )
            }
        }
    }
}

private fun Modifier.relatedAnimeItemFocusModifier(
    focusGridState: VisualFocusGridState?,
    focusIndex: Int,
    focusBlockKey: Any?,
    itemFocusKey: Any?,
): Modifier {
    if (focusGridState == null) return this
    return visualFocusGridItem(
        state = focusGridState,
        index = focusIndex,
        horizontal = false,
        vertical = true,
        blockKey = focusBlockKey,
        blockEntryIndex = focusIndex,
        consumeDisabledAxis = true,
        focusKey = itemFocusKey,
    )
}

@Composable
internal fun RelatedAnimeOrderRow(
    index: Int,
    relatedAnime: RelatedAnime,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isCompact = currentResponsiveWindowSizeDp().width < 680.dp
    val titleColor = if (relatedAnime.isCurrent) {
        YummyColors.offline
    } else {
        MaterialTheme.colorScheme.primary
    }
    val meta = remember(relatedAnime.type, relatedAnime.relation, relatedAnime.year) {
        listOfNotNull(
            relatedAnime.type.takeIf { it.isNotBlank() },
            relatedAnime.relation.takeIf { it.isNotBlank() },
            relatedAnime.year?.toString(),
        ).joinToString(", ")
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .dpadClickable(YummyRadii.actionShape, onClick),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = YummyRadii.actionShape,
    ) {
        RelatedAnimeOrderRowContent(
            index = index,
            relatedAnime = relatedAnime,
            titleColor = titleColor,
            meta = meta,
            compact = isCompact,
        )
    }
}

@Composable
private fun RelatedAnimeOrderRowContent(
    index: Int,
    relatedAnime: RelatedAnime,
    titleColor: Color,
    meta: String,
    compact: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 58.dp else 48.dp)
            .padding(horizontal = YummySpacing.sm, vertical = YummySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.xs),
    ) {
        Text(
            text = "$index.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.widthIn(min = 18.dp),
        )
        if (compact) {
            RelatedAnimeCompactText(relatedAnime.title, meta, titleColor, Modifier.weight(1f))
        } else {
            RelatedAnimeWideText(
                title = relatedAnime.title,
                meta = meta,
                titleColor = titleColor,
                modifier = Modifier.weight(1.3f),
                metaModifier = Modifier.weight(1f),
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        ) {
            RelatedAnimeRating(relatedAnime.rating)
            AnimeMarkIcons(relatedAnime.id)
        }
    }
}

@Composable
private fun RelatedAnimeCompactText(
    title: String,
    meta: String,
    titleColor: Color,
    modifier: Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
    ) {
        RelatedAnimeTitle(title, titleColor, Modifier)
        if (meta.isNotBlank()) {
            RelatedAnimeMeta(meta, Modifier)
        }
    }
}

@Composable
private fun RelatedAnimeWideText(
    title: String,
    meta: String,
    titleColor: Color,
    modifier: Modifier,
    metaModifier: Modifier,
) {
    RelatedAnimeTitle(title, titleColor, modifier)
    if (meta.isNotBlank()) RelatedAnimeMeta(meta, metaModifier)
}

@Composable
private fun RelatedAnimeTitle(title: String, color: Color, modifier: Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        modifier = modifier,
    )
}

@Composable
private fun RelatedAnimeMeta(meta: String, modifier: Modifier) {
    Text(
        text = meta,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
private fun RelatedAnimeRating(rating: Double?) {
    rating?.let {
        Surface(
            modifier = Modifier.size(AnimeCardBadgeHeight),
            color = YummyColors.rating,
            contentColor = Color(0xFF211200),
            shape = YummyRadii.smallShape,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = remember(it) { formatRating(it) },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

internal fun detailsRelatedAnimeFocusKey(blockKey: Any?, animeId: Long): Any? {
    return blockKey?.let { "$it:related:$animeId" }
}

// DetailsAnimeRowSection
@Composable
internal fun DetailsAnimeRowSection(
    title: String,
    animes: List<Anime>,
    onOpenAnime: (Long, Any?) -> Unit,
    entryFocusRequester: FocusRequester? = null,
    focusGridState: VisualFocusGridState? = null,
    focusIndexOffset: Int = 0,
    focusBlockKey: Any? = null,
    rowState: LazyListState = remember(title, animes.size, animes.firstOrNull()?.id) { LazyListState() },
) {
    if (animes.isEmpty()) return
    SyncDetailsAnimeRowFocus(rowState, animes.size, focusGridState, focusIndexOffset, focusBlockKey)
    RegisterVirtualFocusRowEntry(rowState, focusGridState, focusIndexOffset, focusBlockKey)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .focusEntryGroup(entryFocusRequester)
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )
        HorizontalScrollEdgeFrame(
            state = rowState,
            modifier = Modifier.fillMaxWidth(),
        ) {
            LazyRow(
                state = rowState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = HorizontalScrollEdgeContentPadding),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                lazyItemsIndexed(
                    animes,
                    key = { index, anime -> "details-anime-row:$title:$index:${anime.id}:${anime.title}" },
                ) { index, anime ->
                    DetailsAnimeRowItem(
                        anime = anime,
                        index = index,
                        itemCount = animes.size,
                        onOpenAnime = onOpenAnime,
                        entryFocusRequester = entryFocusRequester,
                        focusGridState = focusGridState,
                        focusIndexOffset = focusIndexOffset,
                        focusBlockKey = focusBlockKey,
                    )
                }
            }
        }
    }
}

@Composable
internal fun RegisterVirtualFocusRowEntry(
    rowState: LazyListState,
    focusGridState: VisualFocusGridState?,
    focusIndexOffset: Int,
    focusBlockKey: Any?,
) {
    val state = focusGridState ?: return
    val blockKey = focusBlockKey ?: return
    DisposableEffect(state, blockKey, focusIndexOffset, rowState) {
        val registrationId = state.registerVirtualBlockEntry(blockKey, focusIndexOffset) {
            rowState.requestScrollToItem(0)
        }
        onDispose {
            state.unregisterVirtualBlockEntry(blockKey, focusIndexOffset, registrationId)
        }
    }
    val firstItemVisible by remember(rowState) {
        derivedStateOf { rowState.layoutInfo.visibleItemsInfo.firstOrNull()?.index == 0 }
    }
    LaunchedEffect(state, blockKey, focusIndexOffset, rowState, firstItemVisible) {
        if (firstItemVisible) {
            withFrameNanos { }
            state.completePendingMaterializedFocus()
        }
    }
}

@Composable
private fun SyncDetailsAnimeRowFocus(
    rowState: LazyListState,
    itemCount: Int,
    focusGridState: VisualFocusGridState?,
    focusIndexOffset: Int,
    focusBlockKey: Any?,
) {
    var wasFocusedInside by remember(focusGridState, focusBlockKey, focusIndexOffset) { mutableStateOf(false) }
    val focusedIndex = focusGridState?.focusedIndex
    val focusedInside = focusedIndex != null && focusedIndex in focusIndexOffset until (focusIndexOffset + itemCount)
    UiControlEffect(
        focusedIndex,
        itemCount,
        focusIndexOffset,
        focusGridState,
        enabled = focusedInside && !wasFocusedInside && focusedIndex == focusIndexOffset,
    ) {
        val state = focusGridState ?: return@UiControlEffect
        rowState.scrollToItem(0)
        withFrameNanos { }
        state.requester(focusIndexOffset)?.requestFocusSafely()
        wasFocusedInside = true
    }
    LaunchedEffect(focusedInside) {
        if (!focusedInside) wasFocusedInside = false
    }
}

@Composable
private fun DetailsAnimeRowItem(
    anime: Anime,
    index: Int,
    itemCount: Int,
    onOpenAnime: (Long, Any?) -> Unit,
    entryFocusRequester: FocusRequester?,
    focusGridState: VisualFocusGridState?,
    focusIndexOffset: Int,
    focusBlockKey: Any?,
) {
    val itemFocusKey = detailsAnimeRowFocusKey(focusBlockKey, anime.id)
    AnimeCard(
        anime = anime,
        onClick = { onOpenAnime(anime.id, itemFocusKey) },
        modifier = Modifier
            .width(172.dp)
            .detailsAnimeRowItemFocusModifier(
                index = index,
                entryFocusRequester = entryFocusRequester,
                focusGridState = focusGridState,
                focusIndexOffset = focusIndexOffset,
                focusBlockKey = focusBlockKey,
                itemFocusKey = itemFocusKey,
                itemCount = itemCount,
            )
            .horizontalEdgeFocusHints(index, itemCount)
            .navigationKeyPolicy { event ->
                if (event.type != KeyEventType.KeyDown) return@navigationKeyPolicy false
                val direction = event.key.toVisualGridDirectionOrNull()
                    ?: return@navigationKeyPolicy false
                detailsHorizontalEdgeNavigationIsBlocked(
                    localIndex = index,
                    itemCount = itemCount,
                    direction = direction,
                )
            },
    )
}

private fun Modifier.detailsAnimeRowItemFocusModifier(
    index: Int,
    entryFocusRequester: FocusRequester?,
    focusGridState: VisualFocusGridState?,
    focusIndexOffset: Int,
    focusBlockKey: Any?,
    itemFocusKey: Any?,
    itemCount: Int,
): Modifier = when {
    focusGridState != null -> visualFocusGridItem(
        state = focusGridState,
        index = focusIndexOffset + index,
        horizontal = true,
        vertical = true,
        blockKey = focusBlockKey,
        blockEntryIndex = focusIndexOffset,
        blockedDirections = detailsHorizontalEdgeBlockedDirections(index, itemCount),
        focusKey = itemFocusKey,
    )
    index == 0 && entryFocusRequester != null -> focusRequester(entryFocusRequester)
    else -> this
}

internal fun detailsAnimeRowFocusKey(blockKey: Any?, animeId: Long): Any? {
    return blockKey?.let { "$it:anime:$animeId" }
}

// DetailsSubscriptionsSection
private data class DetailsSubscriptionFocus(
    val state: VisualFocusGridState,
    val indexOffset: Int,
    val blockKey: Any?,
) {
    val contentEntryIndex: Int = indexOffset + 1
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailsSubscriptionsSection(
    auth: AuthUiState,
    videos: List<VideoVariant>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onToggleVideoSubscription: (VideoVariant) -> Unit,
    focusGridState: VisualFocusGridState? = null,
    focusIndexOffset: Int = 0,
    focusBlockKey: Any? = null,
) {
    if (auth.profile == null || videos.isEmpty()) return
    val groups = remember(videos) { videos.detailsSubscriptionSourceGroups() }
    if (groups.isEmpty()) return
    val activeCount = groups.count(VideoVariant::subscribed)
    val localFocusGridState = rememberVisualFocusGridState(
        size = groups.size + 1,
        key = groups.map { it.id to it.matchingVoiceKey },
    )
    val focus = DetailsSubscriptionFocus(
        state = focusGridState ?: localFocusGridState,
        indexOffset = if (focusGridState == null) 0 else focusIndexOffset,
        blockKey = if (focusGridState == null) null else focusBlockKey,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = YummySpacing.lg, vertical = YummySpacing.xs),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DetailsSubscriptionsHeader(
            activeCount = activeCount,
            expanded = expanded,
            onClick = { onExpandedChange(!expanded) },
            focus = focus,
            verticalFocusEnabled = focusGridState != null,
        )
        if (expanded) {
            DetailsSubscriptionOptions(
                groups = groups,
                focus = focus,
                verticalFocusEnabled = focusGridState != null,
                onToggleVideoSubscription = onToggleVideoSubscription,
            )
        }
    }
}

@Composable
private fun DetailsSubscriptionsHeader(
    activeCount: Int,
    expanded: Boolean,
    onClick: () -> Unit,
    focus: DetailsSubscriptionFocus,
    verticalFocusEnabled: Boolean,
) {
    AccordionHeader(
        title = uiText(UiStringKey.Subscriptions),
        summary = activeCount.takeIf { it > 0 }?.let { uiText(UiStringKey.ActiveCount, it) }.orEmpty(),
        expanded = expanded,
        active = activeCount > 0,
        onClick = onClick,
        sectionHeader = true,
        modifier = Modifier.visualFocusGridItem(
            state = focus.state,
            index = focus.indexOffset,
            horizontal = true,
            vertical = verticalFocusEnabled,
            blockKey = focus.blockKey,
            blockEntryIndex = focus.indexOffset,
        ),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailsSubscriptionOptions(
    groups: List<VideoVariant>,
    focus: DetailsSubscriptionFocus,
    verticalFocusEnabled: Boolean,
    onToggleVideoSubscription: (VideoVariant) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        groups.forEachIndexed { index, video ->
            DetailsSubscriptionOption(
                video = video,
                subscribed = video.subscribed,
                focus = focus,
                focusIndex = focus.indexOffset + index + 1,
                verticalFocusEnabled = verticalFocusEnabled,
                onClick = { onToggleVideoSubscription(video) },
            )
        }
    }
}

@Composable
private fun DetailsSubscriptionOption(
    video: VideoVariant,
    subscribed: Boolean,
    focus: DetailsSubscriptionFocus,
    focusIndex: Int,
    verticalFocusEnabled: Boolean,
    onClick: () -> Unit,
) {
    val itemShape = YummyRadii.actionShape
    var itemFocused by remember(video.id, video.matchingVoiceKey) { mutableStateOf(false) }
    Surface(
        modifier = Modifier
            .visualFocusGridItem(
                state = focus.state,
                index = focusIndex,
                horizontal = true,
                vertical = verticalFocusEnabled,
                blockKey = focus.blockKey,
                blockEntryIndex = focus.contentEntryIndex,
            )
            .onFocusChanged { itemFocused = it.isFocused }
            .heightIn(min = YummySizes.actionSize)
            .semantics {
                role = Role.Checkbox
                toggleableState = ToggleableState(subscribed)
            }
            .dpadClickable(itemShape, onClick = onClick),
        color = yummyActionSurfaceColor(selected = subscribed, focused = itemFocused),
        contentColor = yummyActionContentColor(selected = subscribed, focused = itemFocused),
        border = yummyActionBorder(selected = subscribed, focused = itemFocused),
        shape = itemShape,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = YummySpacing.md, vertical = YummySpacing.sm),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "${video.subscriptionVoiceTitle} \u00b7 ${video.player}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun List<VideoVariant>.detailsSubscriptionSourceGroups(): List<VideoVariant> {
    val siteVoiceOrder = siteVoiceOrderIndex()
    return filter { it.subscriptionVoiceKey.isNotBlank() }
        .groupBy(VideoVariant::subscriptionSourceKey)
        .values
        .mapNotNull { group ->
            group.minByOrNull { it.index }?.copy(
                subscribed = group.any(VideoVariant::subscribed),
            )
        }
        .sortedWith(
            compareBy<VideoVariant> { siteVoiceOrder[it.matchingVoiceKey] ?: Int.MAX_VALUE }
                .thenBy { it.matchingDubbingTitle }
                .thenBy { it.player },
        )
        .take(18)
}
