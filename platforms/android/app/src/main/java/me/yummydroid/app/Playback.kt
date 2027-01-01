package me.yummydroid.app

import android.content.Context
import android.view.WindowManager
import me.yummydroid.app.data.recordingEpisode
import me.yummydroid.app.data.withoutLocalPlayback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PendingPlaybackChange
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedPlayback
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.distinctLatestByEpisode
import me.yummydroid.app.data.selectedOfflinePlayback
import me.yummydroid.app.data.episodeOrderValue
import me.yummydroid.app.data.hasSameVoiceAs
import me.yummydroid.app.data.isSameEpisodeAs
import me.yummydroid.app.data.isSameSubscriptionTargetAs
import me.yummydroid.app.data.markHistorySent
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.matchesPlaybackMetadataSource
import me.yummydroid.app.data.toAnimeSummary
import me.yummydroid.app.ui.planPlaybackChange
import me.yummydroid.app.ui.confirmEpisode
import me.yummydroid.app.ui.rememberPlaybackChange
import me.yummydroid.app.player.PlaybackChangeKind
import me.yummydroid.app.player.PlayerSelection
import me.yummydroid.app.player.yummyVoiceSwitch

/** Use the active physical mode even when the app is in a split window or picture-in-picture. */
@Suppress("DEPRECATION")
internal fun playbackScreenHeightPx(context: Context): Int {
    val mode = context.getSystemService(WindowManager::class.java)?.defaultDisplay?.mode
    if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
        return minOf(mode.physicalWidth, mode.physicalHeight)
    }
    val metrics = context.resources.displayMetrics
    return minOf(metrics.widthPixels, metrics.heightPixels)
}

// PlaybackSessionCoordinator
data class PlaybackCheckpoint(
    val video: VideoVariant,
    val playbackGeneration: Long,
    val positionMs: Long,
    val playWhenReady: Boolean,
)

internal data class PlaybackSessionRequest(
    val video: VideoVariant,
    val title: String,
    val startPositionMs: Long,
    val preferredQuality: PreferredQuality,
    val resumeChoicePositionMs: Long? = null,
    val playWhenReady: Boolean = true,
    val episodeResumeChoice: PlayerEpisodeResumeChoice? = null,
)

private fun AppRoute.Player.playbackRequest(positionMs: Long = startPositionMs) = PlaybackSessionRequest(
    video = video,
    title = animeTitle,
    startPositionMs = positionMs,
    preferredQuality = preferredQuality,
    resumeChoicePositionMs = resumeChoicePositionMs,
    playWhenReady = playWhenReady,
    episodeResumeChoice = episodeResumeChoice,
)

private data class PlaybackRouteTarget(
    val video: VideoVariant,
    val title: String,
    val preferredQuality: PreferredQuality,
)

private data class PlaybackMetadataTarget(
    val video: VideoVariant,
    val title: String,
    val preferredQuality: PreferredQuality,
    val streamUrl: String,
    val playbackGeneration: Long,
)

private data class PlaybackStateUpdate(
    val state: YummyDroidUiState,
    val accepted: Boolean,
)

internal enum class PlaybackFailureOutcome {
    Ignored,
    Recovering,
    Failed,
}

