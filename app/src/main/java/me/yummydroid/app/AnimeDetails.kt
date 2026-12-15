package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.isFullyReleased
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.siteDefaultVideo
import me.yummydroid.app.data.toAnimeSummary

// AnimeCommentsState
internal fun AnimeDetailsExtras.withAnimeCommentsLoading(): AnimeDetailsExtras {
    return copy(
        commentsPaging = commentsPaging.copy(
            isLoadingMore = true,
            error = null,
        ),
    )
}

internal fun AnimeDetailsExtras.withLoadedAnimeComments(
    incoming: List<AnimeComment>,
    pageSize: Int,
): AnimeDetailsExtras {
    val previousComments = comments
    val mergedComments = (previousComments + incoming).distinctBy(AnimeComment::id)
    return copy(
        comments = mergedComments,
        commentsPaging = PagingUiState(
            isLoadingMore = false,
            canLoadMore = incoming.size >= pageSize && mergedComments.size > previousComments.size,
        ),
    )
}

internal fun AnimeDetailsExtras.withAnimeCommentsFailure(error: String): AnimeDetailsExtras {
    return copy(
        commentsPaging = commentsPaging.copy(
            isLoadingMore = false,
            error = error,
        ),
    )
}

internal fun AnimeDetailsExtras.withAddedAnimeComment(comment: AnimeComment): AnimeDetailsExtras {
    return copy(comments = (listOf(comment) + comments).distinctBy(AnimeComment::id))
}

// AnimeDetailsExtrasCoordinator
internal data class AnimeDetailsExtrasLoadRequest(
    val animeId: Long,
    val details: AnimeDetails?,
    val isAuthenticated: Boolean,
)

internal class AnimeDetailsExtrasCoordinator(
    private val fetchComments: suspend (animeId: Long, offset: Int, limit: Int) -> List<AnimeComment>,
    private val fetchRecommendations: suspend (animeId: Long) -> List<Anime>,
    private val fetchRatingSummary: suspend (animeId: Long) -> AnimeRatingSummary,
    private val resolveEffectiveRating: suspend (
        animeId: Long,
        remoteRating: Int?,
        trustRemote: Boolean,
    ) -> Int?,
    private val addComment: suspend (animeId: Long, text: String) -> AnimeComment?,
    private val commentsPageSize: Int = DEFAULT_COMMENTS_PAGE_SIZE,
) {
    suspend fun load(request: AnimeDetailsExtrasLoadRequest): AnimeDetailsExtras {
        val comments = bestEffort(emptyList<AnimeComment>()) {
            fetchComments(request.animeId, 0, commentsPageSize)
        }
        val recommendations = bestEffort(emptyList<Anime>()) {
            fetchRecommendations(request.animeId)
        }
        val summary = bestEffort(AnimeRatingSummary()) { fetchRatingSummary(request.animeId) }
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
        return AnimeDetailsExtras(
            recommendations = recommendations,
            rating = rating,
        ).withLoadedAnimeComments(comments, commentsPageSize)
    }

    suspend fun loadCommentsPage(animeId: Long, offset: Int): List<AnimeComment> {
        return fetchComments(animeId, offset, commentsPageSize)
    }

    suspend fun submitComment(animeId: Long, text: String): AnimeComment? {
        return addComment(animeId, text)
    }

    fun mergeCommentsPage(
        current: AnimeDetailsExtras,
        incoming: List<AnimeComment>,
    ): AnimeDetailsExtras {
        return current.withLoadedAnimeComments(incoming, commentsPageSize)
    }

    private suspend fun <T> bestEffort(default: T, block: suspend () -> T): T {
        return try {
            block()
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
            default
        }
    }

    private companion object {
        const val DEFAULT_COMMENTS_PAGE_SIZE = 20
    }
}

// AnimeDetailsLoadCoordinator
internal data class LoadedAnimeDetails(
    val details: AnimeDetails,
    val videos: List<VideoVariant>,
    val offlineMode: Boolean,
    val selectedVideoGroup: String?,
    val restoredVideoGroup: String? = null,
    val cacheAfterLoad: (() -> Unit)? = null,
)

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

internal fun selectInitialVideoGroup(
    videos: List<VideoVariant>,
    offlineMode: Boolean,
    playbackSelection: PlaybackSelection? = null,
): String? = selectInitialVideoSelection(videos, offlineMode, playbackSelection).groupKey

private data class InitialVideoSelection(
    val groupKey: String?,
    val restoredGroupKey: String?,
)

private fun selectInitialVideoSelection(
    videos: List<VideoVariant>,
    offlineMode: Boolean,
    playbackSelection: PlaybackSelection?,
): InitialVideoSelection {
    val playableVideos = if (offlineMode) {
        videos.filter(VideoVariant::isOfflineAvailable)
    } else {
        videos
    }
    playableVideos.preferredPlaybackSelection(playbackSelection)?.groupKey?.let { restoredGroup ->
        return InitialVideoSelection(groupKey = restoredGroup, restoredGroupKey = restoredGroup)
    }
    playableVideos.siteDefaultVideo()?.groupKey?.let { defaultGroup ->
        return InitialVideoSelection(groupKey = defaultGroup, restoredGroupKey = null)
    }
    return InitialVideoSelection(groupKey = null, restoredGroupKey = null)
}

internal fun List<VideoVariant>.preferredPlaybackSelection(selection: PlaybackSelection?): VideoVariant? {
    val preferred = selection ?: return null
    val voiceCandidates = if (preferred.voiceKey.isBlank()) {
        this
    } else {
        filter { it.matchingVoiceKey == preferred.voiceKey }
    }
    if (voiceCandidates.isEmpty()) return null
    return voiceCandidates.firstOrNull { it.matchesSourceSelectionKey(preferred.sourceKey) }
        ?: voiceCandidates.firstOrNull { it.groupKey == preferred.groupKey }
        ?: voiceCandidates.siteDefaultVideo()
}

