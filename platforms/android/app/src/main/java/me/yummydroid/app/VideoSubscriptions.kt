package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant

internal fun YummyDroidUiState.withConfirmedVideoSubscription(
    target: VideoVariant,
    subscribed: Boolean,
): YummyDroidUiState = withConfirmedVideoSubscription(VoiceSubscriptionChange(target, subscribed))

private fun YummyDroidUiState.withConfirmedVideoSubscription(change: VoiceSubscriptionChange): YummyDroidUiState {
    val updatedVideos = when (val current = videos) {
        is LoadState.Ready -> LoadState.Ready(change.applyTo(current.data))
        LoadState.Loading, is LoadState.Error -> current
    }
    val updatedRoute = when (val current = route) {
        is AppRoute.Player -> current.copy(video = change.applyTo(current.video))
        AppRoute.Home, is AppRoute.Details -> current
    }
    return copy(route = updatedRoute, videos = updatedVideos)
}

/** Binds the shared operations to Android's viewer, details cache, playback route and captcha flow. */
internal class VideoSubscriptionStateCoordinator(
    private val scope: CoroutineScope,
    private val subscriptions: VideoSubscriptionCoordinator,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    private val requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    private val cacheDetailsRouteState: (Long) -> Unit,
    private val cacheCurrentDetailsRouteState: () -> Unit,
    private val showToggleNotice: (subscribed: Boolean) -> Unit,
    private val showErrorNotice: (String) -> Unit,
    private val errorMessage: (Throwable) -> String = { it.userMessage() },
    private val invalidateDetailsRouteState: (Long) -> Unit = {},
) {
    private val mutations = SerialStateOperationCoordinator()
    private val inbox = ClientSubscriptionInbox(
        subscriptions = subscriptions,
        viewer = { currentState().takeUnless { it.forcedOfflineMode }?.auth?.profile?.id },
        state = { currentState().globalSubscriptions },
        publish = { inbox ->
            val wasLoading = currentState().globalSubscriptions.load == LoadState.Loading
            updateState { it.copy(globalSubscriptions = inbox) }
            if (wasLoading && inbox.load is LoadState.Ready) cacheCurrentDetailsRouteState()
        },
        loadError = errorMessage,
        onRemoved = ::applyRemoval,
        onRemoveFailure = { failure, retry ->
            if (failure is CaptchaRequiredException) requestCaptchaRetry(failure, retry)
            else showErrorNotice(errorMessage(failure))
        },
        onLoadFailure = { failure, retry -> requestCaptchaRetry(failure, retry) },
        videos = { currentState().videos.readyListOrEmpty() },
        mutations = mutations,
    )
    private val edits = VoiceSubscriptionEdits { edit ->
        if (currentState().voiceEdit != edit) updateState { it.copy(voiceEdit = edit) }
    }
    var revision = 0L
        private set

    fun cancelPendingOperations() {
        edits.clear()
        inbox.cancel()
    }

    suspend fun clear() = cancelPendingOperations()

    private fun isActiveProfile(profileId: Long): Boolean {
        val state = currentState()
        return !state.forcedOfflineMode && state.auth.profile?.id == profileId
    }

    fun synchronize() = inbox.refresh(scope)

    private fun activeToggleViewer(): Long? {
        val state = currentState()
        if (state.forcedOfflineMode) return null
        val profileId = state.auth.profile?.id
        if (profileId == null) {
            updateState { it.copy(auth = it.auth.copy(error = AUTH_REQUIRED_ERROR_KEY)) }
        }
        return profileId
    }

    fun toggle(video: VideoVariant, showNotice: Boolean) {
        val profileId = activeToggleViewer() ?: return
        val attempt = edits.begin(video) ?: return
        mutations.launch(scope) {
            if (!isActiveProfile(profileId)) return@launch
            val change = try {
                subscriptions.toggle(video, currentState().videos.readyListOrEmpty())
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (!isActiveProfile(profileId)) return@launch
                attempt.finish(failed = true)
                handleToggleFailure(failure, profileId, video, showNotice)
                return@launch
            }
            currentCoroutineContext().ensureActive()
            if (!isActiveProfile(profileId)) return@launch
            revision++
            updateState { it.withConfirmedVideoSubscription(change) }
            if (showNotice) showToggleNotice(change.subscribed)
            cacheDetailsRouteState(video.animeId)
            synchronize()
        }.invokeOnCompletion { attempt.finish() }
    }

    private fun handleToggleFailure(failure: Exception, profileId: Long, video: VideoVariant, showNotice: Boolean) {
        if (failure is CaptchaRequiredException) {
            requestCaptchaRetry(failure) { if (isActiveProfile(profileId)) toggle(video, showNotice) }
        } else {
            showErrorNotice(errorMessage(failure))
        }
    }

    fun unsubscribe(subscription: VideoSubscription) = inbox.unsubscribe(scope, subscription)

    private fun applyRemoval(inbox: SubscriptionInboxState, subscription: VideoSubscription, videoId: Long) {
        revision++
        invalidateDetailsRouteState(subscription.animeId)
        updateState { current ->
            val videos = current.videos.readyListOrEmpty() + listOfNotNull((current.route as? AppRoute.Player)?.video)
            val change = subscription.removedVoiceChange(videoId, videos)
            val updated = if (change == null) current else current.withConfirmedVideoSubscription(change)
            updated.copy(globalSubscriptions = inbox)
        }
        cacheDetailsRouteState(subscription.animeId)
    }
}