internal class PlaybackSessionCoordinator(
    private val scope: CoroutineScope,
    private val sourceCoordinator: PlaybackSourceCoordinator,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val resolvePlaybackMetadata: suspend (
        ResolvedPlayback,
        List<VideoVariant>,
        PreferredQuality,
    ) -> ResolvedPlayback,
    private val cachedSiteBaseUrl: () -> String,
    private val offlineUnavailableMessage: () -> String,
    private val sourceResolveTimeoutMessage: () -> String,
    private val onMetadataFailure: (Throwable) -> Unit,
    private val sourceResolveTimeoutMs: Long = PLAYBACK_SOURCE_RESOLVE_TIMEOUT_MS,
    private val recoveryClockMs: () -> Long = System::currentTimeMillis,
    private val recoveryDelay: suspend (Long) -> Unit = { delay(it) },
    val screenHeightPx: () -> Int? = { null },
) {
    // Provider cleanup can outlive cancellation. New selections must start immediately;
    // leases below prevent superseded work from publishing into the current player.
    private val loadOperations = LatestStateOperationCoordinator(serializeExecution = false)
    private val metadataOperations = LatestStateOperationCoordinator(serializeExecution = false)
    private val recovery = PlaybackRecovery(recoveryClockMs)
    private var pendingRecoveryTarget: PlaybackRouteTarget? = null
    private var playbackGeneration = 0L

    init {
        sourceCoordinator.bindRecovery(recovery)
    }

    fun play(request: PlaybackSessionRequest) {
        pendingRecoveryTarget = null
        recovery.resetAttempts()
        cancelMetadataLoad()
        val normalizedRequest = request.normalized()
        val forcedOfflineMode = currentState().offlineTitleMode
        updateState { state -> state.withStartedPlayback(normalizedRequest) }
        loadOperations.launchLatest(scope) { lease ->
            val cooldown = recovery.cooldownMessage(normalizedRequest.video)
            if (!forcedOfflineMode && cooldown != null) {
                reportCurrentPlaybackFailure(cooldown)
                return@launchLatest
            }
            load(normalizedRequest, forcedOfflineMode, lease)
        }
    }

    fun resetRuntime() {
        pendingRecoveryTarget = null
        loadOperations.cancel()
        recovery.resetAttempts()
        cancelMetadataLoad()
    }

    fun onViewerChanged() {
        resetRuntime()
        sourceCoordinator.clearViewerSelections()
    }

    fun enterOfflineMode() {
        cancelMetadataLoad()
        val state = currentState()
        val route = state.route as? AppRoute.Player ?: return
        if (state.playerStream != LoadState.Loading) return
        play(route.playbackRequest())
    }

    fun rememberManualSource(video: VideoVariant) {
        sourceCoordinator.rememberManualSource(video)
    }

    fun manualSourceKey(video: VideoVariant): String? = sourceCoordinator.manualSourceKey(video)

    fun handlePlaybackFailure(
        failedVideo: VideoVariant,
        playbackPositionMs: Long,
        failure: PlaybackFailure,
        reason: String,
    ): PlaybackFailureOutcome {
        val state = currentState()
        val route = currentPlaybackFailureRoute(state, failedVideo, failure)
            ?: return PlaybackFailureOutcome.Ignored
        // The error shell has no live Player to query when changing source or retrying.
        val resumePositionMs = playbackPositionMs.takeIf { it >= 0L } ?: route.startPositionMs
        updateState { it.copy(route = route.copy(startPositionMs = resumePositionMs)) }
        return when (val step = recovery.afterFailure(route.video, failure, state.offlineTitleMode)) {
            is RecoveryStep.Retry -> {
                schedulePlaybackRecovery(route, resumePositionMs, step)
                PlaybackFailureOutcome.Recovering
            }
            is RecoveryStep.Stop -> {
                failCurrentPlayback(step.message ?: reason)
                PlaybackFailureOutcome.Failed
            }
        }
    }

    private fun currentPlaybackFailureRoute(
        state: YummyDroidUiState,
        failedVideo: VideoVariant,
        failure: PlaybackFailure,
    ): AppRoute.Player? {
        val route = state.route as? AppRoute.Player ?: return null
        val stream = state.playerStream.readyDataOrNull() ?: return null
        if (!route.video.matchesPlaybackMetadataSource(failedVideo) ||
            (failure.playbackGeneration != null && failure.playbackGeneration != stream.playbackGeneration)) return null
        // A temporary pause for the episode dialog is not a change of playback intent.
        if (route.episodeResumeChoice != null) return route
        return route.copy(playWhenReady = failure.playWhenReady ?: route.playWhenReady)
    }

    private fun schedulePlaybackRecovery(
        route: AppRoute.Player,
        resumePositionMs: Long,
        step: RecoveryStep.Retry,
    ) {
        cancelMetadataLoad()
        val request = route.playbackRequest(resumePositionMs)
        updateState { it.withStartedPlayback(request) }
        pendingRecoveryTarget = request.routeTarget(request.video)
        loadOperations.launchLatest(scope) { lease ->
            if (!recovery.awaitRetry(route.video, step, {
                lease.isCurrent && currentRecoveryRoute(request) != null
            }, recoveryDelay)) return@launchLatest
            val latestRoute = currentRecoveryRoute(request) ?: return@launchLatest
            load(request.copy(startPositionMs = latestRoute.startPositionMs,
                playWhenReady = latestRoute.playWhenReady), false, lease)
        }
    }

    fun observePlaybackProgress(video: VideoVariant, positionMs: Long) {
        val state = currentState()
        val route = state.route as? AppRoute.Player ?: return
        if (state.playerStream !is LoadState.Ready || !route.video.matchesPlaybackMetadataSource(video)) return
        recovery.observeProgress(video, positionMs)
    }

    fun savePlaybackCheckpoint(checkpoint: PlaybackCheckpoint) {
        updateState { state ->
            val route = state.route as? AppRoute.Player ?: return@updateState state
            val stream = state.playerStream.readyDataOrNull() ?: return@updateState state
            // A late disposal can even belong to an earlier load of the same episode and URL.
            if (stream.playbackGeneration != checkpoint.playbackGeneration) return@updateState state
            if (!route.video.matchesPlaybackMetadataSource(checkpoint.video)) return@updateState state
            if (route.episodeResumeChoice != null || route.resumeChoicePositionMs != null) return@updateState state
            val position = checkpoint.positionMs.coerceAtLeast(0L)
            if (route.startPositionMs == position && route.playWhenReady == checkpoint.playWhenReady) {
                return@updateState state
            }
            state.copy(route = route.copy(startPositionMs = position, playWhenReady = checkpoint.playWhenReady))
        }
    }

    fun updatePendingRecoveryPosition(video: VideoVariant, positionMs: Long) {
        val target = pendingRecoveryTarget ?: return
        updateState { state ->
            val route = state.route as? AppRoute.Player ?: return@updateState state
            if (!route.video.matchesPlaybackMetadataSource(video) ||
                !route.video.matchesPlaybackMetadataSource(target.video) ||
                route.preferredQuality != target.preferredQuality) return@updateState state
            state.copy(route = route.copy(startPositionMs = positionMs.coerceAtLeast(0L)))
        }
    }

    fun updatePendingRecoveryIntent(video: VideoVariant, playWhenReady: Boolean) {
        val target = pendingRecoveryTarget ?: return
        updateState { state ->
            val route = state.route as? AppRoute.Player ?: return@updateState state
            if (route.episodeResumeChoice != null) return@updateState state
            if (!route.video.matchesPlaybackMetadataSource(video) ||
                !route.video.matchesPlaybackMetadataSource(target.video) ||
                route.preferredQuality != target.preferredQuality) return@updateState state
            state.copy(route = route.copy(playWhenReady = playWhenReady))
        }
    }

    /** Explicit UI commands target the pending selection; old media observations stay separate. */
    fun updatePendingPlaybackIntent(video: VideoVariant, playWhenReady: Boolean) {
        updateState { state ->
            val route = state.route as? AppRoute.Player ?: return@updateState state
            if (state.playerStream is LoadState.Ready || !route.video.matchesPendingVideo(video) || route.playWhenReady == playWhenReady) return@updateState state
            if (pendingRecoveryTarget?.let { !route.matches(it) } == true) return@updateState state
            state.copy(route = route.copy(playWhenReady = playWhenReady))
        }
    }

    fun updatePendingPlaybackPosition(video: VideoVariant, positionMs: Long) {
        updateState { state ->
            val route = state.route as? AppRoute.Player ?: return@updateState state
            if (state.playerStream is LoadState.Ready || !route.video.matchesPendingVideo(video)) return@updateState state
            if (pendingRecoveryTarget?.let { !route.matches(it) } == true) return@updateState state
            state.copy(route = route.copy(startPositionMs = positionMs.coerceAtLeast(0L)))
        }
    }

    private fun currentRecoveryRoute(request: PlaybackSessionRequest): AppRoute.Player? {
        val route = currentState().route as? AppRoute.Player ?: return null
        return route.takeIf { it.video.matchesPlaybackMetadataSource(request.video) &&
            it.preferredQuality == request.preferredQuality }
    }

    fun confirm(currentVideo: VideoVariant, confirmedVideo: VideoVariant): Boolean {
        return sourceCoordinator.confirm(currentVideo, confirmedVideo)
    }

    fun cancelMetadataLoad() {
        metadataOperations.cancel()
        updateState { state ->
            if (state.playbackMetadataLoading || state.playbackMetadataFailed) {
                state.copy(playbackMetadataLoading = false, playbackMetadataFailed = false)
            } else {
                state
            }
        }
    }

    private fun reportCurrentPlaybackFailure(message: String) {
        pendingRecoveryTarget = null
        val route = currentState().route as? AppRoute.Player ?: return
        updateState { state ->
            state.withPlaybackFailure(
                target = PlaybackRouteTarget(
                    video = route.video,
                    title = route.animeTitle,
                    preferredQuality = route.preferredQuality,
                ),
                message = message,
            )
        }
    }

    private fun failCurrentPlayback(message: String) {
        cancelMetadataLoad()
        reportCurrentPlaybackFailure(message)
    }

    private suspend fun load(
        request: PlaybackSessionRequest,
        forcedOfflineMode: Boolean,
        lease: StateOperationLease,
    ) {
        val allVideos = candidatePool(request.video)
        if (!lease.isCurrent) return
        if (forcedOfflineMode) {
            loadOffline(request, allVideos)
            return
        }
        resolve(request, request.video, request.video.playbackMetadataCandidates(allVideos), lease)
    }

    private fun loadOffline(request: PlaybackSessionRequest, allVideos: List<VideoVariant>) {
        val playback = request.video.offlinePlaybackCandidates(
            allVideos, request.preferredQuality,
            screenHeightPx = screenHeightPx(),
        ).firstNotNullOfOrNull { it.selectedOfflinePlayback() }
        if (playback == null) {
            updateState { it.withOfflinePlaybackUnavailable(offlineUnavailableMessage()) }
            return
        }
        updateState { it.withPlaybackRouteVideo(request, playback.video) }
        acceptResolution(request, playback.video, playback, emptyList())
    }

    private suspend fun resolve(
        request: PlaybackSessionRequest,
        routeVideo: VideoVariant,
        metadataCandidates: List<VideoVariant>,
        lease: StateOperationLease,
    ) {
        runCatching {
            resolvePlaybackSource(routeVideo, request)
        }.onSuccess { resolution ->
            if (lease.isCurrent) acceptResolution(request, routeVideo, resolution, metadataCandidates)
        }.onFailure { throwable ->
            handleResolutionFailure(request, routeVideo, lease, throwable)
        }
    }

    private fun handleResolutionFailure(
        request: PlaybackSessionRequest,
        routeVideo: VideoVariant,
        lease: StateOperationLease,
        throwable: Throwable,
    ) {
        if (throwable is CancellationException && throwable !is TimeoutCancellationException) throw throwable
        if (!lease.isCurrent) return
        val state = currentState()
        val route = state.route as? AppRoute.Player ?: return
        if (!route.matches(request.routeTarget(routeVideo))) return
        when (val step = recovery.afterResolutionFailure(route.video, throwable, state.offlineTitleMode,
            sourceCoordinator.couldNotSelectSourceMessage, sourceResolveTimeoutMessage)) {
            is RecoveryStep.Retry -> schedulePlaybackRecovery(route, route.startPositionMs, step)
            is RecoveryStep.Stop -> reportCurrentPlaybackFailure(step.message ?: sourceCoordinator.couldNotSelectSourceMessage())
        }
    }

    private suspend fun resolvePlaybackSource(
        routeVideo: VideoVariant,
        request: PlaybackSessionRequest,
    ): ResolvedPlayback {
        val resolveBlock: suspend () -> ResolvedPlayback = {
            sourceCoordinator.resolve(
                requested = routeVideo,
                preferredQuality = request.preferredQuality,
                fastStart = true,
                screenHeightPx = screenHeightPx(),
            )
        }
        return if (sourceResolveTimeoutMs > 0L) {
            withTimeout(sourceResolveTimeoutMs) { resolveBlock() }
        } else {
            resolveBlock()
        }
    }

    private fun acceptResolution(
        request: PlaybackSessionRequest,
        routeVideo: VideoVariant,
        resolution: ResolvedPlayback,
        metadataCandidates: List<VideoVariant>,
    ) {
        val playback = resolution.let {
            it.copy(stream = it.stream.copy(playbackGeneration = ++playbackGeneration))
        }
        if (currentState().offlineTitleMode && !playback.video.isOfflineAvailable) {
            loadOffline(request, candidatePool(request.video))
            return
        }
        val target = request.routeTarget(routeVideo)
        var accepted = false
        updateState { state ->
            state.withResolvedPlayback(target, playback, cachedSiteBaseUrl).also { result ->
                accepted = result.accepted
            }.state
        }
        if (!accepted) return
        pendingRecoveryTarget = null

        if (playback.video.isOfflineAvailable || currentState().offlineTitleMode) return
        startMetadataLoad(
            playback = playback,
            title = request.title,
            preferredQuality = request.preferredQuality,
            metadataCandidates = metadataCandidates,
        )
    }

    private fun candidatePool(video: VideoVariant): List<VideoVariant> {
        // A confirmed episode link can start while another title is still on the details screen.
        val variants = currentState().videos.readyListOrEmpty().filter { it.animeId == video.animeId }
        return if (variants.any { it.matchesPlaybackMetadataSource(video) }) variants
        else variants + video
    }

    fun retryMetadata() {
        val state = currentState()
        val route = state.route as? AppRoute.Player ?: return
        val stream = state.playerStream.readyDataOrNull() ?: return
        if (state.offlineTitleMode || route.video.isOfflineAvailable) return
        if (state.playbackMetadataLoading) return
        if (!state.playbackMetadataFailed && !stream.subtitleValidationFailed) return
        startMetadataLoad(
            ResolvedPlayback(route.video, stream.copy(runtimeMetadataResolved = false, subtitleValidationFailed = false)),
            route.animeTitle, route.preferredQuality, route.video.playbackMetadataCandidates(candidatePool(route.video)),
        )
    }

    private fun startMetadataLoad(
        playback: ResolvedPlayback,
        title: String,
        preferredQuality: PreferredQuality,
        metadataCandidates: List<VideoVariant>,
    ) {
        val target = PlaybackMetadataTarget(
            video = playback.video,
            title = title,
            preferredQuality = preferredQuality,
            streamUrl = playback.stream.url,
            playbackGeneration = playback.stream.playbackGeneration,
        )
        setMetadataLoading(target, loading = true)
        metadataOperations.launchLatest(scope) { lease ->
            try {
                val enrichedPlayback = resolvePlaybackMetadata(
                    playback,
                    metadataCandidates.filter { recovery.remainingCooldownMs(it) == 0L },
                    preferredQuality,
                )
                if (!lease.isCurrent) return@launchLatest
                updateState { state ->
                    state.withPlaybackMetadata(target, enrichedPlayback.copy(stream = enrichedPlayback.stream.copy(
                        playbackGeneration = playback.stream.playbackGeneration,
                    )), cachedSiteBaseUrl)
                }
            } catch (throwable: Throwable) {
                if (throwable is CancellationException) throw throwable
                if (lease.isCurrent) {
                    updateState { state ->
                        if (state.matches(target)) state.copy(playbackMetadataFailed = true) else state
                    }
                    onMetadataFailure(throwable)
                }
            } finally {
                if (lease.isCurrent) {
                    setMetadataLoading(target, loading = false)
                }
            }
        }
    }

    private fun setMetadataLoading(target: PlaybackMetadataTarget, loading: Boolean) {
        updateState { state -> state.withPlaybackMetadataLoading(target, loading) }
    }
}