internal fun resolveSelectedPlaybackGroup(
    videos: List<VideoVariant>,
    playbackSelection: PlaybackSelection?,
    progressGroupKey: String?,
    currentGroupKey: String?,
    groupAtRefreshStart: String? = currentGroupKey,
    offlineMode: Boolean = false,
): String? {
    val playableVideos = if (offlineMode) videos.filter(VideoVariant::isOfflineAvailable) else videos
    fun String?.validGroup(): String? = takeIf { key ->
        !key.isNullOrBlank() && playableVideos.any { it.groupKey == key }
    }

    val currentGroup = currentGroupKey.validGroup()
    val changedDuringRefresh = currentGroup?.takeIf { it != groupAtRefreshStart }
    return changedDuringRefresh
        ?: playableVideos.preferredPlaybackSelection(playbackSelection)?.groupKey
        ?: videos.automaticGroupForVoice(progressGroupKey, offlineMode)
        ?: videos.automaticGroupForVoice(currentGroup, offlineMode)
}

private fun List<VideoVariant>.automaticGroupForVoice(groupKey: String?, offlineMode: Boolean): String? {
    val previous = firstOrNull { it.groupKey == groupKey } ?: return null
    return filter { it.matchingVoiceKey == previous.matchingVoiceKey && (!offlineMode || it.isOfflineAvailable) }
        .siteDefaultVideo()?.groupKey
}

// AnimeDetailsLoadState
internal sealed interface AnimeDetailsLoadFailurePlan {
    data object Ignore : AnimeDetailsLoadFailurePlan

    data class RestorePrevious(
        val entry: NavigationEntry,
        val remainingBackStack: List<NavigationEntry>,
    ) : AnimeDetailsLoadFailurePlan

    data class Publish(val state: YummyDroidUiState) : AnimeDetailsLoadFailurePlan
}

internal fun YummyDroidUiState.withLoadedAnimeDetails(
    animeId: Long,
    loaded: LoadedAnimeDetails,
): YummyDroidUiState {
    if ((route as? AppRoute.Details)?.animeId != animeId) return this
    val targetRoute = AppRoute.Details(loaded.details.id)
    val backStack = if (animeId == 0L && navigationBackStack.lastOrNull()?.route == targetRoute) {
        navigationBackStack.dropLast(1)
    } else {
        navigationBackStack
    }
    val offline = forcedOfflineMode || loaded.offlineMode
    val progressGroup = playbackProgress
        ?.takeIf { progress -> progress.animeId == loaded.details.id }
        ?.groupKey
        ?.let { loaded.videos.automaticGroupForVoice(it, offline) }
    return copy(
        route = targetRoute,
        navigationBackStack = backStack,
        details = LoadState.Ready(loaded.details),
        detailsContentContext = contentContext().copy(offline = offline),
        videos = LoadState.Ready(loaded.videos),
        forcedOfflineMode = offline,
        selectedVideoGroup = loaded.restoredVideoGroup ?: progressGroup ?: loaded.selectedVideoGroup,
        detailsExtras = if (loaded.offlineMode) LoadState.Ready(AnimeDetailsExtras()) else detailsExtras,
        animeMark = if (loaded.offlineMode) LoadState.Ready(null) else animeMark,
    ).withOfflineDetailsState()
}

internal fun YummyDroidUiState.withLoadedAnimeDetailsExtras(
    animeId: Long,
    loaded: AnimeDetailsExtras,
): YummyDroidUiState {
    if ((route as? AppRoute.Details)?.animeId != animeId) return this
    return copy(detailsExtras = LoadState.Ready(loaded))
}

internal fun animeDetailsLoadFailurePlan(
    state: YummyDroidUiState,
    animeId: Long,
    offlineUnavailable: Boolean,
    errorMessage: String,
): AnimeDetailsLoadFailurePlan {
    if ((state.route as? AppRoute.Details)?.animeId != animeId) {
        return AnimeDetailsLoadFailurePlan.Ignore
    }
    if (offlineUnavailable) {
        val previous = state.navigationBackStack.lastOrNull()
        if (previous != null) {
            return AnimeDetailsLoadFailurePlan.RestorePrevious(
                entry = previous,
                remainingBackStack = state.navigationBackStack.dropLast(1),
            )
        }
        return AnimeDetailsLoadFailurePlan.Publish(
            state.copy(
                details = LoadState.Error(errorMessage),
                videos = LoadState.Error(errorMessage),
                detailsExtras = LoadState.Ready(AnimeDetailsExtras()),
                animeMark = LoadState.Ready(null),
                playbackProgress = null,
            ),
        )
    }
    return AnimeDetailsLoadFailurePlan.Publish(
        state.copy(
            details = LoadState.Error(errorMessage),
            videos = LoadState.Error(errorMessage),
            detailsExtras = LoadState.Error(errorMessage),
            animeMark = LoadState.Ready(null),
            playbackProgress = null,
        ),
    )
}

