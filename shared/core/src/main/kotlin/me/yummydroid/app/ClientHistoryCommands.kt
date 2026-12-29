package me.yummydroid.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.VideoVariant

/** Permissions and ordering for a confirmed history change. The host serializes its own store. */
class ClientHistoryCommands(
    private val context: ContentContext,
    private val mode: SiteHistoryMode,
) {
    val account = context.profileId?.takeIf { it > 0 && mode.receive }
    private val syncNow get() = account != null && !context.offline

    fun isCurrent(latest: ContentContext, latestMode: SiteHistoryMode): Boolean =
        latest.profileId == context.profileId && latest.sessionRevision == context.sessionRevision &&
            latest.offline == context.offline && latestMode == mode

    fun episodes(
        activeTitle: Long?, title: AnimeDetails?, available: List<VideoVariant>,
        requested: List<VideoVariant>, watched: Boolean, nowMs: Long = System.currentTimeMillis(),
    ): EpisodeEdit? {
        val viewer = account ?: return null
        if (title == null || activeTitle != title.id || title.id <= 0 || requested.isEmpty()) return null
        return EpisodeEdit(viewer, title, available, requested, watched, nowMs)
    }

    inner class EpisodeEdit internal constructor(
        val viewer: Long,
        val title: AnimeDetails,
        private val available: List<VideoVariant>,
        private val requested: List<VideoVariant>,
        private val watched: Boolean,
        private val nowMs: Long,
    ) {
        internal fun targets(history: List<PlaybackProgress>) =
            episodeProgressTargets(title, available, history, requested, nowMs)

        suspend fun <T : Any> apply(
            history: List<PlaybackProgress>,
            current: () -> Boolean,
            persist: (Map<PlaybackProgress, List<Long>>, Boolean) -> T?,
            publish: (T) -> Unit,
            synchronize: suspend () -> Unit,
        ) {
            if (!current()) return
            val change = withContext(Dispatchers.IO) { targets(history) }
            if (change.isEmpty() || !current()) return
            val result = withContext(Dispatchers.IO) { persist(change, watched) } ?: return
            finish(current, { publish(result) }, synchronize)
        }
    }

    suspend fun reset(
        animeId: Long,
        videos: List<VideoVariant>,
        history: List<PlaybackProgress>,
        current: () -> Boolean,
        storedIds: suspend () -> List<Long>,
        persist: (ids: List<Long>, queueForAccount: Boolean) -> Boolean,
        publish: () -> Unit,
        synchronize: suspend () -> Unit,
    ) {
        if (animeId <= 0 || !current()) return
        val ids = resetVideoIds(animeId, videos, history, storedIds())
        currentCoroutineContext().ensureActive()
        if (!current()) return
        if (!withContext(Dispatchers.IO) { persist(ids, account != null) }) return
        finish(current, publish, synchronize)
    }

    private suspend fun finish(current: () -> Boolean, publish: () -> Unit, synchronize: suspend () -> Unit) {
        currentCoroutineContext().ensureActive()
        if (!current()) return
        publish()
        if (syncNow && current()) synchronize()
    }
}