private fun PlaybackSessionRequest.normalized(): PlaybackSessionRequest {
    return copy(
        startPositionMs = startPositionMs.coerceAtLeast(0L),
        resumeChoicePositionMs = resumeChoicePositionMs?.takeIf { it > 0L },
    )
}

private fun PlaybackSessionRequest.routeTarget(video: VideoVariant): PlaybackRouteTarget {
    return PlaybackRouteTarget(
        video = video,
        title = title,
        preferredQuality = preferredQuality,
    )
}

private fun YummyDroidUiState.withStartedPlayback(request: PlaybackSessionRequest): YummyDroidUiState {
    val path = screenPath().play(
        AppRoute.Player(
            video = request.video,
            animeTitle = request.title,
            startPositionMs = request.startPositionMs,
            preferredQuality = request.preferredQuality,
            resumeChoicePositionMs = request.resumeChoicePositionMs,
            playWhenReady = request.playWhenReady,
            episodeResumeChoice = request.episodeResumeChoice,
        ),
    )
    return copy(
        route = path.current.route,
        navigationBackStack = path.parents,
        playerStream = LoadState.Loading,
        nextTitleSuggestion = null,
        playbackMetadataLoading = false,
        playbackMetadataFailed = false,
    )
}

private fun YummyDroidUiState.withOfflinePlaybackUnavailable(message: String): YummyDroidUiState {
    return copy(
        playerStream = LoadState.Error(message),
        playbackMetadataLoading = false,
        playbackMetadataFailed = false,
        offlineDownload = OfflineDownloadUiState(
            isRunning = false,
            message = message,
        ),
    )
}