// AnimeMarkCoordinator
internal class AnimeMarkCoordinator(
    private val scope: CoroutineScope,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val getAnimeMark: suspend (Long) -> UserAnimeMark?,
    private val setAnimeListMark: suspend (Long, UserAnimeListMark) -> UserAnimeMark,
    private val removeAnimeListMark: suspend (Long) -> UserAnimeMark,
    private val setFavorite: suspend (Long, Boolean) -> UserAnimeMark,
    private val authenticatedDetailsAnimeId: () -> Long?,
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val cacheDetailsRouteState: (Long) -> Unit,
    private val onMutationFailure: (String) -> Unit,
    private val onAutoMarkFailure: (Throwable) -> Unit,
    private val invalidateDetailsRouteState: (Long) -> Unit = {},
    private val onMarkChanged: (Long, Long, LoadState<UserAnimeMark?>, LoadState<UserAnimeMark?>) -> Unit = { _, _, _, _ -> },
) {
    // Reads and writes share a FIFO. A later read never suppresses a write settlement.
    private val operations = SerialStateOperationCoordinator()
    private val records = mutableMapOf<Long, MarkRecord>()
    private var accountEpoch = 0L
    private var activeProfileId: Long? = null
    private var mutationSequence = 0L
    private var readRevision = 0L
    private var readAnimeId: Long? = null
    private var activeRead: Job? = null

    private sealed interface MarkIntent {
        fun applyTo(mark: UserAnimeMark): UserAnimeMark
        data class Favorite(val value: Boolean) : MarkIntent {
            override fun applyTo(mark: UserAnimeMark) = mark.copy(isFavorite = value)
        }
        data class ListMark(val value: UserAnimeListMark?, val preserveWatched: Boolean = false) : MarkIntent {
            override fun applyTo(mark: UserAnimeMark) =
                if (preserveWatched && mark.list == UserAnimeListMark.Watched) mark else mark.copy(list = value)
        }
    }

    private data class MarkTarget(val animeId: Long, val profileId: Long, val epoch: Long)
    private data class PendingMutation(val id: Long, val intent: MarkIntent, val automatic: Boolean)
    private class MarkRecord(var confirmed: LoadState<UserAnimeMark?>) {
        val pending = mutableListOf<PendingMutation>()
        fun projected(): LoadState<UserAnimeMark?> = if (pending.isEmpty()) confirmed else
            LoadState.Ready(pending.fold(confirmed.readyDataOrNull() ?: UserAnimeMark()) { mark, command ->
                command.intent.applyTo(mark)
            })
    }

    fun hasPendingMutation(animeId: Long) = records[animeId]?.pending?.isNotEmpty() == true

    fun load(animeId: Long) {
        cancelLoad()
        val state = currentState()
        val profileId = state.auth.profile?.id
        if (state.forcedOfflineMode || profileId == null) {
            clearVisibleMark(animeId)
            return
        }
        val epoch = ensureProfile(profileId)
        val record = recordFor(animeId)
        val revision = readRevision
        readAnimeId = animeId
        updateState { if (it.acceptsAnimeMarkLoad(animeId, profileId)) it.copy(animeMark = LoadState.Loading) else it }
        val target = MarkTarget(animeId, profileId, epoch)
        operations.launch(scope) {
            if (!target.acceptsRead(revision)) return@launch
            try {
                val confirmed = readConfirmedMark(animeId) ?: return@launch
                if (target.acceptsRead(revision)) {
                    record.confirmed = confirmed
                    publish(animeId, profileId, record)
                }
            } finally {
                if (revision == readRevision && readAnimeId == animeId) readAnimeId = null
            }
        }
    }

    private fun clearVisibleMark(animeId: Long) {
        updateState { state ->
            if ((state.route as? AppRoute.Details)?.animeId == animeId) state.copy(animeMark = LoadState.Ready(null)) else state
        }
    }

    private suspend fun readConfirmedMark(animeId: Long): LoadState<UserAnimeMark?>? = try {
        LoadState.Ready(readMark(animeId))
    } catch (cancelled: CancellationException) {
        currentCoroutineContext().ensureActive()
        null
    } catch (failure: Throwable) {
        LoadState.Error(failure.userMessage())
    }

    private suspend fun readMark(animeId: Long): UserAnimeMark? = supervisorScope {
        val request = async(start = CoroutineStart.LAZY) { getAnimeMark(animeId) }
        activeRead = request
        request.start()
        try { request.await() } finally { if (activeRead === request) activeRead = null }
    }

    fun cancelLoad() {
        readRevision += 1
        readAnimeId = null
        activeRead?.cancel()
        activeRead = null
    }
    fun clear() {
        accountEpoch += 1
        activeProfileId = null
        cancelLoad()
        operations.cancel()
        val ids = records.keys.toList()
        records.clear()
        ids.forEach(invalidateDetailsRouteState)
    }
    private fun ensureProfile(profileId: Long): Long {
        if (activeProfileId != profileId) { clear(); activeProfileId = profileId }
        return accountEpoch
    }
    private fun isCurrentAccount(profileId: Long, epoch: Long) = accountEpoch == epoch &&
        activeProfileId == profileId && currentState().auth.profile?.id == profileId
    private fun MarkTarget.acceptsRead(revision: Long) =
        isCurrentAccount(profileId, epoch) && !currentState().forcedOfflineMode &&
            revision == readRevision && readAnimeId == animeId
    private fun recordFor(animeId: Long) = records.getOrPut(animeId) {
        val state = currentState()
        MarkRecord(if (state.details.readyDataOrNull()?.id == animeId) state.animeMark else LoadState.Loading)
    }

    fun toggleListMark(mark: UserAnimeListMark) {
        val animeId = authenticatedDetailsAnimeId() ?: return
        val state = currentState()
        val profileId = state.auth.profile?.id ?: return
        if (state.forcedOfflineMode) return
        val epoch = ensureProfile(profileId)
        val current = recordFor(animeId).projected().readyDataOrNull() ?: UserAnimeMark()
        enqueueMutation(MarkTarget(animeId, profileId, epoch), MarkIntent.ListMark(if (current.list == mark) null else mark), false)
    }
    fun toggleFavorite() {
        val animeId = authenticatedDetailsAnimeId() ?: return
        val state = currentState()
        val profileId = state.auth.profile?.id ?: return
        if (state.forcedOfflineMode) return
        val epoch = ensureProfile(profileId)
        val current = recordFor(animeId).projected().readyDataOrNull() ?: UserAnimeMark()
        enqueueMutation(MarkTarget(animeId, profileId, epoch), MarkIntent.Favorite(!current.isFavorite), false)
    }
    fun maybeMarkWatching(video: VideoVariant) {
        val state = currentState()
        if (state.forcedOfflineMode || !state.settings.autoMarkWatchingOnPlayback || state.auth.profile == null) return
        val current = state.animeMark.readyDataOrNull()?.takeIf { state.details.readyDataOrNull()?.id == video.animeId }
        if (current.alreadyHas(UserAnimeListMark.Watching, true)) return
        scheduleAutoSetListMark(video.animeId, UserAnimeListMark.Watching, true)
    }
    fun maybeMarkWatchedOnCompletion(video: VideoVariant, state: YummyDroidUiState) {
        val details = state.details.readyDataOrNull()?.takeIf { it.id == video.animeId } ?: return
        if (state.forcedOfflineMode || !state.settings.autoMarkWatchedOnCompletedFinalEpisode || state.auth.profile == null) return
        if (!details.isFullyReleased() || !video.isFinalEpisodeFor(details, state.videos.readyListOrEmpty())) return
        scheduleAutoSetListMark(video.animeId, UserAnimeListMark.Watched)
    }
    private fun scheduleAutoSetListMark(animeId: Long, mark: UserAnimeListMark, preserveWatched: Boolean = false) {
        val state = currentState()
        val profileId = state.auth.profile?.id ?: return
        if (state.forcedOfflineMode) return
        enqueueMutation(MarkTarget(animeId, profileId, ensureProfile(profileId)), MarkIntent.ListMark(mark, preserveWatched), true)
    }
    private fun enqueueMutation(target: MarkTarget, intent: MarkIntent, automatic: Boolean) {
        val (animeId, profileId, epoch) = target
        if (!isCurrentAccount(profileId, epoch) || currentState().forcedOfflineMode) return
        if (readAnimeId == animeId) cancelLoad()
        val record = recordFor(animeId)
        val mutation = PendingMutation(++mutationSequence, intent, automatic)
        record.pending += mutation
        invalidateDetailsRouteState(animeId)
        publish(animeId, profileId, record)
        operations.launch(scope) { target.performMutation(record, mutation) }
    }

    private suspend fun MarkTarget.performMutation(record: MarkRecord, mutation: PendingMutation) {
        var failure: Throwable? = null
        var cancelled = false
        try {
            if (!isCurrentAccount(profileId, epoch) || currentState().forcedOfflineMode) return
            val intent = mutation.intent
            if (!shouldWrite(record, mutation)) return
            val confirmed = writeMark(animeId, intent)
            if (isCurrentAccount(profileId, epoch)) record.confirmed = LoadState.Ready(confirmed)
        } catch (cause: CancellationException) {
            cancelled = true
            throw cause
        } catch (cause: Throwable) {
            if (!isCurrentAccount(profileId, epoch)) return
            failure = cause
            record.applyFailure(mutation.intent, cause)
        } finally {
            finishMutation(record, mutation, failure, cancelled)
        }
    }

    private fun MarkTarget.finishMutation(
        record: MarkRecord, mutation: PendingMutation, failure: Throwable?, cancelled: Boolean,
    ) {
        if (!isCurrentAccount(profileId, epoch)) return
        record.pending.removeAll { it.id == mutation.id }
        invalidateDetailsRouteState(animeId)
        if (!cancelled) publishResult(record, mutation, failure)
    }

    private suspend fun MarkTarget.shouldWrite(record: MarkRecord, mutation: PendingMutation): Boolean {
        val intent = mutation.intent
        return !mutation.automatic || intent !is MarkIntent.ListMark || needsAutoMark(record, intent)
    }

    private suspend fun MarkTarget.needsAutoMark(record: MarkRecord, intent: MarkIntent.ListMark): Boolean {
        if (record.confirmed !is LoadState.Ready) {
            val current = getAnimeMark(animeId)
            if (!isCurrentAccount(profileId, epoch)) return false
            record.confirmed = LoadState.Ready(current)
        }
        return !record.confirmed.readyDataOrNull().alreadyHas(requireNotNull(intent.value), intent.preserveWatched) &&
            !currentState().forcedOfflineMode
    }

    private suspend fun writeMark(animeId: Long, intent: MarkIntent): UserAnimeMark = when (intent) {
        is MarkIntent.Favorite -> setFavorite(animeId, intent.value)
        is MarkIntent.ListMark -> intent.value?.let { setAnimeListMark(animeId, it) } ?: removeAnimeListMark(animeId)
    }

    private fun MarkRecord.applyFailure(intent: MarkIntent, failure: Throwable) {
        if (failure is CommittedMutationRefreshException) {
            confirmed = LoadState.Ready(intent.applyTo(confirmed.readyDataOrNull() ?: UserAnimeMark()))
        } else if (confirmed is LoadState.Loading) {
            confirmed = LoadState.Error(failure.userMessage())
        }
    }

    private fun MarkTarget.publishResult(record: MarkRecord, mutation: PendingMutation, failure: Throwable?) {
        val accepted = publish(animeId, profileId, record)
        when {
            failure == null -> return
            mutation.automatic -> onAutoMarkFailure(failure)
            !accepted -> return
            failure is CaptchaRequiredException -> requestCaptchaRetry(failure) {
                enqueueMutation(this, mutation.intent, false)
            }
            else -> {
                val cause = if (failure is CommittedMutationRefreshException) failure.cause ?: failure else failure
                onMutationFailure(cause.userMessage())
            }
        }
    }

    private fun publish(animeId: Long, profileId: Long, record: MarkRecord): Boolean {
        onMarkChanged(profileId, animeId, record.projected(), record.confirmed)
        var accepted = false
        updateState { state ->
            val matchingRoute = when (val route = state.route) {
                is AppRoute.Details -> route.animeId == animeId
                is AppRoute.Player -> route.video.animeId == animeId && state.details.readyDataOrNull()?.id == animeId
                else -> false
            }
            if (!state.forcedOfflineMode && state.auth.profile?.id == profileId && matchingRoute) {
                accepted = true
                state.copy(animeMark = record.projected())
            } else state
        }
        if (accepted) cacheDetailsRouteState(animeId)
        return accepted
    }
}

