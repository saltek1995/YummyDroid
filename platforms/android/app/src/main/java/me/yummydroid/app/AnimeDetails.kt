package me.yummydroid.app

import me.yummydroid.app.data.offlineAction
import me.yummydroid.app.data.loadSimilarTitles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.CommittedMutationRefreshException
import me.yummydroid.app.data.MarkIntent
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.OfflineTitleUnavailableException
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.data.TitleMarkActions
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.toAnimeSummary

internal fun AnimeDetailsExtras.withAddedAnimeComment(comment: AnimeComment): AnimeDetailsExtras {
    val updated = (listOf(comment) + comments).distinctBy(AnimeComment::id)
    return copy(comments = updated)
}

internal fun YummyDroidUiState.withPostedComment(animeId: Long, comment: AnimeComment?): YummyDroidUiState {
    val anime = details.readyDataOrNull()?.takeIf { it.id == animeId } ?: return this
    val incremented = LoadState.Ready(anime.copy(commentsCount = anime.commentsCount + 1))
    if (comment == null) return copy(details = incremented)
    val extras = detailsExtras.readyDataOrNull() ?: AnimeDetailsExtras()
    val updated = extras.withAddedAnimeComment(comment)
    return copy(
        details = if (updated.comments.size == extras.comments.size) details else incremented,
        detailsExtras = LoadState.Ready(updated),
    )
}

// AnimeDetailsExtrasCoordinator
internal data class AnimeDetailsExtrasLoadRequest(
    val animeId: Long,
    val details: AnimeDetails?,
    val isAuthenticated: Boolean,
)

internal class AnimeDetailsExtrasCoordinator(
    private val fetchRecommendations: suspend (animeId: Long) -> List<Anime>,
    private val fetchRatingSummary: suspend (animeId: Long) -> AnimeRatingSummary,
    private val resolveEffectiveRating: suspend (
        animeId: Long,
        remoteRating: Int?,
        trustRemote: Boolean,
    ) -> Int?,
) {
    suspend fun similar(animeId: Long) = loadSimilarTitles(animeId, fetchRecommendations)

    suspend fun load(request: AnimeDetailsExtrasLoadRequest): AnimeDetailsExtras = coroutineScope {
        // Independent, optional sections share the route's cancellation and publish once.
        val recommendations = async { similar(request.animeId) }
        val summary = async {
            bestEffort(AnimeRatingSummary()) { fetchRatingSummary(request.animeId) }
        }.await()
        val matchingDetails = request.details?.takeIf { it.id == request.animeId }
        val currentUserRating = matchingDetails
            ?.let { details ->
                resolveEffectiveRating(
                    request.animeId,
                    details.userRating,
                    false, // Details is a captured snapshot; only the active account overlay is current.
                )
            }
            ?.takeIf { it in 1..10 }
        val rating = summary.copy(userRating = currentUserRating)
        AnimeDetailsExtras(
            similar = recommendations.await(),
            rating = rating,
        )
    }

    private suspend fun <T> bestEffort(default: T, block: suspend () -> T): T {
        return try {
            block()
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
            default
        }
    }
}

// AnimeDetailsLoadCoordinator
internal class AnimeDetailsLoadCoordinator(
    private val fetchAnimeWithVideos: suspend (Long) -> RepositoryContent<Pair<AnimeDetails, List<VideoVariant>>>,
    private val fetchAnimeWithVideosByAlias: suspend (String) -> RepositoryContent<Pair<AnimeDetails, List<VideoVariant>>>,
    private val resolveEffectiveRating: suspend (
        animeId: Long,
        remoteRating: Int?,
        trustRemote: Boolean,
    ) -> Int?,
    private val saveAnimeSummary: (Anime) -> Unit,
    private val readPlaybackSelection: (Long) -> PlaybackSelection? = { null },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val fetchOfflineAnimeWithVideos: suspend (Long) -> RepositoryContent<Pair<AnimeDetails, List<VideoVariant>>> = {
        error("Offline content loader is not configured")
    },
) {
    suspend fun load(
        animeId: Long,
        animeAlias: String? = null,
        offlineOnly: Boolean = false,
        isAuthenticated: () -> Boolean,
    ): LoadedAnimeDetails {
        val loaded = withContext(ioDispatcher) {
            val content = if (offlineOnly) {
                fetchOfflineAnimeWithVideos(animeId)
            } else if (animeAlias.isNullOrBlank()) {
                fetchAnimeWithVideos(animeId)
            } else {
                fetchAnimeWithVideosByAlias(animeAlias)
            }
            val (details, videos) = content.value
            val offlineMode = offlineOnly || content.offlineFallback
            val playbackSelection = readPlaybackSelection(details.id)
            val initialVideoSelection = selectInitialVideoSelection(
                videos = videos,
                offlineMode = offlineMode,
                playbackSelection = playbackSelection,
            )
            LoadedAnimeDetails(
                details = details,
                videos = videos,
                offlineMode = offlineMode,
                selectedVideoGroup = initialVideoSelection.groupKey,
                restoredVideoGroup = initialVideoSelection.restoredGroupKey,
                cacheAfterLoad = content.cacheAfterLoad,
            )
        }
        val effectiveRating = resolveEffectiveRating(
            loaded.details.id,
            loaded.details.userRating,
            isAuthenticated() && !loaded.offlineMode,
        )
        return loaded.copy(details = loaded.details.copy(userRating = effectiveRating))
    }

    suspend fun cache(loaded: LoadedAnimeDetails) = withContext(ioDispatcher) {
        // Cache failures must not undo a successfully displayed response or cancel the UI scope.
        for (save in listOf<() -> Unit>(
            { loaded.cacheAfterLoad?.invoke() },
            { saveAnimeSummary(loaded.details.toAnimeSummary()) },
        )) {
            try { save() } catch (error: Exception) {
                if (error is CancellationException) throw error
            }
        }
    }
}