private fun YummyDroidUiState.withPlaybackRouteVideo(
    request: PlaybackSessionRequest,
    routeVideo: VideoVariant,
): YummyDroidUiState {
    val playerRoute = route as? AppRoute.Player ?: return this
    return if (playerRoute.video.matchesPendingVideo(request.video) && playerRoute.animeTitle == request.title) {
        copy(route = playerRoute.copy(video = routeVideo))
    } else {
        this
    }
}

private fun YummyDroidUiState.withResolvedPlayback(
    target: PlaybackRouteTarget,
    playback: ResolvedPlayback,
    cachedSiteBaseUrl: () -> String,
): PlaybackStateUpdate {
    val playerRoute = route as? AppRoute.Player
    if (playerRoute?.matches(target) != true) return PlaybackStateUpdate(this, accepted = false)
    val resolvedVideo = if (playback.video.isSameSubscriptionTargetAs(playerRoute.video) &&
        playback.video.subscribed != playerRoute.video.subscribed
    ) playback.video.copy(subscribed = playerRoute.video.subscribed) else playback.video
    return PlaybackStateUpdate(
        state = copy(
            route = playerRoute.copy(video = resolvedVideo),
            siteBaseUrl = cachedSiteBaseUrl(),
            selectedVideoGroup = playback.video.groupKey,
            playerStream = LoadState.Ready(playback.stream),
            playbackMetadataLoading = false,
            playbackMetadataFailed = false,
        ),
        accepted = true,
    )
}

private fun YummyDroidUiState.withPlaybackFailure(
    target: PlaybackRouteTarget,
    message: String,
): YummyDroidUiState {
    val playerRoute = route as? AppRoute.Player
    return if (playerRoute?.matches(target) == true) {
        copy(
            playerStream = LoadState.Error(message),
            playbackMetadataLoading = false,
            playbackMetadataFailed = false,
        )
    } else {
        this
    }
}

// Confirming a subscription while the stream loads does not change the playback request.
private fun VideoVariant.matchesPendingVideo(other: VideoVariant): Boolean =
    this == other || (subscribed != other.subscribed && copy(subscribed = other.subscribed) == other)

private fun AppRoute.Player.matches(target: PlaybackRouteTarget): Boolean {
    return video.matchesPendingVideo(target.video) &&
        animeTitle == target.title &&
        preferredQuality == target.preferredQuality
}

private fun YummyDroidUiState.withPlaybackMetadataLoading(
    target: PlaybackMetadataTarget,
    loading: Boolean,
): YummyDroidUiState {
    if (!matches(target)) return this
    return copy(playbackMetadataLoading = loading, playbackMetadataFailed = !loading && playbackMetadataFailed)
}