private fun YummyDroidUiState.acceptsAnimeMarkLoad(animeId: Long, profileId: Long) =
    (route as? AppRoute.Details)?.animeId == animeId && auth.profile?.id == profileId
private fun UserAnimeMark?.alreadyHas(mark: UserAnimeListMark, preserveWatched: Boolean) =
    this?.list == mark || (preserveWatched && this?.list == UserAnimeListMark.Watched)
// AnimeRatingCoordinator
internal data class StagedAnimeRating(
    val animeId: Long,
    val requestedRating: Int?,
    val optimisticRating: Int?,
    internal val accountGeneration: Long,
    internal val userId: Long?,
    internal val mutationId: Long,
)

internal data class AnimeRatingUpdate(
    val summary: AnimeRatingSummary,
    val userRating: Int?,
    val accepted: Boolean = true,
)

internal class AnimeRatingCoordinator(
    private val readRatings: (Long) -> Map<Long, Int?>,
    private val saveRatings: (Long, Map<Long, Int?>) -> Unit,
    private val setRating: suspend (Long, Int) -> AnimeRatingSummary,
    private val deleteRating: suspend (Long) -> AnimeRatingSummary,
    private val fetchUserRating: suspend (Long) -> Int?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val knownRatings = mutableMapOf<Long, Int?>()
    private val confirmedRatings = mutableMapOf<Long, Int?>()
    private val confirmedRatingMutationIds = mutableMapOf<Long, Long>()
    private val pendingRatings = mutableMapOf<Long, StagedAnimeRating>()
    private val latestMutationIds = mutableMapOf<Long, Long>()
    private var activeUserId: Long? = null
    private var accountGeneration = 0L
    private var mutationSequence = 0L
    private val mutableCardRatings = MutableStateFlow(AnimeCardRatingsSnapshot())
    val cardRatings = mutableCardRatings.asStateFlow()

    fun hasPendingMutation(animeId: Long): Boolean = pendingRatings.values.any { it.animeId == animeId }

    suspend fun restore(userId: Long?) {
        val generation = ++accountGeneration
        knownRatings.clear()
        confirmedRatings.clear()
        confirmedRatingMutationIds.clear()
        pendingRatings.clear()
        latestMutationIds.clear()
        val validUserId = userId?.takeIf { it > 0L }
        activeUserId = validUserId
        publishCardRatings()
        if (validUserId == null) return

        val restored = try {
            withContext(ioDispatcher) { readRatings(validUserId) }
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
            emptyMap()
        }
        if (generation != accountGeneration || activeUserId != validUserId) return
        knownRatings.putAll(restored)
        confirmedRatings.putAll(restored)
        publishCardRatings()
    }

    fun clear() {
        accountGeneration += 1L
        activeUserId = null
        knownRatings.clear()
        confirmedRatings.clear()
        confirmedRatingMutationIds.clear()
        pendingRatings.clear()
        latestMutationIds.clear()
        publishCardRatings()
    }

    suspend fun effectiveRating(
        animeId: Long,
        remoteRating: Int?,
        trustRemote: Boolean,
    ): Int? {
        val normalized = remoteRating.normalizedRating()
        if (!trustRemote) return if (activeUserId != null) knownRatings[animeId] else null

        if (pendingRatings.values.any { it.animeId == animeId }) return knownRatings[animeId]
        val confirmedChanged = !confirmedRatings.containsKey(animeId) || confirmedRatings[animeId] != normalized
        confirmedRatings[animeId] = normalized
        val changed = if (normalized != null) {
            knownRatings.put(animeId, normalized) != normalized
        } else {
            knownRatings.remove(animeId) != null
        }
        publishCardRatings()
        if (changed || confirmedChanged) persistBestEffort()
        return normalized
    }

    fun stage(animeId: Long, rating: Int?): StagedAnimeRating {
        val mutationId = ++mutationSequence
        val staged = StagedAnimeRating(
            animeId = animeId,
            requestedRating = rating,
            optimisticRating = rating.normalizedRating(),
            accountGeneration = accountGeneration,
            userId = activeUserId,
            mutationId = mutationId,
        )
        latestMutationIds[animeId] = mutationId
        if (pendingRatings.values.none { it.animeId == animeId } && knownRatings.containsKey(animeId)) {
            confirmedRatings[animeId] = knownRatings[animeId]
        }
        pendingRatings[mutationId] = staged
        knownRatings[animeId] = staged.optimisticRating
        publishCardRatings()
        return staged
    }

    suspend fun submit(staged: StagedAnimeRating): AnimeRatingUpdate {
        return try {
            val summary = staged.requestedRating?.let { rating ->
                setRating(staged.animeId, rating)
            } ?: deleteRating(staged.animeId)
            val confirmedRating = if (staged.requestedRating == null) {
                null
            } else {
                fetchConfirmedRating(staged.animeId)
            }
            val selectedRating = if (staged.requestedRating == null) {
                null
            } else {
                confirmedRating ?: staged.optimisticRating
            }
            val accepted = isCurrent(staged)
            if (sameAccount(staged)) {
                confirmRating(staged, selectedRating)
                pendingRatings.remove(staged.mutationId)
                projectRating(staged.animeId)
                persistBestEffort()
            }
            AnimeRatingUpdate(
                summary = summary.copy(userRating = selectedRating),
                userRating = selectedRating,
                accepted = accepted,
            )
        } catch (throwable: Throwable) {
            if (sameAccount(staged)) {
                if (throwable is CommittedMutationRefreshException) {
                    confirmRating(staged, staged.optimisticRating)
                }
                pendingRatings.remove(staged.mutationId)
                projectRating(staged.animeId)
                persistBestEffort()
            }
            throw throwable
        }
    }

    internal fun isCurrent(staged: StagedAnimeRating): Boolean {
        return sameAccount(staged) &&
            latestMutationIds[staged.animeId] == staged.mutationId
    }

    private fun sameAccount(staged: StagedAnimeRating): Boolean =
        staged.accountGeneration == accountGeneration && staged.userId == activeUserId

    private fun confirmRating(staged: StagedAnimeRating, value: Int?) {
        if (staged.mutationId < (confirmedRatingMutationIds[staged.animeId] ?: 0L)) return
        confirmedRatingMutationIds[staged.animeId] = staged.mutationId
        confirmedRatings[staged.animeId] = value
    }

    private fun projectRating(animeId: Long) {
        val pending = pendingRatings.values.lastOrNull {
            it.animeId == animeId && it.mutationId > (confirmedRatingMutationIds[animeId] ?: 0L)
        }
        if (pending != null) knownRatings[animeId] = pending.optimisticRating
        else if (confirmedRatings.containsKey(animeId)) knownRatings[animeId] = confirmedRatings[animeId]
        else knownRatings.remove(animeId)
        publishCardRatings()
    }

    private fun publishCardRatings() {
        mutableCardRatings.value = AnimeCardRatingsSnapshot(activeUserId, confirmedRatings + knownRatings)
    }

    internal fun snapshot(): Map<Long, Int?> = knownRatings.toMap()

    private suspend fun fetchConfirmedRating(animeId: Long): Int? {
        return try {
            fetchUserRating(animeId).normalizedRating()
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
            null
        }
    }

    private suspend fun persistBestEffort() {
        val userId = activeUserId ?: return
        val snapshot = confirmedRatings.toMap()
        try {
            withContext(ioDispatcher) { saveRatings(userId, snapshot) }
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
        }
    }
}

