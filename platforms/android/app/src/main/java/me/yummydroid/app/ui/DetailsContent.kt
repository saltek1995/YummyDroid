package me.yummydroid.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import me.yummydroid.app.AnimeCommentSubmission
import me.yummydroid.app.AnimeDetailsExtras
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.VoiceSubscriptionEdit
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.DownloadSourcePolicy
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.supportsDownload
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.readyListOrEmpty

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
    val networkUnavailable: Boolean = false,
    val voiceEdit: VoiceSubscriptionEdit = VoiceSubscriptionEdit(),
)

internal data class DetailsContentActions(
    val onOpenAnime: (Long) -> Unit,
    val onOpenLogin: () -> Unit,
    val onTitleCatalog: (Long, BrowseFilters) -> Unit,
    val onSelectVideoGroup: (String) -> Unit,
    val onPlayVideo: (VideoVariant) -> Unit,
    val onPlayVideoAt: (VideoVariant, Long) -> Unit,
    val onSelectAnimeListMark: (UserAnimeListMark?) -> Unit,
    val onToggleFavorite: () -> Unit,
    val onSetAnimeRating: (Int?) -> Unit,
    val onAddAnimeComment: (String) -> Unit,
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
    val onRetrySimilar: () -> Unit = {},
)

// DetailsContentPresentation
internal data class DetailsContentPresentation(
    val readyVideos: List<VideoVariant>,
    val episodeCatalog: EpisodeCatalog?,
    val downloadVideos: List<VideoVariant>,
    val downloadedSummary: String?,
    val episodeAvailabilitySummary: String?,
    val episodeSummary: String,
    val apiEpisodeCount: Int,
    val watchVideo: VideoVariant?,
    val resumeTarget: HeroResumeTarget?,
    val hasWatchProgress: Boolean,
    val focusLayout: DetailsFocusLayout,
) {
    val playableVideos: List<VideoVariant> get() = episodeCatalog?.videos.orEmpty()
}

@Composable
internal fun rememberDetailsContentPresentation(model: DetailsContentModel): DetailsContentPresentation {
    val readyVideos = model.videos.readyListOrEmpty()
    val catalog = remember(model.videos, model.forcedOfflineMode) {
        episodeCatalog(model.videos, model.forcedOfflineMode)
    }
    val playableVideos = catalog?.videos.orEmpty()
    val downloadedVideos = remember(playableVideos, model.selectedGroup) {
        val voice = playableVideos.pickerVoiceKey(model.selectedGroup)
        playableVideos.filter { it.isOfflineAvailable && it.downloadPlanVoiceKey == voice }
    }
    val playback = rememberClientTitlePlayback(
        details = model.details,
        catalog = catalog,
        selectedGroup = model.selectedGroup,
        progress = model.playbackProgress,
        history = model.playbackHistory,
        offline = model.forcedOfflineMode,
    )
    val focusLayout = rememberDetailsFocusLayout(model)
    return DetailsContentPresentation(
        readyVideos = readyVideos,
        episodeCatalog = catalog,
        downloadVideos = remember(playableVideos) {
            playableVideos.filter { it.supportsDownload(DownloadSourcePolicy.ProviderResolver) }
        },
        downloadedSummary = downloadedVideos.downloadedEpisodeSummary(),
        episodeAvailabilitySummary = playback.availability,
        episodeSummary = playback.episodeSummary,
        apiEpisodeCount = model.details.episodeCount,
        watchVideo = playback.watchVideo,
        resumeTarget = playback.resume,
        hasWatchProgress = playback.hasProgress,
        focusLayout = focusLayout,
    )
}