private fun YummyDroidUiState.withPlaybackMetadata(
    target: PlaybackMetadataTarget,
    playback: ResolvedPlayback,
    cachedSiteBaseUrl: () -> String,
): YummyDroidUiState {
    val playerRoute = route as? AppRoute.Player ?: return this
    val activeStream = playerStream.readyDataOrNull() ?: return this
    if (!playerRoute.matches(target, activeStream)) return this
    val metadata = playback.stream
    val mergedStream = activeStream.copy(
        maxVideoHeight = metadata.maxVideoHeight,
        availableQualities = metadata.availableQualities,
        subtitles = metadata.subtitles,
        embeddedSubtitles = metadata.embeddedSubtitles,
        hasEmbeddedSubtitles = metadata.hasEmbeddedSubtitles,
        sourceSubtitleSourceKeys = metadata.sourceSubtitleSourceKeys,
        runtimeMetadataResolved = metadata.runtimeMetadataResolved,
        subtitleValidationFailed = metadata.subtitleValidationFailed,
    )
    if (mergedStream == activeStream) {
        return copy(playbackMetadataLoading = false)
    }
    return copy(
        siteBaseUrl = cachedSiteBaseUrl(),
        playerStream = LoadState.Ready(mergedStream),
        playbackMetadataLoading = false,
        playbackMetadataFailed = false,
    )
}

private fun YummyDroidUiState.matches(target: PlaybackMetadataTarget): Boolean {
    val playerRoute = route as? AppRoute.Player ?: return false
    val activeStream = playerStream.readyDataOrNull() ?: return false
    return playerRoute.matches(target, activeStream)
}

private fun AppRoute.Player.matches(
    target: PlaybackMetadataTarget,
    activeStream: ResolvedVideoStream,
): Boolean {
    return animeTitle == target.title &&
        (preferredQuality == target.preferredQuality || activeStream.isYummyFrame) &&
        video.isSameEpisodeAs(target.video) &&
        video.hasSameVoiceAs(target.video) &&
        video.matchesPlaybackMetadataSource(target.video) &&
        activeStream.url == target.streamUrl && activeStream.playbackGeneration == target.playbackGeneration
}

// PlaybackSourceState
internal fun Throwable.userMessage(): String {
    return message?.takeIf { it.isNotBlank() } ?: "Could not load data"
}

private const val PLAYBACK_SOURCE_RESOLVE_TIMEOUT_MS = 30_000L

internal class PlayerNoticeRuntime(
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val playbackPlayerErrorMessage: () -> String,
    private val playbackBufferingTimeoutMessage: () -> String,
) {
    private var playerNoticeId = 0L

    fun showTransientNotice(message: String) {
        updateState {
            it.copy(
                playerNotice = PlayerNotice(
                    id = ++playerNoticeId,
                    message = message,
                ),
            )
        }
    }

    fun playbackFailureReason(failure: PlaybackFailure): String =
        failure.userMessage(playbackPlayerErrorMessage, playbackBufferingTimeoutMessage)

}

// PlaybackActionRuntime
internal fun YummyDroidUiState.acceptsPlaybackCompletion(video: VideoVariant): Boolean {
    val playerRoute = route as? AppRoute.Player ?: return false
    return playerRoute.episodeResumeChoice == null && playerStream is LoadState.Ready &&
        playerRoute.video.matchesPlaybackMetadataSource(video)
}