internal fun YummyDroidUiState.withLoadedAnimeDetails(
    animeId: Long,
    loaded: LoadedAnimeDetails,
): YummyDroidUiState {
    if ((route as? AppRoute.Details)?.animeId != animeId) return this
    val targetRoute = AppRoute.Details(loaded.details.id)
    val returning = navigationBackStack.lastOrNull()?.takeIf { animeId == 0L && it.route == targetRoute }
    val backStack = if (returning != null) {
        navigationBackStack.dropLast(1)
    } else {
        navigationBackStack
    }
    val context = contentContext()
    val access = context.titleAccess(loaded.details.id, loaded.offlineMode, savedTitleId)
    val title = loaded.forTitleAccess(access)
    val selection = InitialVideoSelection(loaded.selectedVideoGroup, loaded.restoredVideoGroup)
    return copy(
        route = targetRoute,
        titleVisit = when {
            returning != null -> returning.titleVisit
            animeId == targetRoute.animeId -> titleVisit
            else -> backStack.nextTitleVisit(targetRoute.animeId)
        },
        navigationBackStack = backStack,
        details = LoadState.Ready(title.details),
        detailsContentContext = context,
        videos = LoadState.Ready(title.videos),
        savedTitleId = access.localTitleId,
        selectedVideoGroup = selection.withHistory(title.videos, playbackProgress, access.offlineOnly),
        detailsExtras = if (access.offlineOnly) LoadState.Ready(AnimeDetailsExtras()) else detailsExtras,
        animeMark = if (access.offlineOnly) LoadState.Ready(null) else animeMark,
    ).withOfflineDetailsState()
}

internal fun YummyDroidUiState.withLoadedAnimeDetailsExtras(
    animeId: Long,
    loaded: AnimeDetailsExtras,
): YummyDroidUiState {
    if (!isShowingDetailsAnime(animeId)) return this
    return copy(detailsExtras = LoadState.Ready(loaded))
}

internal fun YummyDroidUiState.withFailedAnimeDetails(
    animeId: Long,
    offlineUnavailable: Boolean,
    errorMessage: String,
): YummyDroidUiState {
    if (route != AppRoute.Details(animeId)) return this
    return copy(
        details = LoadState.Error(errorMessage),
        videos = LoadState.Error(errorMessage),
        detailsExtras = if (offlineUnavailable) LoadState.Ready(AnimeDetailsExtras()) else LoadState.Error(errorMessage),
        animeMark = LoadState.Ready(null),
        playbackProgress = null,
        playbackHistoryLoading = false,
    )
}