@Composable
private fun rememberDetailsFocusLayout(model: DetailsContentModel): DetailsFocusLayout {
    val details = model.details
    val phone = usePhoneLayout()
    val offlineActions = when {
        !model.forcedOfflineMode -> 0
        model.auth.profile != null && LocalSocialDrafts.current != null -> 2
        else -> 1
    }
    val screenUiState = model.screenUiState
    val discussion = screenUiState.comments.discussion
    val commentsFailed = discussion?.feed?.failed == true || discussion?.refreshFailed == true
    return remember(
        offlineActions,
        phone,
        model.auth.profile?.id,
        model.settings.detailsSectionOrders,
        details.id,
        details.screenshots.size,
        DetailsFactFocus(details).heroSize,
        details.relatedAnime.size,
        screenUiState.relatedExpanded,
        model.detailsExtras,
        model.forcedOfflineMode,
        discussion?.expanded, discussion?.feed?.rows?.size, commentsFailed,
    ) {
        resolveDetailsFocusLayout(
            offlineActions = offlineActions,
            order = model.settings.detailsSectionOrder(model.auth.profile?.id, phone),
            details = details,
            auth = model.auth,
            detailsExtras = model.detailsExtras,
            forcedOfflineMode = model.forcedOfflineMode,
            relatedExpanded = screenUiState.relatedExpanded,
            comments = DetailsCommentFocus(
                expanded = discussion?.expanded ?: true,
                count = discussion?.feed?.rows?.size ?: 0,
                failed = commentsFailed,
            ),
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
    val details = model.details
    val screen = model.screenUiState
    val layout = presentation.focusLayout
    val inputMode = LocalInputModeManager.current
    val extras = (model.detailsExtras as? LoadState.Ready)?.data
    val error = model.detailsExtras as? LoadState.Error
    val relatedOffset = layout.offset(DetailsFocusBlock.RelatedAnime)
    val relatedKey = DetailsFocusBlockKey.RelatedAnime
    val openAnime = { id: Long, focusKey: Any? -> model.openAnime(actions, id, focusKey) }
    ClientTitle(
        details = details,
        viewerId = model.auth.profile?.id,
        signedIn = model.auth.profile != null,
        videos = presentation.readyVideos,
        interactive = model.interactive,
        offline = model.forcedOfflineMode,
        networkUnavailable = model.networkUnavailable,
        restoreFocus = { index ->
            if (inputMode.inputMode != InputMode.Touch) focusGridState.requestFocusAt(index)
        },
        episodes = ClientTitleEpisodes(
            catalog = presentation.episodeCatalog,
            selectedGroup = model.selectedGroup,
            resume = presentation.resumeTarget,
            history = model.playbackHistory,
            onPlay = actions.onPlayVideoAt,
            onSelect = actions.onSelectVideoGroup,
            failure = (model.videos as? LoadState.Error)?.message,
            retry = actions.onRetry,
        ),
        subscriptions = { dismiss ->
            VoiceSubscriptionsDialog(
                rows = remember(details.id, presentation.readyVideos) {
                    presentation.readyVideos.detailsSubscriptionSourceGroups(details.id)
                },
                onToggle = actions.onToggleVideoSubscription,
                pending = model.voiceEdit.pending,
                failed = model.voiceEdit.failed,
                onDismiss = dismiss,
            )
        },
        materials = {
            androidTitleMaterials(
                details = details,
                rating = titleRatingSummary(details, model.detailsExtras),
                onSetRating = actions.onSetAnimeRating,
                onDiscussionVisibility = { screen.comments.directoryOpen = it },
            )
        },
        header = { links ->
            DetailsHeroModern(
                model = model.toDetailsHeroModel(presentation),
                actions = actions.toDetailsHeroActions(details.id).copy(
                    onJumpEpisodes = links.episodes,
                    onOpenMaterials = links.materials,
                    onOpenSubscriptions = links.subscriptions,
                ),
                focusGridState = focusGridState,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        notices = {
            AccountEditNotice(details.id, model.forcedOfflineMode)
            if (model.forcedOfflineMode) {
                OfflineCommentThreadsButton(details.id, model.auth.profile?.id, focusGridState, layout.offlineThreadsOffset)
            }
        },
        order = layout.order,
        windowWidth = currentResponsiveWindowSizeDp().width,
        relatedExpanded = screen.relatedExpanded,
        onRelatedExpandedChange = { screen.relatedExpanded = it },
        onOpenAnime = openAnime,
        relatedFocus = RelatedTitlesFocus(
            blockKey = relatedKey,
            header = Modifier.relatedAnimeHeaderFocusModifier(focusGridState, relatedOffset, relatedKey),
        ) { index, itemKey ->
            Modifier.relatedAnimeItemFocusModifier(focusGridState, relatedOffset + index + 1, relatedKey, itemKey)
        },
        screenshots = { frames ->
            DetailsScreenshotsSection(
                screenshots = frames,
                interactive = model.interactive,
                onRegisterInputActionHandler = actions.onRegisterModalInputActionHandler,
                focusGridState = focusGridState,
                focusIndexOffset = layout.offset(DetailsFocusBlock.Screenshots),
                focusBlockKey = DetailsFocusBlockKey.Screenshots,
            )
        },
        extrasLoading = model.detailsExtras is LoadState.Loading,
        combinedFailure = if (error == null) null else ({
            ErrorPane(error.message, actions.onRetry, Modifier.fillMaxWidth().heightIn(max = 220.dp))
        }),
        similar = {
            if (extras != null) {
                val offset = layout.offset(DetailsFocusBlock.Recommendations)
                SimilarTitlesSection(
                    result = extras.similar,
                    retry = actions.onRetrySimilar,
                    retryModifier = Modifier.visualFocusGridItem(
                        state = focusGridState,
                        index = offset,
                        vertical = true,
                        blockKey = DetailsFocusBlockKey.Recommendations,
                    ),
                ) { titles ->
                    SimilarTitlesWithFocus(titles, openAnime, focusGridState, offset, screen.recommendationsScrollState)
                }
            }
        },
        comments = {
            if (extras != null) DetailsCommentsSection(
                animeId = details.id,
                profileId = model.auth.profile?.id,
                state = screen.comments,
                active = model.interactive,
                submission = model.commentSubmission,
                totalComments = details.commentsCount,
                onAddAnimeComment = actions.onAddAnimeComment,
                focusGridState = focusGridState,
                focusIndexOffset = layout.offset(DetailsFocusBlock.Comments),
                focusBlockKey = DetailsFocusBlockKey.Comments,
                onOpenAnime = actions.onOpenAnime,
            )
        },
    )
}

private fun DetailsContentModel.toDetailsHeroModel(
    presentation: DetailsContentPresentation,
): DetailsHeroModel = DetailsHeroModel(
    details = details,
    online = !forcedOfflineMode && !networkUnavailable,
    showBackdrop = settings.showBackdrop,
    interactive = interactive,
    activeFocusRequestNonce = activeFocusRequestNonce,
    watchVideo = presentation.watchVideo,
    resumeTarget = presentation.resumeTarget,
    downloadVideos = presentation.downloadVideos,
    downloadedSummary = presentation.downloadedSummary,
    episodeAvailabilitySummary = presentation.episodeAvailabilitySummary,
    episodeSummary = presentation.episodeSummary,
    apiEpisodeCount = presentation.apiEpisodeCount,
    auth = auth,
    animeMark = animeMark,
    detailsExtras = detailsExtras,
    showMarkPanel = auth.profile != null,
    showHeroRating = !forcedOfflineMode || auth.profile != null,
    defaultDownloadQuality = settings.defaultQuality,
    canDownload = !forcedOfflineMode,
    hasWatchProgress = presentation.hasWatchProgress,
)

internal fun episodeCatalog(
    videos: LoadState<List<VideoVariant>>,
    forcedOfflineMode: Boolean,
): EpisodeCatalog? {
    val readyVideos = (videos as? LoadState.Ready)?.data ?: return null
    val availableVideos = if (forcedOfflineMode) {
        readyVideos.filter(VideoVariant::isOfflineAvailable)
    } else {
        readyVideos
    }
    return EpisodeCatalog(availableVideos)
}

private fun DetailsContentActions.toDetailsHeroActions(animeId: Long): DetailsHeroActions =
    DetailsHeroActions(
        onOpenLogin = onOpenLogin,
        onTitleCatalog = onTitleCatalog,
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
    val focus = ScreenshotFocusRow(focusGridState, focusIndexOffset, focusBlockKey)
    ClientTitleScreenshots(
        frames = screenshots,
        interactive = interactive,
        register = { row -> focus.Register(row) },
        input = { index -> focus.screenshotInput(index, screenshots.size) },
    ) { index, dismiss ->
        ScreenshotViewerDialog(
            screenshots = screenshots,
            initialIndex = index,
            onDismiss = dismiss,
            onRegisterInputActionHandler = onRegisterInputActionHandler,
        )
    }
}

private class ScreenshotFocusRow(
    val focusGridState: VisualFocusGridState?,
    val focusIndexOffset: Int,
    val focusBlockKey: Any?,
) {
    @Composable
    fun Register(row: LazyListState) {
        RegisterVirtualFocusRowEntry(row, focusGridState, focusIndexOffset, focusBlockKey)
    }
}

private fun ScreenshotFocusRow.screenshotInput(index: Int, screenshotCount: Int): ScreenshotInput {
    return ScreenshotInput(
        focus = Modifier.visualFocusGridItemIfPresent(
            state = focusGridState,
            index = focusIndexOffset + index,
            blockKey = focusBlockKey,
            blockEntryIndex = focusIndexOffset,
            blockedDirections = detailsHorizontalEdgeBlockedDirections(index, screenshotCount),
        ),
        edge = Modifier.horizontalEdgeFocusHints(index, screenshotCount),
        navigation = Modifier.navigationKeyPolicy { event ->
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
    )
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
private fun SimilarTitlesWithFocus(
    titles: List<Anime>,
    onOpenAnime: (Long, Any?) -> Unit,
    focusGridState: VisualFocusGridState,
    focusIndexOffset: Int,
    rowState: LazyListState,
) {
    if (titles.isEmpty()) return
    val blockKey = DetailsFocusBlockKey.Recommendations
    SyncDetailsAnimeRowFocus(rowState, titles.size, focusGridState, focusIndexOffset, blockKey)
    RegisterVirtualFocusRowEntry(rowState, focusGridState, focusIndexOffset, blockKey)
    SimilarTitlesRow(titles, rowState) { index, anime, modifier ->
        val itemKey = detailsAnimeRowFocusKey(blockKey, anime.id)
        AnimeCard(
            anime = anime,
            onClick = { onOpenAnime(anime.id, itemKey) },
            modifier = modifier.visualFocusGridItem(
                state = focusGridState,
                index = focusIndexOffset + index,
                horizontal = true,
                vertical = true,
                blockKey = blockKey,
                blockEntryIndex = focusIndexOffset,
                blockedDirections = detailsHorizontalEdgeBlockedDirections(index, titles.size),
                focusKey = itemKey,
            ).horizontalEdgeFocusHints(index, titles.size).navigationKeyPolicy { event ->
                if (event.type != KeyEventType.KeyDown) return@navigationKeyPolicy false
                val direction = event.key.toVisualGridDirectionOrNull() ?: return@navigationKeyPolicy false
                detailsHorizontalEdgeNavigationIsBlocked(index, titles.size, direction)
            },
        )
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

internal fun detailsAnimeRowFocusKey(blockKey: Any?, animeId: Long): Any? {
    return blockKey?.let { "$it:anime:$animeId" }
}