internal class PlaybackActionRuntime(
    private val scope: CoroutineScope,
    private val repository: YummyAnimeRepository,
    private val playbackSessionCoordinator: PlaybackSessionCoordinator,
    private val animeMarkCoordinator: AnimeMarkCoordinator,
    private val playbackHistoryStateRuntime: PlaybackHistoryStateRuntime,
    private val playbackProgressStorage: PlaybackProgressStorage,
    private val historyAnimeCacheStorage: HistoryAnimeCacheStorage,
    private val playbackProgressOperations: ClientProgressDelivery,
    private val profilePlaybackHistoryCache: ProfilePlaybackHistoryCache,
    private val browseContentCoordinator: BrowseContentCoordinator,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val updateCachedPlaybackProgress: (PlaybackProgress, List<PlaybackProgress>) -> Unit,
    private val clearCachedPlaybackProgress: (Long) -> Unit,
    private val isActiveProfile: (Long) -> Boolean,
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val playbackFailureReason: (PlaybackFailure) -> String,
    private val openAnime: (animeId: Long, pushCurrent: Boolean) -> Unit,
    private val showNotice: (String) -> Unit,
    private val cachedPlaybackAnime: (Long) -> Anime? = { null },
    loadNextAnime: (suspend (Long, Boolean) -> LoadedAnimeDetails)? = null,
    private val cacheLoadedAnime: suspend (LoadedAnimeDetails) -> Unit = {},
) {
    private val playbackQualityPreferences = PlaybackQualityPreferences()
    private var playbackViewer: PlaybackProgressStorage.Viewer? = null
    private val episodeEdits = SerialStateOperationCoordinator()

    private val nextTitlePlayback = loadNextAnime?.let { load ->
        NextTitlePlaybackCoordinator(
            scope, currentState, updateState, load,
            startPlayback = ::startLoadedNextAnime,
            onUnavailable = { animeId -> openAnime(animeId, false) },
        )
    }

    fun cancelEpisodeEdits() = episodeEdits.cancel()

    fun onViewerChanged() {
        playbackViewer = null
        episodeEdits.cancel()
        nextTitlePlayback?.cancel()
        playbackSessionCoordinator.onViewerChanged()
        playbackQualityPreferences.clear()
    }

    private fun startLoadedNextAnime(loaded: LoadedAnimeDetails, firstVideo: VideoVariant) {
        updateState { state ->
            state.copy(
                route = AppRoute.Details(loaded.details.id),
                titleVisit = state.navigationBackStack.nextTitleVisit(loaded.details.id),
                playbackProgress = null, playbackHistory = emptyList(), playbackHistoryLoading = false,
                selectedVideoGroup = null, commentSubmission = null,
                detailsExtras = LoadState.Ready(AnimeDetailsExtras()), animeMark = LoadState.Ready(null),
                nextTitleSuggestion = null,
            ).withLoadedAnimeDetails(loaded.details.id, loaded)
        }
        playVideo(firstVideo, loaded.details.title)
        scope.launch { cacheLoadedAnime(loaded) }
    }

    fun confirmNextTitleSuggestion(requestId: Long) { nextTitlePlayback?.confirm(requestId) }
    fun dismissNextTitleSuggestion(requestId: Long) { nextTitlePlayback?.dismiss(requestId) }

    fun playVideo(video: VideoVariant) {
        val title = currentState().details.readyDataOrNull()?.title.orEmpty()
        playVideoAt(
            video = video,
            startPositionMs = 0L,
            titleOverride = title,
            preferredQuality = playbackQualityForAnime(video.animeId),
        )
    }

    fun playVideo(video: VideoVariant, animeTitle: String, startPositionMs: Long = 0L) {
        val title = animeTitle.ifBlank { currentState().details.readyDataOrNull()?.title.orEmpty() }
        playVideoAt(
            video = video,
            startPositionMs = startPositionMs,
            titleOverride = title,
            preferredQuality = playbackQualityForAnime(video.animeId),
        )
    }

    fun playVideoAt(video: VideoVariant, startPositionMs: Long) {
        val title = currentState().details.readyDataOrNull()?.title
            ?: (currentState().route as? AppRoute.Player)?.animeTitle
            ?: ""
        playVideoAt(
            video = video,
            startPositionMs = startPositionMs,
            titleOverride = title,
            preferredQuality = playbackQualityForAnime(video.animeId),
        )
    }

    fun playVideoAt(
        video: VideoVariant,
        startPositionMs: Long,
        titleOverride: String,
        preferredQuality: PreferredQuality,
    ) {
        playVideoAt(
            video = video,
            startPositionMs = startPositionMs,
            titleOverride = titleOverride,
            preferredQuality = preferredQuality,
            resumeChoicePositionMs = null,
        )
    }

    // The embedded player keeps the same input and generation for both of these changes.
    fun selectFrameSelection(change: PlayerSelection, generation: Long): Boolean {
        val state = currentState()
        val route = state.route as? AppRoute.Player ?: return false
        val stream = state.playerStream.readyDataOrNull() ?: return false
        if (!stream.isYummyFrame || stream.playbackGeneration != generation) return false
        if (route.episodeResumeChoice != null || route.resumeChoicePositionMs != null) return false
        if (change.kind == PlaybackChangeKind.Quality) {
            if (!route.video.matchesPlaybackMetadataSource(change.video)) return false
            playbackQualityPreferences.select(route.video.animeId, change.quality)
            updateState { it.copy(route = route.copy(preferredQuality = change.quality)) }
            return true
        }
        if (generation <= 0 || state.offlineTitleMode || yummyVoiceSwitch(route.video, stream.url, change) == null) return false
        val plan = state.planSelection(route, change) ?: return false
        if (plan.offer != null || plan.change != change) return false
        change.rememberPlaybackChange(playbackQualityPreferences, playbackSessionCoordinator::rememberManualSource)
        // The old URL's metadata result can no longer clear its loading flag.
        if (state.playbackMetadataLoading) playbackSessionCoordinator.cancelMetadataLoad()
        updateState {
            it.copy(
                route = route.copy(
                    video = change.video, startPositionMs = change.positionMs,
                    preferredQuality = change.quality, playWhenReady = change.playWhenReady,
                ),
                selectedVideoGroup = change.video.groupKey,
                playerStream = LoadState.Ready(stream.copy(url = change.video.url)),
            )
        }
        return true
    }

    private fun YummyDroidUiState.planSelection(route: AppRoute.Player, request: PlayerSelection) =
        route.video.planPlaybackChange(
            request, videos.readyListOrEmpty(),
            route.episodeResumeChoice != null || route.resumeChoicePositionMs != null,
            playbackSessionCoordinator.screenHeightPx(), playbackProgressStorage::readAnimeHistory,
        )

    fun selectPlayerVideo(request: PlayerSelection) {
        val state = currentState()
        val route = state.route as? AppRoute.Player ?: return
        val plan = state.planSelection(route, request) ?: return
        if (plan.offer != null) {
            updateState { it.copy(route = route.copy(
                episodeResumeChoice = plan.offer, playWhenReady = plan.change.previousPlayWhenReady,
            )) }
            return
        }
        val title = state.details.readyDataOrNull()?.takeIf { it.id == route.video.animeId }?.title
        applySelection(plan.change, title ?: route.animeTitle)
    }

    private fun applySelection(change: PlayerSelection, title: String) {
        change.rememberPlaybackChange(
            playbackQualityPreferences, playbackSessionCoordinator::rememberManualSource,
        )
        playVideoAt(
            video = change.video, startPositionMs = change.positionMs, titleOverride = title,
            preferredQuality = change.quality, playWhenReady = change.playWhenReady,
        )
    }

    fun choosePlayerResumePosition(startPositionMs: Long) {
        val route = currentState().route as? AppRoute.Player ?: return
        route.episodeResumeChoice?.let { choice ->
            applySelection(choice.confirmEpisode(route.video, startPositionMs, route.playWhenReady), route.animeTitle)
            return
        }
        updateState { state ->
            val route = state.route as? AppRoute.Player ?: return@updateState state
            if (route.resumeChoicePositionMs == null) return@updateState state
            state.copy(
                route = route.copy(
                    startPositionMs = startPositionMs.coerceAtLeast(0L),
                    resumeChoicePositionMs = null,
                ),
            )
        }
    }

    fun restorePlayer(route: AppRoute.Player) {
        startPlayback(route.playbackRequest())
    }

    fun retryVideo() {
        restorePlayer(currentState().route as? AppRoute.Player ?: return)
    }

    fun fallbackPlaybackSource(failedVideo: VideoVariant, playbackPositionMs: Long, failure: PlaybackFailure) {
        val reason = playbackFailureReason(failure)
        val outcome = playbackSessionCoordinator.handlePlaybackFailure(
            failedVideo = failedVideo,
            playbackPositionMs = playbackPositionMs,
            failure = failure,
            reason = reason,
        )
        if (outcome == PlaybackFailureOutcome.Failed) {
            showNotice((currentState().playerStream as? LoadState.Error)?.message.safePlaybackMessage() ?: reason)
        }
    }

    fun confirmPlaybackSource(video: VideoVariant) {
        val route = currentState().route as? AppRoute.Player ?: return
        if (!playbackSessionCoordinator.confirm(route.video, video)) return
        animeMarkCoordinator.maybeMarkWatching(video)
    }

    fun handlePlaybackEnded(video: VideoVariant) {
        val state = currentState()
        if (!state.acceptsPlaybackCompletion(video)) return
        val videos = state.videos.readyListOrEmpty()
        animeMarkCoordinator.maybeMarkWatchedOnCompletion(video, state)

        if (!video.hasFollowingEpisodeIn(videos)) {
            if (nextTitlePlayback?.onPlaybackCompleted(video) != true) openAnime(video.animeId, false)
        }
    }

    fun updatePendingPlaybackIntent(video: VideoVariant, playWhenReady: Boolean) {
        playbackSessionCoordinator.updatePendingPlaybackIntent(video, playWhenReady)
    }

    fun updatePendingPlaybackPosition(video: VideoVariant, positionMs: Long) {
        playbackSessionCoordinator.updatePendingPlaybackPosition(video, positionMs)
    }

    fun updatePendingRecoveryPosition(video: VideoVariant, positionMs: Long) {
        playbackSessionCoordinator.updatePendingRecoveryPosition(video, positionMs)
    }

    fun updatePendingRecoveryIntent(video: VideoVariant, playWhenReady: Boolean) {
        playbackSessionCoordinator.updatePendingRecoveryIntent(video, playWhenReady)
    }

    fun savePlaybackProgress(video: VideoVariant, positionMs: Long, durationMs: Long) {
        val viewer = playbackViewer ?: return
        val stateBeforeUpdate = currentState()
        if (viewer !== playbackProgressStorage.viewer || viewer.profileId != stateBeforeUpdate.auth.profile?.id) return
        val anime = stateBeforeUpdate.playbackAnimeSummary(video.animeId, cachedPlaybackAnime(video.animeId))
        val progress = PlaybackPosition(positionMs, durationMs)
            .toProgress(video, anime?.title.orEmpty(), anime?.posterUrl.orEmpty()) ?: return
        playbackSessionCoordinator.observePlaybackProgress(video, progress.positionMs)
        // Publish to the shared preference cache before exposing the new UI progress.
        // SharedPreferences.apply persists asynchronously; only remote work is debounced.
        val profileId = stateBeforeUpdate.auth.profile?.id
        val sessionRevision = stateBeforeUpdate.contentSessionRevision
        val remoteProgress = progress.sitePositions(video, stateBeforeUpdate.videos.readyListOrEmpty())
        val recorded = playbackProgressStorage.saveIfCurrent(viewer, progress, remoteProgress.map { it.videoId }) ?: return
        ContinueWidgetHistory.saved(profileId, progress)
        updateState { state -> state.withLocalPlaybackProgress(progress, anime) }
        updateCachedPlaybackProgress(progress, stateBeforeUpdate.playbackHistoryWith(progress))
        playbackProgressOperations.record(progress, scope) { lease ->
            val storedHistory = withContext(Dispatchers.IO) {
                anime?.let(historyAnimeCacheStorage::save)
                playbackProgressStorage.readAnimeHistory(video.animeId)
            }
            if (!lease.isCurrent || viewer !== playbackProgressStorage.viewer ||
                sessionRevision != currentState().contentSessionRevision
            ) return@record
            updateCachedPlaybackProgress(progress, storedHistory)
            updateState { state ->
                state.withStoredPlaybackHistory(video.animeId, storedHistory)
            }
            val change = recorded.change ?: return@record
            playbackHistoryStateRuntime.uploadPlaybackProgressToSite(change, viewer, sessionRevision, lease, storedHistory)
        }
    }

    fun setEpisodesWatched(videos: List<VideoVariant>, watched: Boolean) {
        val state = currentState()
        val viewer = playbackProgressStorage.viewer
        val commands = ClientHistoryCommands(state.contentContext(), state.historyMode)
        val edit = commands.episodes(
            (state.route as? AppRoute.Details)?.animeId, state.details.readyDataOrNull(),
            state.videos.readyListOrEmpty(), videos, watched,
        ) ?: return
        if (viewer.profileId != edit.viewer) return
        val title = edit.title
        playbackProgressOperations.cancel(title.id)
        episodeEdits.launch(scope) { lease ->
            edit.apply(
                state.playbackHistory,
                current = {
                    val latest = currentState()
                    lease.isCurrent && viewer === playbackProgressStorage.viewer &&
                        commands.isCurrent(latest.contentContext(), latest.historyMode)
                },
                persist = { targets, value ->
                    if (lease.isCurrent) playbackProgressStorage.setEpisodesWatchedIfCurrent(viewer, targets, value) else null
                },
                publish = { history ->
                    val latest = history.maxByOrNull { it.updatedAtMs }
                    if (latest == null) {
                        clearTitleCache(title.id)
                    } else {
                        profilePlaybackHistoryCache.replaceAnime(edit.viewer, title.id, history)
                        updateCachedPlaybackProgress(latest, history)
                        ContinueWidgetHistory.saved(edit.viewer, latest)
                        updateState {
                            it.withLocalPlaybackProgress(latest, title.toAnimeSummary()).withStoredPlaybackHistory(title.id, history)
                        }
                    }
                },
                synchronize = { playbackHistoryStateRuntime.syncPlaybackHistoryFromSite() },
            )
        }
    }

    fun resetAnimeWatchProgress(animeId: Long) {
        val state = currentState()
        val viewer = playbackProgressStorage.viewer
        if (animeId <= 0L || viewer.profileId != state.auth.profile?.id) return
        val commands = ClientHistoryCommands(state.contentContext(), state.historyMode)
        playbackProgressOperations.launchLatest(animeId, scope) { lease ->
            commands.reset(
                animeId, state.videos.readyListOrEmpty(), state.playbackHistory,
                current = {
                    val latest = currentState()
                    lease.isCurrent && viewer === playbackProgressStorage.viewer &&
                        commands.isCurrent(latest.contentContext(), latest.historyMode)
                },
                storedIds = {
                    withContext(Dispatchers.IO) { playbackProgressStorage.readAnimeHistory(animeId).map { it.videoId } }
                },
                persist = { ids, _ -> lease.isCurrent && playbackProgressStorage.clearAnimeIfCurrent(viewer, animeId, ids) },
                publish = { clearTitleCache(animeId) },
                synchronize = {
                    val profileId = checkNotNull(commands.account)
                    playbackProgressStorage.pendingReset(profileId, animeId)?.let {
                        deleteAnimeWatchProgressFromSite(it, viewer, lease)
                    }
                },
            )
        }
    }

    private fun playbackQualityForAnime(animeId: Long): PreferredQuality {
        return playbackQualityPreferences.forAnime(animeId, currentState().settings.defaultQuality)
    }

    private fun playVideoAt(
        video: VideoVariant,
        startPositionMs: Long,
        titleOverride: String,
        preferredQuality: PreferredQuality = currentState().settings.defaultQuality,
        resumeChoicePositionMs: Long? = null,
        playWhenReady: Boolean = true,
    ) {
        startPlayback(PlaybackSessionRequest(
            video = video,
            title = titleOverride,
            startPositionMs = startPositionMs,
            preferredQuality = preferredQuality,
            resumeChoicePositionMs = resumeChoicePositionMs,
            playWhenReady = playWhenReady,
        ))
    }

    private fun startPlayback(request: PlaybackSessionRequest) {
        playbackSessionCoordinator.resetRuntime()
        nextTitlePlayback?.cancel()
        playbackViewer = playbackProgressStorage.viewer
        playbackSessionCoordinator.play(request)
    }

    private suspend fun deleteAnimeWatchProgressFromSite(
        reset: PendingPlaybackChange,
        viewer: PlaybackProgressStorage.Viewer,
        lease: StateOperationLease,
    ) {
        fun current() = lease.isCurrent && viewer === playbackProgressStorage.viewer &&
            viewer.profileId == reset.profileId && isActiveProfile(reset.profileId) && currentState().canReceiveSiteHistory &&
            playbackProgressStorage.pendingReset(reset.profileId, reset.animeId) == reset

        val sent = runCatching {
            sendHistoryReset(
                reset = reset,
                current = ::current,
                delete = repository::deleteProfileProgress,
                markSent = { playbackProgressStorage.updatePending(it, it.markHistorySent()) },
            )
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            if (!current()) return
            if (requestCaptchaRetry(throwable) {
                if (current()) playbackProgressOperations.launchLatest(reset.animeId, scope) { retry ->
                    deleteAnimeWatchProgressFromSite(reset, viewer, retry)
                }
            }) return
            AppLog.w("YummyDroidHistory", "Failed to reset anime watch progress", throwable)
            showNotice(throwable.userMessage())
            return
        }
        if (sent && currentState().homeSection == BrowseSection.History) {
            browseContentCoordinator.loadHistory(force = true)
        }
    }

    private fun clearTitleCache(animeId: Long) {
        clearCachedPlaybackProgress(animeId)
        profilePlaybackHistoryCache.removeAnime(animeId)
        updateState { state -> state.withoutLocalPlaybackProgress(animeId) }
    }
}

