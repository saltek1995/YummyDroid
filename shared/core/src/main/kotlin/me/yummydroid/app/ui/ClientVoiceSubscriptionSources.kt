package me.yummydroid.app.ui

import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.canShowVideoSubscriptions
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.siteVoiceOrderIndex

private fun VideoVariant.canSubscribe(animeId: Long) =
    this.animeId == animeId && id > 0 && subscriptionVoiceKey.isNotBlank()

fun AnimeDetails.canManageVoiceSubscriptions(videos: List<VideoVariant>, signedIn: Boolean): Boolean =
    signedIn && canShowVideoSubscriptions() && videos.any { it.canSubscribe(id) }

fun List<VideoVariant>.detailsSubscriptionSourceGroups(animeId: Long? = null): List<VideoVariant> {
    val order = siteVoiceOrderIndex()
    return filter { it.canSubscribe(animeId ?: it.animeId) }
        .groupBy(VideoVariant::subscriptionSourceKey).values
        .map { episodes ->
            val first = episodes.minWith(compareBy<VideoVariant> { it.index }.thenBy { it.id })
            first.copy(subscribed = episodes.any(VideoVariant::subscribed))
        }
        .sortedWith(compareBy<VideoVariant> { order[it.matchingVoiceKey] ?: Int.MAX_VALUE }
            .thenBy { it.subscriptionVoiceTitle }.thenBy { it.player })
}