private fun Int?.normalizedRating(): Int? = this?.takeIf { it in 1..10 }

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
    private val send: suspend (Long, String) -> AnimeComment?,
    private val onSent: (Long, AnimeComment?) -> Unit,
    private val onFailure: (AnimeCommentSubmission, Throwable) -> Unit,
) {
    fun submit(animeId: Long, profileId: Long, text: String) {
        val state = currentState()
        if (!state.canSubmitComment(animeId, profileId, text)) return
        val request = AnimeCommentSubmission(animeId, profileId, text.trim())
        updateState { it.copy(commentSubmission = request) }
        operations.launch(scope) {
            try {
                val comment = send(animeId, request.text)
                currentCoroutineContext().ensureActive()
                if (currentState().commentSubmission !== request) return@launch
                finish(request, CommentSubmissionStatus.Sent)
                if (currentState().acceptsCommentSubmission(animeId, profileId)) onSent(animeId, comment)
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                if (currentState().commentSubmission !== request) return@launch
                finish(request, CommentSubmissionStatus.Failed)
                if (currentState().acceptsCommentSubmission(animeId, profileId)) onFailure(request, failure)
            }
        }.invokeOnCompletion { finish(request, CommentSubmissionStatus.Failed) }
    }

    private fun finish(request: AnimeCommentSubmission, status: CommentSubmissionStatus) {
        updateState { state ->
            if (state.commentSubmission !== request) state
            else state.copy(commentSubmission = request.copy(status = status))
        }
    }
}