internal fun shouldPublishPlaybackProgressToUi(route: AppRoute): Boolean = route !is AppRoute.Player

internal fun YummyDroidUiState.playbackHistoryWith(progress: PlaybackProgress): List<PlaybackProgress> {
    val history = playbackHistory.takeIf { details.readyDataOrNull()?.id == progress.animeId }.orEmpty()
    return history.recordingEpisode(progress)
}

internal fun YummyDroidUiState.playbackAnimeSummary(animeId: Long, cachedAnime: Anime?): Anime? =
    details.readyDataOrNull()?.takeIf { it.id == animeId }?.toAnimeSummary()
        ?: cachedAnime?.takeIf { it.id == animeId }
        ?: historyAnime.readyListOrEmpty().firstOrNull { it.id == animeId }
        ?: (playbackHistory + listOfNotNull(playbackProgress))
            .filter { it.animeId == animeId && it.animeTitle.isNotBlank() }
            .maxByOrNull { it.updatedAtMs }?.toAnimeSummary()

internal fun YummyDroidUiState.withLocalPlaybackProgress(
    progress: PlaybackProgress,
    anime: Anime?,
): YummyDroidUiState {
    if (!shouldPublishPlaybackProgressToUi(route)) return this
    val isCurrentAnime = details.readyDataOrNull()?.id == progress.animeId
    val known = historyStartedThrough[progress.animeId] ?: 0
    val started = progress.startedThroughAfter(historyProgress[progress.animeId], known)
    return copy(
        historyStartedThrough = if (started > known) historyStartedThrough + (progress.animeId to started) else historyStartedThrough,
        playbackProgress = if (isCurrentAnime) progress else playbackProgress,
        playbackHistory = if (isCurrentAnime) playbackHistoryWith(progress) else playbackHistory,
        historyAnime = historyAnime.updatedWithLocalHistorySnapshot(progress, anime),
        historyProgress = historyProgress + (progress.animeId to progress),
    )
}