// AnimeMarkCoordinator
internal class AnimeMarkCoordinator(
    private val scope: CoroutineScope,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    marks: TitleMarkActions,
    private val authenticatedDetailsAnimeId: () -> Long?,
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val cacheDetailsRouteState: (Long) -> Unit,
    private val onMutationFailure: (String) -> Unit,
    private val onAutoMarkFailure: (Throwable) -> Unit,
    invalidateDetailsRouteState: (Long) -> Unit = {},
    private val onMarkChanged: (Long, Long, LoadState<UserAnimeMark?>, LoadState<UserAnimeMark?>) -> Unit = { _, _, _, _ -> },
    deferFailure: (Long, OfflineAccountAction, Throwable?) -> Boolean = { _, _, _ -> false },
) {
    private val controller = ClientTitleMarkController(
        actions = marks,
        currentOwner = { currentState().auth.profile?.id },
        online = { !currentState().forcedOfflineMode },
        errorMessage = { it.userMessage() },
        initial = { animeId ->
            val state = currentState()
            if (state.details.readyDataOrNull()?.id == animeId) state.animeMark else LoadState.Loading
        },
        invalidate = invalidateDetailsRouteState,
        defer = { profileId, animeId, intent, cause ->
            deferFailure(profileId, intent.offlineAction(animeId), cause)
        },
        publish = ::applyMark,
    )

    fun hasPendingMutation(animeId: Long) = controller.hasPendingMutation(animeId)
    suspend fun awaitPendingMutations() = controller.awaitPendingMutations()
    fun acceptExternalMark(profileId: Long, animeId: Long, mark: UserAnimeMark) =
        controller.acceptExternalMark(profileId, animeId, mark)
    fun reconcileIndex(profileId: Long, marks: Map<Long, UserAnimeMark>, newer: Set<Long>) =
        controller.reconcileIndex(profileId, marks, newer)
    fun clear() = controller.clear()
    fun cancelLoad() = controller.cancelLoad()

    // Resolve the tap against the visible projection before another input event can arrive.
    private fun submit(action: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { action() }
    }

    fun load(animeId: Long) = submit {
        if (currentState().offlineTitleMode) return@submit
        if (!controller.load(animeId)) {
            updateState { state ->
                if ((state.route as? AppRoute.Details)?.animeId == animeId) state.copy(animeMark = LoadState.Ready(null))
                else state
            }
        }
    }

    fun selectListMark(mark: UserAnimeListMark?) {
        if (currentState().offlineTitleMode) return
        val animeId = authenticatedDetailsAnimeId() ?: return
        submit { controller.select(animeId, MarkIntent.ListMark(mark)) }
    }

    fun toggleFavorite() {
        if (currentState().offlineTitleMode) return
        val animeId = authenticatedDetailsAnimeId() ?: return
        submit { controller.toggleFavorite(animeId) }
    }

    fun maybeMarkWatching(video: VideoVariant) {
        scheduleAutoSetListMark(video, currentState(), completed = false)
    }

    fun maybeMarkWatchedOnCompletion(video: VideoVariant, state: YummyDroidUiState) {
        scheduleAutoSetListMark(video, state, completed = true)
    }

    private fun scheduleAutoSetListMark(video: VideoVariant, state: YummyDroidUiState, completed: Boolean) {
        val current = currentState()
        if (state.contentContext() != current.contentContext()) return
        val intent = automaticPlaybackMark(
            settings = current.settings,
            video = video,
            details = state.details.readyDataOrNull(),
            videos = state.videos.readyListOrEmpty(),
            completed = completed,
            authenticated = current.auth.profile != null,
            online = !current.offlineTitleMode && !state.offlineTitleMode,
            edits = current.accountEdits,
        ) ?: return
        submit { controller.automatic(video.animeId, intent) }
    }

    private fun applyMark(update: ClientTitleMarkUpdate<Long>) {
        val profileId = update.owner
        val animeId = update.animeId
        if (update.phase == ClientTitleMarkPhase.Loading) {
            updateState { if (it.acceptsAnimeMarkLoad(animeId, profileId)) it.copy(animeMark = LoadState.Loading) else it }
            return
        }
        if (update.updatesCards) onMarkChanged(profileId, animeId, update.projected, update.confirmed)
        var accepted = false
        updateState { state ->
            if (state.acceptsAnimeMarkUpdate(animeId, profileId)) {
                accepted = true
                state.copy(animeMark = update.projected)
            } else state
        }
        if (accepted) cacheDetailsRouteState(animeId)
        handleMarkFailure(update, accepted)
    }

    private fun handleMarkFailure(update: ClientTitleMarkUpdate<Long>, accepted: Boolean) {
        val failure = update.failure ?: return
        when {
            update.phase == ClientTitleMarkPhase.Loaded -> return
            update.automatic -> onAutoMarkFailure(failure)
            !accepted -> return
            update.requestVerification(requestCaptchaRetry) -> return
            else -> {
                val cause = if (failure is CommittedMutationRefreshException) failure.cause ?: failure else failure
                onMutationFailure(cause.userMessage())
            }
        }
    }
}

private fun YummyDroidUiState.acceptsAnimeMarkLoad(animeId: Long, profileId: Long) =
    (route as? AppRoute.Details)?.animeId == animeId && auth.profile?.id == profileId

private fun YummyDroidUiState.acceptsAnimeMarkUpdate(animeId: Long, profileId: Long): Boolean {
    return !offlineTitleMode && auth.profile?.id == profileId && isShowingDetailsAnime(animeId)
}

