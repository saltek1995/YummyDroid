package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.isSameSubscriptionTargetAs
import me.yummydroid.app.data.matchesVideo
import me.yummydroid.app.data.matchesVideoPlayer
import me.yummydroid.app.data.matchingVoiceKey

// VideoSubscriptionCoordinator
internal class VideoSubscriptionCoordinator(
    private val fetchSubscriptions: suspend (Long) -> List<VideoSubscription>,
    private val fetchVideos: suspend (Long) -> List<VideoVariant>,
    private val subscribeVideo: suspend (Long) -> Boolean,
    private val unsubscribeVideo: suspend (Long) -> Boolean,
    private val deleteSubscription: suspend (VideoSubscription) -> Boolean,
) {
    private val operationMutex = Mutex()

    suspend fun setSubscription(
        videoId: Long,
        subscribed: Boolean,
    ) = operationMutex.withLock {
        applySubscriptionState(videoId, subscribed)
    }

    suspend fun loadSubscriptions(profileId: Long): List<VideoSubscription> = operationMutex.withLock {
        fetchSubscriptions(profileId)
    }

    suspend fun removeSubscription(
        subscription: VideoSubscription,
        fallbackVideos: List<VideoVariant>,
    ): Long = operationMutex.withLock {
        if (subscription.subscriptionId > 0) {
            if (!deleteSubscription(subscription)) throw IllegalStateException(SUBSCRIPTION_DISABLE_FAILED_KEY)
            subscription.videoId
        } else {
            val videoId = resolveRemovalVideoId(subscription, fallbackVideos)
            applySubscriptionState(videoId, subscribed = false)
            videoId
        }
    }

    private suspend fun resolveRemovalVideoId(
        subscription: VideoSubscription,
        fallbackVideos: List<VideoVariant>,
    ): Long {
        subscription.videoId.takeIf { it > 0L }?.let { return it }
        subscription.matchingVideoId(fallbackVideos)?.let { return it }
        return subscription.matchingVideoId(fetchVideos(subscription.animeId))
            ?: throw IllegalStateException(SUBSCRIPTION_TARGET_NOT_FOUND_KEY)
    }

    private suspend fun applySubscriptionState(videoId: Long, subscribed: Boolean) {
        if (videoId <= 0L) throw IllegalStateException(SUBSCRIPTION_TARGET_NOT_FOUND_KEY)
        val updated = if (subscribed) {
            subscribeVideo(videoId)
        } else {
            unsubscribeVideo(videoId)
        }
        if (!updated) {
            throw IllegalStateException(
                if (subscribed) SUBSCRIPTION_ENABLE_FAILED_KEY else SUBSCRIPTION_DISABLE_FAILED_KEY,
            )
        }
    }
}

private fun VideoSubscription.matchingVideoId(videos: List<VideoVariant>): Long? {
    if (animeId <= 0L) return null
    val candidates = videos
        .filter { video -> video.animeId == animeId && video.id > 0L }
        .filter(::matchesVideoPlayer)
    val voice = matchingVoiceKey.ifBlank {
        candidates.filter { it.subscribed }.map { it.subscriptionVoiceKey }.distinct().singleOrNull() ?: return null
    }
    if (voice.isBlank()) return null
    return candidates.filter { it.subscriptionVoiceKey == voice }
        .minWithOrNull(compareBy<VideoVariant> { it.index }.thenBy(VideoVariant::id))?.id
}

// VideoSubscriptionPublishedState
internal fun YummyDroidUiState.withPublishedVideoSubscriptions(
    subscriptions: List<VideoSubscription>,
): YummyDroidUiState {
    return copy(globalSubscriptions = LoadState.Ready(subscriptions))
}

internal fun YummyDroidUiState.withConfirmedVideoSubscription(
    target: VideoVariant,
    subscribed: Boolean,
): YummyDroidUiState {
    fun VideoVariant.withConfirmedState(): VideoVariant {
        return if (isSameSubscriptionTargetAs(target)) copy(subscribed = subscribed) else this
    }

    val updatedVideos = when (val currentVideos = videos) {
        is LoadState.Ready -> LoadState.Ready(currentVideos.data.map(VideoVariant::withConfirmedState))
        LoadState.Loading,
        is LoadState.Error,
        -> currentVideos
    }
    val updatedRoute = when (val currentRoute = route) {
        is AppRoute.Player -> currentRoute.copy(video = currentRoute.video.withConfirmedState())
        AppRoute.Home,
        is AppRoute.Details,
        -> currentRoute
    }
    return copy(route = updatedRoute, videos = updatedVideos)
}