internal fun YummyDroidUiState.withoutLocalPlaybackProgress(animeId: Long): YummyDroidUiState {
    val isCurrentDetails = (route as? AppRoute.Details)?.animeId == animeId || details.readyDataOrNull()?.id == animeId
    return copy(
        playbackProgress = if (isCurrentDetails) null else playbackProgress,
        playbackHistory = if (isCurrentDetails) emptyList() else playbackHistory,
        historyAnime = historyAnime.withoutAnime(animeId),
        historyProgress = historyProgress - animeId,
        historyStartedThrough = historyStartedThrough - animeId,
    )
}

internal fun YummyDroidUiState.withStoredPlaybackHistory(
    animeId: Long,
    history: List<PlaybackProgress>,
): YummyDroidUiState {
    if (!shouldPublishPlaybackProgressToUi(route)) return this
    if (details.readyDataOrNull()?.id != animeId) return this
    return copy(playbackHistory = history)
}

private fun LoadState<List<Anime>>.updatedWithLocalHistorySnapshot(
    progress: PlaybackProgress,
    anime: Anime?,
): LoadState<List<Anime>> {
    val summary = anime ?: readyListOrEmpty().firstOrNull { it.id == progress.animeId }
        ?: progress.toAnimeSummary()
    return when (this) {
        is LoadState.Ready -> LoadState.Ready(
            data.withLatestWatch(summary) { it.id },
        )

        else -> this
    }
}

private fun LoadState<List<Anime>>.withoutAnime(animeId: Long): LoadState<List<Anime>> {
    return when (this) {
        is LoadState.Ready -> LoadState.Ready(data.filterNot { it.id == animeId })
        else -> this
    }
}