private fun YummyDroidUiState.isShowingDetailsAnime(animeId: Long): Boolean {
    return when (val active = route) {
        is AppRoute.Details -> active.animeId == animeId
        is AppRoute.Player -> active.video.animeId == animeId && details.readyDataOrNull()?.id == animeId
        else -> false
    }
}

// AnimeRatingState
internal fun YummyDroidUiState.withOptimisticAnimeRating(
    animeId: Long,
    rating: Int?,
): YummyDroidUiState {
    if (!acceptsAnimeRatingUpdate(animeId)) return this
    val extras = detailsExtras.readyDataOrNull()
    return copy(
        details = details.withAnimeUserRating(animeId, rating),
        detailsExtras = if (extras != null) {
            LoadState.Ready(extras.copy(rating = extras.rating.copy(userRating = rating)))
        } else {
            detailsExtras
        },
    )
}

internal fun YummyDroidUiState.withConfirmedAnimeRating(
    animeId: Long,
    update: AnimeRatingUpdate,
): YummyDroidUiState {
    if (!acceptsAnimeRatingUpdate(animeId)) return this
    val extras = detailsExtras.readyDataOrNull()
    return copy(
        details = details.withAnimeUserRating(animeId, update.userRating),
        detailsExtras = LoadState.Ready(
            extras?.copy(rating = update.summary) ?: AnimeDetailsExtras(rating = update.summary),
        ),
    )
}

internal fun YummyDroidUiState.withRestoredAnimeRating(
    animeId: Long,
    previousDetails: LoadState<AnimeDetails>,
    previousExtras: LoadState<AnimeDetailsExtras>,
): YummyDroidUiState {
    if (!acceptsAnimeRatingUpdate(animeId)) return this
    return copy(
        details = previousDetails,
        detailsExtras = previousExtras,
    )
}

private fun YummyDroidUiState.acceptsAnimeRatingUpdate(animeId: Long): Boolean {
    val detailsRoute = route as? AppRoute.Details
    if (detailsRoute != null) return detailsRoute.animeId == animeId
    return details.readyDataOrNull()?.id == animeId
}

private fun LoadState<AnimeDetails>.withAnimeUserRating(
    animeId: Long,
    rating: Int?,
): LoadState<AnimeDetails> {
    val current = readyDataOrNull()?.takeIf { it.id == animeId } ?: return this
    return LoadState.Ready(current.copy(userRating = rating))
}

// AnimeCommentSubmissionCoordinator
internal class AnimeCommentSubmissionCoordinator(
    private val scope: CoroutineScope,
    private val operations: SerialStateOperationCoordinator,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val send: suspend (profileId: Long, animeId: Long, text: String) -> AnimeComment?,
    private val onSent: (Long, AnimeComment?) -> Unit,
    private val onFailure: (AnimeCommentSubmission, Throwable) -> Unit,
    private val onConfirmed: (AnimeCommentSubmission) -> Unit = {},
) {
    fun submit(animeId: Long, profileId: Long, text: String) {
        val state = currentState()
        if (!state.canSubmitComment(animeId, profileId, text)) return
        val request = AnimeCommentSubmission(animeId, profileId, text.trim())
        updateState { it.copy(commentSubmission = request) }
        operations.launch(scope) {
            try {
                val comment = send(request.profileId, request.animeId, request.text)
                currentCoroutineContext().ensureActive()
                if (currentState().commentSubmission !== request) return@launch
                finish(request, CommentSubmissionStatus.Sent, comment)
                onConfirmed(request)
                if (currentState().acceptsCommentSubmission(animeId, profileId)) onSent(animeId, comment)
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                if (currentState().commentSubmission !== request) return@launch
                finish(request, CommentSubmissionStatus.Failed)
                if (currentState().acceptsCommentSubmission(animeId, profileId)) onFailure(request, failure)
            }
        }.invokeOnCompletion { finish(request, CommentSubmissionStatus.Failed) }
    }

    private fun finish(request: AnimeCommentSubmission, status: CommentSubmissionStatus, created: AnimeComment? = null) {
        updateState { state ->
            if (state.commentSubmission !== request) state
            else state.copy(commentSubmission = request.copy(status = status, created = created))
        }
    }
}

private fun YummyDroidUiState.canSubmitComment(animeId: Long, profileId: Long, text: String) =
    acceptsCommentSubmission(animeId, profileId) && text.isNotBlank() &&
        commentSubmission?.status != CommentSubmissionStatus.Sending

private fun YummyDroidUiState.acceptsCommentSubmission(animeId: Long, profileId: Long): Boolean =
    !offlineTitleMode && auth.profile?.id == profileId && (route as? AppRoute.Details)?.animeId == animeId