private fun YummyDroidUiState.canSubmitComment(animeId: Long, profileId: Long, text: String) =
    acceptsCommentSubmission(animeId, profileId) && text.isNotBlank() &&
        commentSubmission?.status != CommentSubmissionStatus.Sending

private fun YummyDroidUiState.acceptsCommentSubmission(animeId: Long, profileId: Long): Boolean =
    !forcedOfflineMode && auth.profile?.id == profileId && (route as? AppRoute.Details)?.animeId == animeId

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
    private val commentsOperations: LatestStateOperationCoordinator,
    private val commentMutations: SerialStateOperationCoordinator,
    private val cacheMaintenanceOperations: SerialStateOperationCoordinator,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val saveBrowseFilters: (BrowseFilters) -> AppSettings,
    private val cachedDetailsRoute: (Long) -> DetailsRouteCache?,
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
    private val isOfflineConnectivityFailure: (Throwable) -> Boolean,
    private val offlineUnavailableMessage: () -> String,
    private val showNotice: (String) -> Unit,
) {
    private val pendingOpenTarget = PendingAnimeOpenTarget()
    private val playbackSnapshotLoader = AnimePlaybackSnapshotLoader(playbackProgressStorage)
    private val playbackSnapshotOperations = LatestStateOperationCoordinator()

    fun filterByGenre(animeId: Long, genre: FilterOption) {
        applyDetailsFilter(sourceAnimeId = animeId) { it.copy(genres = setOf(genre.value)) }
    }

    fun filterByYear(animeId: Long, year: Int) {
        applyDetailsFilter(sourceAnimeId = animeId) { it.copy(fromYear = year, toYear = year) }
    }

    fun filterByStudio(animeId: Long, studio: FilterOption) {
        applyDetailsFilter(sourceAnimeId = animeId) {
            it.copy(
                studios = setOf(studio.value),
                studioTitles = mapOf(studio.value to studio.title),
            )
        }
    }

    fun filterByCreator(animeId: Long, creator: FilterOption) {
        applyDetailsFilter(sourceAnimeId = animeId) {
            it.copy(
                creators = setOf(creator.value),
                creatorTitles = mapOf(creator.value to creator.title),
            )
        }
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
        if (currentState().forcedOfflineMode) {
            val offlineEntries = currentState().offlineEntries.readyDataOrNull()
            if (offlineEntries != null && offlineEntries.none { it.anime.id == animeId }) {
                showNotice(offlineUnavailableMessage())
                return
            }
        }
        pendingOpenTarget.begin(target)
        commentsOperations.cancel()
        detailsLoadOperations.cancel()
        playbackSnapshotOperations.cancel()
        cacheCurrentDetailsRouteState()
        val cachedRoute = cachedDetailsRoute(animeId)
            ?.takeIf { it.context == currentState().contentContext() }
            .takeIf { target.animeAlias == null }
            .takeUnless { reload }
        showLoadingDetails(animeId, pushCurrent)
        if (cachedRoute != null) {
            val context = currentState().contentContext()
            val pendingTarget = pendingOpenTarget.current
            detailsLoadOperations.launchLatest(scope) { lease ->
                playbackSnapshotLoader.publish(
                    animeId,
                    isCurrent = { lease.isCurrent && currentState().contentContext() == context &&
                        currentState().route == AppRoute.Details(animeId) },
                ) { snapshot ->
                    updateState { state ->
                        state.withDetailsRouteCache(
                            cachedRoute = cachedRoute, navigationBackStack = state.navigationBackStack,
                            route = AppRoute.Details(animeId),
                        )
                            .withRefreshedPlaybackHistory(
                                animeId, snapshot.progress, snapshot.history, snapshot.selection,
                                groupAtRefreshStart = cachedRoute.selectedVideoGroup,
                            )
                    }
                    pendingOpenTarget.complete(pendingTarget)
                }
            }
            return
        }
        loadAnimeDetails(animeId, target.animeAlias)
    }

    private fun showLoadingDetails(animeId: Long, pushCurrent: Boolean) {
        updateState { state ->
            val targetRoute = AppRoute.Details(animeId)
            val canReturnToCurrent = state.route != targetRoute && state.route != AppRoute.Details(0L)
            val retainedProgress = state.playbackProgress?.takeIf { it.animeId == animeId }
            val retainedHistory = state.playbackHistory.takeIf { history ->
                history.any { it.animeId == animeId }
            }.orEmpty()
            state.copy(
                navigationBackStack = state.navigationStackAfterOptionalPush(pushCurrent && canReturnToCurrent),
                route = targetRoute,
                details = LoadState.Loading,
                videos = LoadState.Loading,
                detailsExtras = LoadState.Loading,
                selectedVideoGroup = null,
                animeMark = LoadState.Loading,
                playbackProgress = retainedProgress,
                playbackHistory = retainedHistory,
                playbackHistoryLoading = shouldAwaitPlaybackHistoryForDetails(
                    animeId = animeId,
                    isAuthenticated = state.auth.profile != null,
                    forcedOfflineMode = state.forcedOfflineMode,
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
        acceptsContext(context) && isCurrentDetailsAnime(animeId)

    private fun loadAnimeDetails(animeId: Long, animeAlias: String?) {
        val context = currentState().contentContext()
        val pendingTarget = pendingOpenTarget.current
        detailsLoadOperations.launchLatest(scope) { lease ->
            try {
                val loaded = animeDetailsLoadCoordinator.load(animeId, animeAlias, context.offline) {
                    context.profileId != null && currentState().contentContext() == context
                }
                if (!lease.acceptsContext(context)) return@launchLatest
                val canonicalAnimeId = loaded.details.id
                playbackSnapshotLoader.publish(
                    canonicalAnimeId,
                    isCurrent = { lease.acceptsContext(context) &&
                        currentState().route == AppRoute.Details(animeId) },
                ) { snapshot ->
                    updateState { state ->
                        state.copy(playbackProgress = snapshot.progress, playbackHistory = snapshot.history)
                            .withLoadedAnimeDetails(animeId, loaded)
                            .copy(playbackHistoryLoading = false)
                    }
                }
                if ((currentState().route as? AppRoute.Details)?.animeId != canonicalAnimeId) {
                    return@launchLatest
                }
                cacheMaintenanceOperations.launch(scope) {
                    animeDetailsLoadCoordinator.cache(loaded)
                }
                pendingOpenTarget.complete(pendingTarget)
                cacheDetailsRouteState(canonicalAnimeId)
                loadOnlineDetails(canonicalAnimeId)
            } catch (throwable: Throwable) {
                if (throwable is CancellationException) throw throwable
                if (lease.acceptsContext(context)) applyAnimeDetailsLoadFailure(animeId, throwable)
            }
        }
    }

    private fun loadOnlineDetails(animeId: Long) {
        if (currentState().forcedOfflineMode) {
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

    fun loadAnimeExtras(animeId: Long) {
        if (currentState().forcedOfflineMode) {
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

    fun loadMoreAnimeComments() {
        val context = currentState().contentContext()
        if (currentState().forcedOfflineMode) return
        val animeId = (currentState().route as? AppRoute.Details)?.animeId ?: return
        val extras = currentState().detailsExtras.readyDataOrNull() ?: return
        if (extras.commentsPaging.isLoadingMore || !extras.commentsPaging.canLoadMore) return

        val offset = extras.comments.size
        updateState { state ->
            val current = state.detailsExtras.readyDataOrNull() ?: return@updateState state
            state.copy(detailsExtras = LoadState.Ready(current.withAnimeCommentsLoading()))
        }

        commentsOperations.launchLatest(scope) { lease ->
            try {
                val comments = animeDetailsExtrasCoordinator.loadCommentsPage(animeId, offset)
                if (!lease.acceptsContext(context)) return@launchLatest
                updateAnimeComments(animeId) { animeDetailsExtrasCoordinator.mergeCommentsPage(it, comments) }
            } catch (throwable: Throwable) {
                if (throwable is CancellationException) throw throwable
                if (!lease.acceptsContext(context)) return@launchLatest
                updateAnimeComments(animeId) { it.withAnimeCommentsFailure(throwable.userMessage()) }
            }
        }
    }

    private fun updateAnimeComments(animeId: Long, transform: (AnimeDetailsExtras) -> AnimeDetailsExtras) {
        updateState { state ->
            if ((state.route as? AppRoute.Details)?.animeId != animeId) return@updateState state
            val current = state.detailsExtras.readyDataOrNull() ?: return@updateState state
            state.copy(detailsExtras = LoadState.Ready(transform(current)))
        }
        cacheDetailsRouteState(animeId)
    }

    private val commentSubmissionCoordinator = AnimeCommentSubmissionCoordinator(
        scope = scope,
        operations = commentMutations,
        currentState = currentState,
        updateState = updateState,
        send = animeDetailsExtrasCoordinator::submitComment,
        onSent = { animeId, comment ->
            if (comment != null) {
                updateState { state ->
                    val extras = state.detailsExtras.readyDataOrNull() ?: AnimeDetailsExtras()
                    state.copy(detailsExtras = LoadState.Ready(extras.withAddedAnimeComment(comment)))
                }
                cacheDetailsRouteState(animeId)
            }
        },
        onFailure = ::handleCommentSubmissionFailure,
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

    private fun applyDetailsFilter(sourceAnimeId: Long? = null, transform: (BrowseFilters) -> BrowseFilters) {
        if (currentState().forcedOfflineMode) {
            showNotice(offlineUnavailableMessage())
            return
        }
        val filters = transform(BrowseFilters())
        val updatedSettings = saveBrowseFilters(filters)
        cacheCurrentDetailsRouteState()
        updateState { state ->
            state.withCatalogFilters(
                filters = filters,
                settings = updatedSettings,
                navigationBackStack = state.navigationStackForDetailsFilter(sourceAnimeId),
            )
        }
        browseContentCoordinator.loadCatalog(reset = true)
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
        val offlineUnavailable = failedState.forcedOfflineMode || isOfflineConnectivityFailure(throwable)
        val offlineMessage = offlineUnavailableMessage()
        if (offlineUnavailable) showNotice(offlineMessage)
        val errorMessage = if (offlineUnavailable) offlineMessage else throwable.userMessage()
        when (val plan = animeDetailsLoadFailurePlan(
            state = failedState,
            animeId = animeId,
            offlineUnavailable = offlineUnavailable,
            errorMessage = errorMessage,
        )) {
            AnimeDetailsLoadFailurePlan.Ignore -> Unit
            is AnimeDetailsLoadFailurePlan.RestorePrevious -> restoreNavigationEntry(
                plan.entry,
                plan.remainingBackStack,
                true,
            )

            is AnimeDetailsLoadFailurePlan.Publish -> updateState { current ->
                val currentPlan = animeDetailsLoadFailurePlan(
                    state = current,
                    animeId = animeId,
                    offlineUnavailable = offlineUnavailable,
                    errorMessage = errorMessage,
                )
                (currentPlan as? AnimeDetailsLoadFailurePlan.Publish)?.state ?: current
            }
        }
    }

    private fun isCurrentDetailsAnime(animeId: Long): Boolean {
        return currentState().isShowingDetailsAnime(animeId)
    }

    private fun YummyDroidUiState.isShowingDetailsAnime(animeId: Long): Boolean {
        return when (val currentRoute = route) {
            is AppRoute.Details -> currentRoute.animeId == animeId
            is AppRoute.Player -> currentRoute.video.animeId == animeId
            AppRoute.Home -> false
        }
    }
}

internal class AnimeRatingStateRuntime(
    private val scope: CoroutineScope,
    private val coordinator: AnimeRatingCoordinator,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val authenticatedDetailsAnimeId: () -> Long?,
    private val cacheDetailsRouteState: (Long) -> Unit,
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val showErrorNotice: (String) -> Unit,
    private val invalidateDetailsRouteState: (Long) -> Unit = {},
) {
    private val mutations = SerialStateOperationCoordinator()

    fun cancel() {
        mutations.cancel()
    }

    fun setRating(rating: Int?) {
        if (currentState().forcedOfflineMode) return
        val animeId = authenticatedDetailsAnimeId() ?: return
        val operationState = currentState()
        val profileId = operationState.auth.profile?.id ?: return
        val stagedRating = coordinator.stage(animeId, rating)
        updateState { state ->
            state.withOptimisticAnimeRating(animeId, stagedRating.optimisticRating)
        }
        invalidateDetailsRouteState(animeId)
        mutations.launch(scope) {
            runCatching { coordinator.submit(stagedRating) }
                .onSuccess { update ->
                    currentCoroutineContext().ensureActive()
                    if (!update.accepted || !acceptsResult(animeId, profileId, stagedRating)) {
                        return@onSuccess
                    }
                    invalidateDetailsRouteState(animeId)
                    updateState { state -> state.withConfirmedAnimeRating(animeId, update) }
                    cacheDetailsRouteState(animeId)
                }
                .onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                    currentCoroutineContext().ensureActive()
                    if (!acceptsResult(animeId, profileId, stagedRating)) {
                        return@onFailure
                    }
                    invalidateDetailsRouteState(animeId)
                    updateState { state -> state.withOptimisticAnimeRating(animeId, coordinator.snapshot()[animeId]) }
                    cacheDetailsRouteState(animeId)
                    reportRatingFailure(throwable, stagedRating, profileId)
                }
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
