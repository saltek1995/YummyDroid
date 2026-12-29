package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.isSameSubscriptionTargetAs
import me.yummydroid.app.data.matchesVideo
import me.yummydroid.app.data.matchesVideoPlayer
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.profileDisplayKey

const val SUBSCRIPTION_ENABLE_FAILED_KEY = "subscription_enable_failed"
const val SUBSCRIPTION_DISABLE_FAILED_KEY = "subscription_disable_failed"
const val SUBSCRIPTION_TARGET_NOT_FOUND_KEY = "subscription_target_not_found"

fun VideoVariant.hasActiveVoiceSubscription(videos: List<VideoVariant>): Boolean {
    val targets = videos.filter { it.isSameSubscriptionTargetAs(this) }
    return if (targets.isEmpty()) subscribed else targets.any(VideoVariant::subscribed)
}

/** A confirmed change affects every episode of the same title, player and voice. */
class VoiceSubscriptionChange(val target: VideoVariant, val subscribed: Boolean) {
    fun applyTo(video: VideoVariant): VideoVariant =
        if (video.isSameSubscriptionTargetAs(target)) video.copy(subscribed = subscribed) else video

    fun applyTo(videos: List<VideoVariant>): List<VideoVariant> = videos.map { applyTo(it) }
}

data class VoiceSubscriptionEdit(
    val pending: VideoVariant? = null,
    val failed: VideoVariant? = null,
)

/** Reserve before entering a host queue. A second press cannot enqueue a reverse operation. */
class VoiceSubscriptionEdits(private val publish: (VoiceSubscriptionEdit) -> Unit) {
    private var active: Attempt? = null

    inner class Attempt internal constructor(private val row: VideoVariant) {
        fun finish(failed: Boolean = false) {
            synchronized(this@VoiceSubscriptionEdits) {
                if (active !== this) return
                active = null
                publish(VoiceSubscriptionEdit(failed = if (failed) row else null))
            }
        }
    }

    @Synchronized
    fun begin(row: VideoVariant): Attempt? {
        if (active != null) return null
        val attempt = Attempt(row)
        active = attempt
        publish(VoiceSubscriptionEdit(pending = row))
        return attempt
    }

    @Synchronized
    fun clear() {
        active = null
        publish(VoiceSubscriptionEdit())
    }
}

/** Per-viewer list. A failed refresh must not resurrect a confirmed removal. */
data class SubscriptionInboxState(
    val load: LoadState<List<VideoSubscription>> = LoadState.Ready(emptyList()),
    private val retained: List<VideoSubscription>? = null,
    val removing: Boolean = false,
) {
    val rows get() = load.readyDataOrNull() ?: retained
    val busy get() = removing || load == LoadState.Loading
    val error get() = (load as? LoadState.Error)?.message

    fun removed(subscription: VideoSubscription): SubscriptionInboxState {
        val key = subscription.profileDisplayKey
        val current = rows ?: return this
        return SubscriptionInboxState(LoadState.Ready(current.filterNot { it.profileDisplayKey == key }))
    }
}

class VideoSubscriptionCoordinator(
    private val fetchSubscriptions: suspend (Long) -> List<VideoSubscription>,
    private val fetchVideos: suspend (Long) -> List<VideoVariant>,
    private val subscribeVideo: suspend (Long) -> Boolean,
    private val unsubscribeVideo: suspend (Long) -> Boolean,
    private val deleteSubscription: suspend (VideoSubscription) -> Boolean,
) {
    private val operationMutex = Mutex()

    suspend fun loadSubscriptions(profileId: Long): List<VideoSubscription> =
        operationMutex.withLock { fetchSubscriptions(profileId) }

    suspend fun refreshInbox(
        profileId: Long,
        previous: SubscriptionInboxState,
        errorMessage: (Throwable) -> String,
        publish: (SubscriptionInboxState) -> Unit,
        onFailure: (Throwable) -> Unit = {},
    ) {
        val retained = previous.rows?.takeIf { it.isNotEmpty() }
        publish(SubscriptionInboxState(LoadState.Loading, retained))
        val rows = try {
            val result = loadSubscriptions(profileId)
            currentCoroutineContext().ensureActive()
            result
        } catch (failure: Exception) {
            // A covered screen may keep this inbox and cancel its composition. It must be
            // possible to refresh again when the user returns.
            if (failure is CancellationException || !currentCoroutineContext().isActive) {
                publish(previous)
                currentCoroutineContext().ensureActive()
                throw failure
            }
            publish(SubscriptionInboxState(LoadState.Error(errorMessage(failure)), retained))
            onFailure(failure)
            return
        }
        publish(SubscriptionInboxState(LoadState.Ready(rows)))
    }

    suspend fun toggle(video: VideoVariant, currentVideos: List<VideoVariant>): VoiceSubscriptionChange {
        val subscribe = !video.hasActiveVoiceSubscription(currentVideos)
        setSubscription(video.id, subscribe)
        return VoiceSubscriptionChange(video, subscribe)
    }

    suspend fun setSubscription(videoId: Long, subscribed: Boolean) = operationMutex.withLock {
        applySubscriptionState(videoId, subscribed)
    }

    suspend fun removeSubscription(
        subscription: VideoSubscription,
        fallbackVideos: List<VideoVariant> = emptyList(),
    ): Long = operationMutex.withLock {
        if (subscription.subscriptionId > 0) {
            check(deleteSubscription(subscription)) { SUBSCRIPTION_DISABLE_FAILED_KEY }
            subscription.videoId
        } else {
            val videoId = subscription.videoId.takeIf { it > 0L }
                ?: subscription.matchingVideoId(fallbackVideos)
                ?: subscription.matchingVideoId(fetchVideos(subscription.animeId))
                ?: error(SUBSCRIPTION_TARGET_NOT_FOUND_KEY)
            currentCoroutineContext().ensureActive()
            applySubscriptionState(videoId, subscribed = false)
            videoId
        }
    }

    private suspend fun applySubscriptionState(videoId: Long, subscribed: Boolean) {
        check(videoId > 0L) { SUBSCRIPTION_TARGET_NOT_FOUND_KEY }
        val confirmed = if (subscribed) subscribeVideo(videoId) else unsubscribeVideo(videoId)
        check(confirmed) { if (subscribed) SUBSCRIPTION_ENABLE_FAILED_KEY else SUBSCRIPTION_DISABLE_FAILED_KEY }
    }
}

fun VideoSubscription.removedVoiceChange(
    videoId: Long,
    videos: List<VideoVariant>,
): VoiceSubscriptionChange? {
    val target = videos.firstOrNull { videoId > 0 && it.id == videoId && it.animeId == animeId }
        ?: videos.firstOrNull(::matchesVideo)
        ?: return null
    return VoiceSubscriptionChange(target, subscribed = false)
}

private fun VideoSubscription.matchingVideoId(videos: List<VideoVariant>): Long? {
    if (animeId <= 0L) return null
    val candidates = videos.filter { it.id > 0L && matchesVideoPlayer(it) }
    // A player alone cannot distinguish multiple subscribed voices.
    val voice = matchingVoiceKey.ifBlank {
        candidates.filter { it.subscribed }.map { it.subscriptionVoiceKey }.distinct().singleOrNull() ?: return null
    }
    if (voice.isBlank()) return null
    return candidates.filter { it.subscriptionVoiceKey == voice }
        .minWithOrNull(compareBy<VideoVariant> { it.index }.thenBy(VideoVariant::id))?.id
}
