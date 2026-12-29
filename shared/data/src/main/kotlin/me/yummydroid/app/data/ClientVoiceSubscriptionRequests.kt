package me.yummydroid.app.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Some older accounts list only a player. Share one details request across all its rows for a title. */
suspend fun YummyAnimeApi.resolvedVideoSubscriptions(
    userId: Long,
    token: String,
): List<VideoSubscription> {
    val subscriptions = getVideoSubscriptions(userId, token)
    val missing = subscriptions.asSequence()
        .filter { it.subscriptionId <= 0L && it.matchingVoiceKey.isBlank() }
        .map(VideoSubscription::animeId)
        .filter { it > 0L }
        .distinct()
        .toList()
    val requests = Semaphore(3)
    val videos = coroutineScope {
        missing.map { animeId ->
            async {
                requests.withPermit {
                    try {
                        animeId to getVideos(animeId, token)
                    } catch (failure: Exception) {
                        failure.throwIfCancellation()
                        if (failure.isUnauthorizedApiError()) throw failure
                        // Keep the unresolved player so a later lookup can retry it.
                        animeId to emptyList<VideoVariant>()
                    }
                }
            }
        }.awaitAll().toMap()
    }
    return subscriptions.withResolvedSubscriptionVoices(videos)
}
