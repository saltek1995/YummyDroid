package me.yummydroid.app

import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.MarkIntent
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.isFullyReleased

/** Call on confirmed playback start or end. Deferred list edits belong to the viewer and take priority. */
fun automaticPlaybackMark(
    settings: AppSettings,
    video: VideoVariant,
    details: AnimeDetails?,
    videos: List<VideoVariant>,
    completed: Boolean,
    authenticated: Boolean,
    online: Boolean,
    edits: AccountEditState,
): MarkIntent.ListMark? {
    if (!authenticated || !online) return null
    if (video.animeId <= 0L || edits.blocksAutomaticMark(video.animeId)) return null
    if (!completed) {
        if (!settings.autoMarkWatchingOnPlayback) return null
        // The controller also checks this intent after loading an unknown mark.
        return MarkIntent.ListMark(UserAnimeListMark.Watching, preserveWatched = true)
    }
    return settings.completedMark(video, details, videos)
}

private fun AccountEditState.blocksAutomaticMark(animeId: Long): Boolean =
    loading || syncing || pending.any { it is OfflineAccountAction.ListMark && it.animeId == animeId }

private fun AppSettings.completedMark(
    video: VideoVariant, details: AnimeDetails?, videos: List<VideoVariant>,
): MarkIntent.ListMark? {
    if (!autoMarkWatchedOnCompletedFinalEpisode || details == null) return null
    if (!details.isFullyReleased() || !video.isFinalEpisodeFor(details, videos)) return null
    return MarkIntent.ListMark(UserAnimeListMark.Watched)
}