// VideoSubscriptionStateCoordinator
internal class VideoSubscriptionStateCoordinator(
    scope: CoroutineScope,
    private val subscriptions: VideoSubscriptionCoordinator,
    currentState: () -> YummyDroidUiState,
    updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    cacheDetailsRouteState: (Long) -> Unit,
    cacheCurrentDetailsRouteState: () -> Unit,
    showToggleNotice: (subscribed: Boolean) -> Unit,
    showErrorNotice: (String) -> Unit,
    errorMessage: (Throwable) -> String = { it.userMessage() },
    invalidateDetailsRouteState: (Long) -> Unit = {},
) {
    private val store = VideoSubscriptionStateStore(
        subscriptions = subscriptions,
        currentState = currentState,
        updateState = updateState,
        requestCaptchaRetry = requestCaptchaRetry,
        cacheDetailsRouteState = cacheDetailsRouteState,
        cacheCurrentDetailsRouteState = cacheCurrentDetailsRouteState,
        showToggleNotice = showToggleNotice,
        showErrorNotice = showErrorNotice,
        errorMessage = errorMessage,
        invalidateDetailsRouteState = invalidateDetailsRouteState,
    )
    private val mutationRunner = VideoSubscriptionMutationRunner(scope)
    val revision: Long get() = store.revision
    private val synchronization = VideoSubscriptionSynchronization(scope, store)
    private val toggle = VideoSubscriptionToggle(
        store = store,
        mutationRunner = mutationRunner,
        synchronize = synchronization::synchronize,
    )
    private val unsubscriber = VideoSubscriptionUnsubscriber(
        store = store,
        mutationRunner = mutationRunner,
        synchronize = synchronization::synchronize,
    )

    fun cancelPendingOperations() {
        synchronization.clear()
        mutationRunner.clear()
    }

    suspend fun clear() {
        cancelPendingOperations()
    }

    fun synchronize() {
        synchronization.synchronize()
    }

    fun publish(resolved: List<VideoSubscription>) {
        store.publish(resolved)
    }

    fun toggle(video: VideoVariant, showNotice: Boolean) {
        toggle.toggle(video, showNotice)
    }

    fun unsubscribe(subscription: VideoSubscription) {
        unsubscriber.unsubscribe(subscription)
    }
}

// VideoSubscriptionStateStore
internal class VideoSubscriptionStateStore(
    val subscriptions: VideoSubscriptionCoordinator,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val cacheDetailsRouteState: (Long) -> Unit,
    private val cacheCurrentDetailsRouteState: () -> Unit,
    private val showToggleNotice: (subscribed: Boolean) -> Unit,
    private val showErrorNotice: (String) -> Unit,
    val errorMessage: (Throwable) -> String,
    private val invalidateDetailsRouteState: (Long) -> Unit = {},
) {
    fun current(): YummyDroidUiState = currentState()

    var revision = 0L
        private set

    fun update(transform: (YummyDroidUiState) -> YummyDroidUiState) {
        updateState(transform)
    }

    fun publish(resolved: List<VideoSubscription>) {
        updateState { state ->
            state.withPublishedVideoSubscriptions(resolved)
        }
        cacheCurrentDetailsRouteState()
    }

    fun confirmVideoSubscription(video: VideoVariant, subscribed: Boolean) {
        revision++
        updateState { state -> state.withConfirmedVideoSubscription(video, subscribed) }
    }

    fun confirmRemovedSubscription(subscription: VideoSubscription, videoId: Long) {
        revision++
        invalidateDetailsRouteState(subscription.animeId)
        updateState { state ->
            val candidates = state.videos.readyListOrEmpty() + listOfNotNull((state.route as? AppRoute.Player)?.video)
            val target = candidates.firstOrNull { videoId > 0 && it.id == videoId && it.animeId == subscription.animeId }
                ?: candidates.firstOrNull(subscription::matchesVideo)
            if (target != null) state.withConfirmedVideoSubscription(target, false) else state
        }
        cacheDetailsRouteState(subscription.animeId)
    }

    fun isActiveProfile(profileId: Long): Boolean {
        val state = currentState()
        return !state.forcedOfflineMode && state.auth.profile?.id == profileId
    }

    fun requestRetry(throwable: Throwable, retry: suspend () -> Unit): Boolean {
        return requestCaptchaRetry(throwable, retry)
    }

    fun cacheDetails(animeId: Long) {
        cacheDetailsRouteState(animeId)
    }

    fun showNotice(subscribed: Boolean) {
        showToggleNotice(subscribed)
    }

    fun showError(message: String) {
        showErrorNotice(message)
    }
}

// VideoSubscriptionSynchronization
internal class VideoSubscriptionSynchronization(
    private val scope: CoroutineScope,
    private val store: VideoSubscriptionStateStore,
) {
    private val operations = LatestStateOperationCoordinator()

    fun clear() {
        operations.cancel()
    }

    fun synchronize() {
        clear()
        val state = store.current()
        val profileId = state.auth.profile?.id
        if (state.forcedOfflineMode || profileId == null) {
            store.update { it.copy(globalSubscriptions = LoadState.Ready(emptyList())) }
            return
        }

        store.update { it.copy(globalSubscriptions = LoadState.Loading) }
        operations.launchLatest(scope) { lease ->
            synchronize(profileId, lease)
        }
    }

    private suspend fun synchronize(profileId: Long, lease: StateOperationLease) {
        try {
            val resolved = store.subscriptions.loadSubscriptions(profileId)
            if (lease.isCurrent && store.isActiveProfile(profileId)) store.publish(resolved)
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
            if (!lease.isCurrent || !store.isActiveProfile(profileId)) return
            store.update {
                it.copy(globalSubscriptions = LoadState.Error(store.errorMessage(throwable)))
            }
            store.requestRetry(throwable) { if (store.isActiveProfile(profileId)) synchronize() }
        }
    }
}

