package me.yummydroid.app

import me.yummydroid.app.data.normalizedForHistory
import kotlinx.serialization.Serializable
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingEpisodeKey

@Serializable
data class PlaybackPosition(val positionMs: Long, val durationMs: Long) {
    val unfinished: Boolean get() = positionMs > 0L && (durationMs <= 0L || positionMs < durationMs)

    // Explicit episode selection allows replaying the last few seconds. The history
    // banner and an in-session return to an episode require an unfinished position.
    val safeResumePositionMs: Long?
        get() {
            val target = if (durationMs > 0L) minOf(positionMs, durationMs - 5_000L) else positionMs
            return target.takeIf { it > 0L }
        }

    private fun validated(allowReset: Boolean): PlaybackPosition? {
        if (positionMs < 0L || positionMs == 0L && !allowReset) return null
        return if (durationMs < 0L) copy(durationMs = 0L) else this
    }

    fun toProgress(
        video: VideoVariant,
        animeTitle: String,
        posterUrl: String,
        updatedAtMs: Long = nextPlaybackTime(),
    ): PlaybackProgress? {
        if (video.animeId <= 0L) return null
        val saved = validated(allowReset = true) ?: return null
        return PlaybackProgress(
            animeId = video.animeId,
            videoId = video.id,
            animeTitle = animeTitle,
            posterUrl = posterUrl,
            groupKey = video.groupKey,
            episode = video.episode.ifBlank { video.matchingEpisodeKey },
            positionMs = saved.positionMs,
            durationMs = saved.durationMs,
            updatedAtMs = updatedAtMs,
        ).normalizedForHistory()
    }

    companion object {
        // Preserve callback order across episodes, even on coarse system clocks.
        private var lastTime = 0L

        @Synchronized
        private fun nextPlaybackTime(): Long {
            val now = System.currentTimeMillis()
            lastTime = if (now in (lastTime - 999L)..lastTime) lastTime + 1L else now
            return lastTime
        }

        // A newly opened player can report zero before playback. A deliberate seek
        // or a reset of an existing position must still replace history with zero.
        fun observed(positionMs: Long, durationMs: Long, allowReset: Boolean = false): PlaybackPosition? =
            PlaybackPosition(positionMs, durationMs).validated(allowReset)

        // An explicit end event may precede the last timestamp. If duration is
        // unknown, only a positive final timestamp can establish completion.
        fun completed(positionMs: Long, durationMs: Long): PlaybackPosition? {
            val end = durationMs.takeIf { it > 0L } ?: positionMs
            return observed(end, end)
        }
    }
}

/** Some players report positions without indicating whether the user sought to zero. */
class PlaybackProgressSession<K>(initial: K, fromMs: Long, hasSavedPosition: Boolean = false) {
    private val started = mutableSetOf<K>().apply {
        if (fromMs > 0L || hasSavedPosition) add(initial)
    }

    fun record(key: K, positionMs: Long, durationMs: Long): PlaybackPosition? {
        if (durationMs < 0L) return null
        val position = PlaybackPosition.observed(positionMs, durationMs, allowReset = key in started) ?: return null
        started.add(key)
        return position
    }
}

/** Native end events can arrive one timestamp before the duration. Persist
 * completion while the episode still owns the session, then navigate. */
fun finishPlayback(
    positionMs: Long,
    durationMs: Long,
    publish: (Long, Long) -> Unit,
    ended: () -> Unit,
) {
    PlaybackPosition.completed(positionMs, durationMs)?.let { publish(it.positionMs, it.durationMs) }
    ended()
}