internal class PendingAnimeOpenTarget {
    class Entry(val target: AnimeOpenTarget)
    var current: Entry? = null
        private set

    fun begin(target: AnimeOpenTarget) { current = Entry(target) }

    fun aliasFor(animeId: Long, route: AppRoute): String? = current?.target
        ?.takeIf { it.animeId == animeId && (route as? AppRoute.Details)?.animeId == animeId }
        ?.animeAlias

    fun complete(entry: Entry?) {
        if (current === entry) current = null
    }
}

internal class AnimeDetailsStateRuntime(
    private val scope: CoroutineScope,
    private val playbackProgressStorage: PlaybackProgressStorage,
    private val animeDetailsLoadCoordinator: AnimeDetailsLoadCoordinator,
    private val animeDetailsExtrasCoordinator: AnimeDetailsExtrasCoordinator,
    private val animeMarkCoordinator: AnimeMarkCoordinator,
    private val videoSubscriptionStateCoordinator: VideoSubscriptionStateCoordinator,
    private val browseContentCoordinator: BrowseContentCoordinator,
    private val detailsLoadOperations: LatestStateOperationCoordinator,
    private val detailsExtrasOperations: LatestStateOperationCoordinator,
    private val commentMutations: SerialStateOperationCoordinator,
    addComment: suspend (profileId: Long, animeId: Long, text: String) -> AnimeComment?,
    private val cacheMaintenanceOperations: SerialStateOperationCoordinator,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val saveBrowseFilters: (BrowseFilters) -> AppSettings,
    private val detailsRouteCache: ClientTitleCache<DetailsRouteCache>,
    private val cacheCurrentDetailsRouteState: () -> Unit,
    private val cacheDetailsRouteState: (Long) -> Unit,
    private val updateCachedPlaybackProgress: (
        PlaybackProgress,
        List<PlaybackProgress>,
        PlaybackSelection?,
    ) -> Unit,
    private val restoreNavigationEntry: (NavigationEntry, List<NavigationEntry>, Boolean) -> Unit,
    private val authenticatedDetailsAnimeId: () -> Long?,
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val offlineUnavailableMessage: () -> String,
    private val showNotice: (String) -> Unit,
    private val onCommentConfirmed: (AnimeCommentSubmission) -> Unit = {},
) {
    private val pendingOpenTarget = PendingAnimeOpenTarget()
    private val playbackSnapshotLoader = AnimePlaybackSnapshotLoader(playbackProgressStorage)
    private val playbackSnapshotOperations = LatestStateOperationCoordinator()

    fun openTitleCatalog(animeId: Long, filters: BrowseFilters): TitleCatalogTransition? {
        val state = currentState()
        if (state.savedTitleId == animeId) return null
        val transition = state.navigationEntry().enterTitleCatalog(animeId, filters, state.contentContext())
        if (transition == null) {
            if (state.forcedOfflineMode) showNotice(offlineUnavailableMessage())
            return null
        }
        cacheCurrentDetailsRouteState()
        val saved = saveBrowseFilters(transition.destination.filters)
        updateState { it.withCatalogFilters(transition, saved) }
        browseContentCoordinator.ensureLoaded(BrowseSection.Catalog)
        return transition
    }

    fun openAnime(animeId: Long, pushCurrent: Boolean = true, reload: Boolean = false) {
        openAnime(
            target = AnimeOpenTarget(animeId = animeId),
            pushCurrent = pushCurrent,
            reload = reload,
        )
    }

    fun openAnime(target: AnimeOpenTarget, pushCurrent: Boolean = true, reload: Boolean = false) {
        val animeId = target.animeId
        target.savedTitle?.let { requested ->
            val state = currentState()
            val entry = state.offlineEntries.readyDataOrNull()?.firstOrNull { it.anime.id == animeId }
            if (!state.navigationEntry().canOpenSavedTitle(requested, entry?.savedTitle, state.catalogView())) return
        }
        if (currentState().forcedOfflineMode) {
            val offlineEntries = currentState().offlineEntries.readyDataOrNull()
            if (offlineEntries != null && offlineEntries.none { it.anime.id == animeId }) {
                showNotice(offlineUnavailableMessage())
                return
            }
        }
        pendingOpenTarget.begin(target)
        detailsLoadOperations.cancel()
        playbackSnapshotOperations.cancel()
        cacheCurrentDetailsRouteState()
        val cachedRoute = detailsRouteCache.open(target, reload)
        showDetails(animeId, pushCurrent, cachedRoute, target.savedTitle != null)
        if (cachedRoute != null) {
            pendingOpenTarget.complete(pendingOpenTarget.current)
            refreshLocalPlaybackProgressSnapshot(animeId)
            return
        }
        loadAnimeDetails(animeId, target.animeAlias)
    }

    private fun showDetails(animeId: Long, pushCurrent: Boolean, cachedRoute: DetailsRouteCache?, saved: Boolean) {
        updateState { state ->
            val path = state.screenPath().openTitle(animeId, pushCurrent)
            val targetRoute = path.current.route as AppRoute.Details
            val stack = path.parents
            if (cachedRoute != null) {
                return@updateState state.withDetailsRouteCache(targetRoute, stack, cachedRoute, titleVisit = path.current.titleVisit)
            }
            val retainedProgress = state.playbackProgress?.takeIf { it.animeId == animeId }
            val retainedHistory = state.playbackHistory.takeIf { history ->
                history.any { it.animeId == animeId }
            }.orEmpty()
            state.copy(
                navigationBackStack = stack,
                route = targetRoute,
                titleVisit = path.current.titleVisit,
                savedTitleId = animeId.takeIf { saved },
                details = LoadState.Loading,
                videos = LoadState.Loading,
                detailsExtras = LoadState.Loading,
                selectedVideoGroup = null,
                animeMark = LoadState.Loading,
                playbackProgress = retainedProgress,
                playbackHistory = retainedHistory,
                playbackHistoryLoading = !saved && state.shouldAwaitPlaybackHistoryForDetails(
                    animeId = animeId,
                    playbackProgress = retainedProgress,
                    playbackHistory = retainedHistory,
                ),
            )
        }
    }

    fun refreshPlaybackProgressSnapshot(animeId: Long) {
        refreshLocalPlaybackProgressSnapshot(animeId)
    }

    fun loadAnimeDetails(animeId: Long) {
        loadAnimeDetails(animeId, animeAlias = pendingOpenTarget.aliasFor(animeId, currentState().route))
    }

    private fun StateOperationLease.acceptsContext(context: ContentContext) =
        isCurrent && currentState().contentContext() == context

    private fun StateOperationLease.acceptsDetailsResult(context: ContentContext, animeId: Long) =
        acceptsContext(context) && currentState().isShowingDetailsAnime(animeId)

    private fun loadAnimeDetails(animeId: Long, animeAlias: String?) {
        val context = currentState().contentContext()
        val pendingTarget = pendingOpenTarget.current
        val current = currentState()
        if (current.savedTitleId == animeId) {
            loadSavedDetails(current, animeId, pendingTarget)
            return
        }
        detailsLoadOperations.launchLatest(scope) { lease ->
            try {
                loadDetailsAndHistory(animeId, animeAlias, pendingTarget, context, lease)
            } catch (throwable: Throwable) {
                if (throwable is CancellationException) throw throwable
                if (lease.acceptsContext(context)) applyAnimeDetailsLoadFailure(animeId, throwable)
            }
        }
    }

    private suspend fun loadDetailsAndHistory(
        animeId: Long,
        animeAlias: String?,
        pendingTarget: PendingAnimeOpenTarget.Entry?,
        context: ContentContext,
        lease: StateOperationLease,
    ) {
        val subscriptionRevision = videoSubscriptionStateCoordinator.revision
        val loaded = animeDetailsLoadCoordinator.load(animeId, animeAlias, context.offline) {
            context.profileId != null && currentState().contentContext() == context
        }
        if (!lease.acceptsContext(context)) return
        val canonicalAnimeId = loaded.details.id
        publishDetailsSnapshot(animeId, loaded, lease, context, subscriptionRevision)
        if (subscriptionRevision != videoSubscriptionStateCoordinator.revision && lease.acceptsDetailsResult(context, animeId)) {
            // A subscription changed while this response or its history snapshot was in flight.
            loadAnimeDetails(animeId, animeAlias)
            return
        }
        if ((currentState().route as? AppRoute.Details)?.animeId != canonicalAnimeId) return
        cacheMaintenanceOperations.launch(scope) { animeDetailsLoadCoordinator.cache(loaded) }
        pendingOpenTarget.complete(pendingTarget)
        cacheDetailsRouteState(canonicalAnimeId)
        reconcileOnlineDetails(canonicalAnimeId)
    }

    private fun loadSavedDetails(current: YummyDroidUiState, animeId: Long, pendingTarget: PendingAnimeOpenTarget.Entry?) {
        val entry = current.offlineEntries.readyDataOrNull()?.firstOrNull { it.anime.id == animeId }
        pendingOpenTarget.complete(pendingTarget)
        if (entry == null || entry.downloadedVariants.isEmpty()) {
            applyAnimeDetailsLoadFailure(animeId, IllegalStateException(offlineUnavailableMessage()))
            return
        }
        val local = entry.savedTitle.prepareSavedTitle(entry.details)
        updateState { state ->
            state.withLoadedAnimeDetails(animeId, local).copy(playbackHistoryLoading = false)
        }
        reconcileOnlineDetails(animeId)
        refreshLocalPlaybackProgressSnapshot(animeId)
    }

    private suspend fun publishDetailsSnapshot(
        animeId: Long,
        loaded: LoadedAnimeDetails,
        lease: StateOperationLease,
        context: ContentContext,
        subscriptionRevision: Long,
    ) {
        playbackSnapshotLoader.publish(
            loaded.details.id,
            isCurrent = {
                lease.acceptsContext(context) &&
                    subscriptionRevision == videoSubscriptionStateCoordinator.revision &&
                    currentState().route == AppRoute.Details(animeId)
            },
        ) { snapshot ->
            updateState { state ->
                state.copy(playbackProgress = snapshot.progress, playbackHistory = snapshot.history)
                    .withLoadedAnimeDetails(animeId, loaded)
                    .copy(playbackHistoryLoading = false)
            }
        }
    }

    private fun reconcileOnlineDetails(animeId: Long) {
        if (currentState().offlineTitleMode) {
            animeMarkCoordinator.cancelLoad()
            detailsExtrasOperations.cancel()
        } else {
            animeMarkCoordinator.load(animeId)
            loadAnimeExtras(animeId)
        }
    }

    fun selectVideoGroup(groupKey: String) {
        updateState { it.copy(selectedVideoGroup = groupKey) }
        cacheCurrentDetailsRouteState()
    }

    fun retrySimilarTitles() {
        val state = currentState()
        val animeId = (state.route as? AppRoute.Details)?.animeId ?: return
        val extras = state.detailsExtras.readyDataOrNull() ?: return
        if (state.offlineTitleMode || extras.similar?.failed != true) return
        val context = state.contentContext()
        updateState { it.copy(detailsExtras = LoadState.Ready(extras.copy(similar = null))) }
        detailsExtrasOperations.launchLatest(scope) { lease ->
            val result = animeDetailsExtrasCoordinator.similar(animeId)
            if (!lease.acceptsDetailsResult(context, animeId)) return@launchLatest
            updateState { current ->
                val latest = current.detailsExtras.readyDataOrNull() ?: return@updateState current
                current.withLoadedAnimeDetailsExtras(animeId, latest.copy(similar = result))
            }
            cacheDetailsRouteState(animeId)
        }
    }

    fun loadAnimeExtras(animeId: Long) {
        if (currentState().offlineTitleMode) {
            detailsExtrasOperations.cancel()
            updateState { it.copy(detailsExtras = LoadState.Ready(AnimeDetailsExtras())) }
            return
        }
        val stateSnapshot = currentState()
        val context = stateSnapshot.contentContext()
        val request = AnimeDetailsExtrasLoadRequest(
            animeId = animeId,
            details = stateSnapshot.details.readyDataOrNull(),
            isAuthenticated = stateSnapshot.auth.profile != null,
        )
        updateState { it.copy(detailsExtras = LoadState.Loading) }
        detailsExtrasOperations.launchLatest(scope) { lease ->
            try {
                val loaded = animeDetailsExtrasCoordinator.load(request)
                if (!lease.acceptsDetailsResult(context, animeId)) return@launchLatest
                updateState { state -> state.withLoadedAnimeDetailsExtras(animeId, loaded) }
                cacheDetailsRouteState(animeId)
            } catch (throwable: Throwable) {
                if (throwable is CancellationException) throw throwable
                if (!lease.acceptsDetailsResult(context, animeId)) return@launchLatest
                updateState { state ->
                    if (state.isShowingDetailsAnime(animeId)) {
                        state.copy(detailsExtras = LoadState.Error(throwable.userMessage()))
                    } else {
                        state
                    }
                }
            }
        }
    }

    private val commentSubmissionCoordinator = AnimeCommentSubmissionCoordinator(
        scope = scope,
        operations = commentMutations,
        currentState = currentState,
        updateState = updateState,
        send = addComment,
        onSent = { animeId, comment ->
            updateState { state -> state.withPostedComment(animeId, comment) }
            cacheDetailsRouteState(animeId)
        },
        onFailure = ::handleCommentSubmissionFailure,
        onConfirmed = onCommentConfirmed,
    )

    fun addAnimeComment(text: String) {
        val animeId = authenticatedDetailsAnimeId() ?: return
        val profileId = currentState().auth.profile?.id ?: return
        commentSubmissionCoordinator.submit(animeId, profileId, text)
    }

    private fun handleCommentSubmissionFailure(request: AnimeCommentSubmission, failure: Throwable) {
        if (!requestCaptchaRetry(failure) {
                commentSubmissionCoordinator.submit(request.animeId, request.profileId, request.text)
            }
        ) showNotice(failure.userMessage())
    }

    private fun refreshLocalPlaybackProgressSnapshot(animeId: Long) {
        if (animeId <= 0L) return
        val context = currentState().contentContext()
        val groupAtRefreshStart = currentState().selectedVideoGroup
        playbackSnapshotOperations.launchLatest(scope) { lease ->
            playbackSnapshotLoader.publish(
                animeId,
                isCurrent = { lease.isCurrent && currentState().contentContext() == context },
            ) { snapshot ->
                snapshot.progress?.let { updateCachedPlaybackProgress(it, snapshot.history, snapshot.selection) }
                updateState { state ->
                    state.withRefreshedPlaybackHistory(
                        animeId, snapshot.progress, snapshot.history, snapshot.selection, groupAtRefreshStart,
                    )
                }
            }
        }
    }

    private fun applyAnimeDetailsLoadFailure(animeId: Long, throwable: Throwable) {
        val failedState = currentState()
        val offline = failedState.offlineTitleMode || throwable is OfflineTitleUnavailableException
        when (val plan = failedState.screenPath().titleLoadFailure(animeId, throwable, offline)) {
            TitleLoadFailure.Ignore -> Unit
            is TitleLoadFailure.RestorePrevious -> {
                restoreNavigationEntry(plan.entry, plan.remainingBackStack, true)
                showNotice(offlineUnavailableMessage())
            }
            is TitleLoadFailure.Retry -> {
                val message = if (plan.offlineUnavailable) offlineUnavailableMessage() else throwable.userMessage()
                updateState { it.withFailedAnimeDetails(animeId, plan.offlineUnavailable, message) }
            }
        }
    }

}