// VideoSubscriptionMutationRunner
internal class VideoSubscriptionMutationRunner(
    private val scope: CoroutineScope,
) {
    private val operations = SerialStateOperationCoordinator()

    fun clear() = operations.cancel()

    fun launch(block: suspend () -> Unit) {
        operations.launch(scope) { block() }
    }
}

// VideoSubscriptionToggle
internal class VideoSubscriptionToggle(
    private val store: VideoSubscriptionStateStore,
    private val mutationRunner: VideoSubscriptionMutationRunner,
    private val synchronize: () -> Unit,
) {
    fun toggle(video: VideoVariant, showNotice: Boolean) {
        val request = createRequest(video, showNotice) ?: return
        mutationRunner.launch { process(request) }
    }

    private fun createRequest(video: VideoVariant, showNotice: Boolean): ToggleRequest? {
        val state = store.current()
        if (state.forcedOfflineMode) return null
        val profileId = state.auth.profile?.id
        if (profileId == null) {
            store.update { it.copy(auth = it.auth.copy(error = AUTH_REQUIRED_ERROR_KEY)) }
            return null
        }
        return ToggleRequest(
            video = video,
            showNotice = showNotice,
            profileId = profileId,
        )
    }

    private suspend fun process(request: ToggleRequest) {
        if (!store.isActiveProfile(request.profileId)) return
        val currentVideos = store.current().videos.readyListOrEmpty()
        val currentTargets = currentVideos.filter { video -> video.isSameSubscriptionTargetAs(request.video) }
        val currentlySubscribed = currentTargets
            .takeIf(List<VideoVariant>::isNotEmpty)
            ?.any(VideoVariant::subscribed)
            ?: request.video.subscribed
        val shouldSubscribe = !currentlySubscribed
        commit(request, request.video.id, shouldSubscribe)
    }

    private suspend fun commit(
        request: ToggleRequest,
        videoId: Long,
        shouldSubscribe: Boolean,
    ) {
        try {
            store.subscriptions.setSubscription(
                videoId = videoId,
                subscribed = shouldSubscribe,
            )
            if (!store.isActiveProfile(request.profileId)) return
            store.confirmVideoSubscription(request.video, shouldSubscribe)
            if (request.showNotice) store.showNotice(shouldSubscribe)
            store.cacheDetails(request.video.animeId)
            synchronize()
        } catch (throwable: Throwable) {
            handleFailure(request, throwable)
        }
    }

    private fun handleFailure(
        request: ToggleRequest,
        throwable: Throwable,
    ) {
        if (throwable is CancellationException) throw throwable
        if (!store.isActiveProfile(request.profileId)) return
        if (throwable is CaptchaRequiredException) {
            store.requestRetry(throwable) {
                if (store.isActiveProfile(request.profileId)) toggle(request.video, request.showNotice)
            }
            return
        }
        store.showError(store.errorMessage(throwable))
    }
}

private data class ToggleRequest(
    val video: VideoVariant,
    val showNotice: Boolean,
    val profileId: Long,
)

// VideoSubscriptionUnsubscriber
internal class VideoSubscriptionUnsubscriber(
    private val store: VideoSubscriptionStateStore,
    private val mutationRunner: VideoSubscriptionMutationRunner,
    private val synchronize: () -> Unit,
) {
    fun unsubscribe(subscription: VideoSubscription) {
        val state = store.current()
        val profileId = state.auth.profile?.id
        if (state.forcedOfflineMode || profileId == null) return

        mutationRunner.launch {
            if (!store.isActiveProfile(profileId)) return@launch
            val videoId = try {
                store.subscriptions.removeSubscription(
                    subscription = subscription,
                    fallbackVideos = store.current().videos.readyListOrEmpty(),
                )
            } catch (throwable: Throwable) {
                handleFailure(subscription, profileId, throwable)
                return@launch
            }
            if (!store.isActiveProfile(profileId)) return@launch
            store.confirmRemovedSubscription(subscription, videoId)
            // A captcha or error refreshing the list must only retry the GET.
            synchronize()
        }
    }

    private fun handleFailure(
        subscription: VideoSubscription,
        profileId: Long,
        throwable: Throwable,
    ) {
        if (throwable is CancellationException) throw throwable
        if (!store.isActiveProfile(profileId)) return
        synchronize()
        if (throwable is CaptchaRequiredException) {
            store.requestRetry(throwable) { if (store.isActiveProfile(profileId)) unsubscribe(subscription) }
        } else {
            store.showError(store.errorMessage(throwable))
        }
    }
}
