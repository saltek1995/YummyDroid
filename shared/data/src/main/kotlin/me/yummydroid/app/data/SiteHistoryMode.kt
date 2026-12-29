package me.yummydroid.app.data

/** A missing preference permits reading an account's history, never automatic uploads. */
enum class SiteHistoryMode(val preference: Boolean?) {
    Disabled(false), Receive(null), Synchronize(true);

    val receive get() = this != Disabled
    val send get() = this == Synchronize

    fun withReceive(enabled: Boolean) = when {
        !enabled -> Disabled
        send -> Synchronize
        else -> Receive
    }

    fun withSend(enabled: Boolean) = when {
        enabled -> Synchronize
        receive -> Receive
        else -> Disabled
    }

    // Only the consent in effect at the time of the watch can create upload targets.
    // Keep a local position as an overlay until the site reports a more recent one.
    fun position(viewer: Long, progress: PlaybackProgress, mirrors: List<Long>): PendingPlaybackChange =
        if (send && progress.videoId > 0L && progress.durationMs > 0L) historyWrite(viewer, progress, mirrors)
        else PendingPlaybackChange(viewer, progress.animeId, progress, emptyList(), progress.updatedAtMs)

    companion object {
        fun restore(viewer: Long?, preference: Boolean?): SiteHistoryMode = when {
            viewer == null || viewer <= 0L || preference == false -> Disabled
            preference == true -> Synchronize
            else -> Receive
        }
    }
}