internal class AnimeRatingStateRuntime(
    private val scope: CoroutineScope,
    private val coordinator: AnimeRatingCoordinator,
    private val deferFailure: (Long, OfflineAccountAction, Throwable) -> Boolean = { _, _, _ -> false },
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val authenticatedDetailsAnimeId: () -> Long?,
    private val cacheDetailsRouteState: (Long) -> Unit,
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val showErrorNotice: (String) -> Unit,
    private val invalidateDetailsRouteState: (Long) -> Unit = {},
) {
    private val mutations = SerialStateOperationCoordinator()

    suspend fun awaitPendingMutations() = mutations.awaitPending()

    fun cancel() {
        mutations.cancel()
    }

    fun setRating(rating: Int?) {
        if (currentState().offlineTitleMode) return
        val animeId = authenticatedDetailsAnimeId() ?: return
        val operationState = currentState()
        val profileId = operationState.auth.profile?.id ?: return
        val stagedRating = coordinator.stage(animeId, rating)
        updateState { state ->
            state.withOptimisticAnimeRating(animeId, stagedRating.optimisticRating)
        }
        invalidateDetailsRouteState(animeId)
        mutations.launch(scope) {
            coordinator.deliver(
                stagedRating,
                active = { acceptsResult(animeId, profileId, stagedRating) },
                onSuccess = { update ->
                    invalidateDetailsRouteState(animeId)
                    updateState { state -> state.withConfirmedAnimeRating(animeId, update) }
                    cacheDetailsRouteState(animeId)
                },
                onFailure = { throwable, confirmed ->
                    invalidateDetailsRouteState(animeId)
                    updateState { state -> state.withOptimisticAnimeRating(animeId, confirmed) }
                    cacheDetailsRouteState(animeId)
                    if (throwable is CommittedMutationRefreshException ||
                        !deferFailure(profileId, OfflineAccountAction.Rating(animeId, rating), throwable)
                    ) reportRatingFailure(throwable, stagedRating, profileId)
                },
            )
        }
    }

    private fun reportRatingFailure(failure: Throwable, rating: StagedAnimeRating, profileId: Long) {
        val animeId = rating.animeId
        if ((currentState().route as? AppRoute.Details)?.animeId != animeId) return
        if (failure is CaptchaRequiredException) {
            requestCaptchaRetry(failure) {
                if (acceptsResult(animeId, profileId, rating) &&
                    (currentState().route as? AppRoute.Details)?.animeId == animeId) setRating(rating.requestedRating)
            }
        } else {
            showErrorNotice(failure.userMessage())
        }
    }

    private fun acceptsResult(
        animeId: Long,
        profileId: Long,
        stagedRating: StagedAnimeRating,
    ): Boolean {
        val current = currentState()
        return coordinator.isCurrent(stagedRating) &&
            current.auth.profile?.id == profileId
    }
}
