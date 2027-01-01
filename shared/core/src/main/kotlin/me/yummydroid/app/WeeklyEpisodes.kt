package me.yummydroid.app

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark

public data class ScheduledEpisode(val anime: Anime, val number: Int?, val time: ZonedDateTime)

public fun activeForEpisodes(mark: UserAnimeMark?, hasProgress: Boolean): Boolean = when (mark?.list) {
    UserAnimeListMark.Watched, UserAnimeListMark.Dropped, UserAnimeListMark.Postponed -> false
    UserAnimeListMark.Watching, UserAnimeListMark.Planned -> true
    null -> mark?.isFavorite == true || hasProgress
}

public val ScheduleAnime.hasNextBroadcast: Boolean
    get() = nextEpisodeAtSeconds > 0L && (totalEpisodes <= 0 || (airedEpisodes ?: 0) < totalEpisodes)

// The provider can supply a broadcast time without episode counts. Never guess a premiere in that case.
public fun ScheduleAnime.nextBroadcastNumber(): Int? {
    val aired = airedEpisodes ?: return null
    return when {
        !hasNextBroadcast -> null
        aired in 1 until Int.MAX_VALUE -> aired + 1
        aired == 0 && previousEpisodeAtSeconds <= 0L && totalEpisodes > 0 -> 1
        else -> null
    }
}

// Only numbered broadcasts are comparable. Special episodes may use non-numeric labels.
public fun String.startedEpisodeNumber(): Int? =
    trim().toDoubleOrNull()?.takeIf { it >= 1.0 && it <= Int.MAX_VALUE }?.toInt()

public fun Iterable<PlaybackProgress>.startedEpisodeNumbers(): Map<Long, Int> = buildMap {
    for (entry in this@startedEpisodeNumbers) {
        val number = entry.episode.startedEpisodeNumber() ?: continue
        if (number > (get(entry.animeId) ?: 0)) put(entry.animeId, number)
    }
}

/** History order determines resume, but the calendar needs the furthest started episode. */
fun viewerWeeklyEpisodes(
    schedule: List<ScheduleAnime>,
    today: LocalDate,
    zone: ZoneId,
    progress: Map<Long, PlaybackProgress>,
    startedThrough: Map<Long, Int>,
    marks: Map<Long, UserAnimeMark>,
    historyIds: Set<Long> = progress.keys,
    activePlayback: List<PlaybackProgress> = emptyList(),
): List<ScheduledEpisode> {
    if (schedule.isEmpty()) return emptyList()
    val current = viewerProgress(progress, historyIds, activePlayback)
    val started = if (startedThrough.keys.all(historyIds::contains)) startedThrough
        else startedThrough.filterKeys(historyIds::contains)
    return weeklyEpisodes(schedule, today, zone, current, started) { id ->
        activeForEpisodes(marks[id], hasProgress = id in current || id in historyIds)
    }
}

private fun viewerProgress(
    progress: Map<Long, PlaybackProgress>,
    historyIds: Set<Long>,
    activePlayback: List<PlaybackProgress>,
): Map<Long, PlaybackProgress> {
    if (activePlayback.isEmpty() && historyIds == progress.keys) return progress
    return buildMap {
        for ((id, entry) in progress) if (id in historyIds) put(id, entry)
        for (entry in activePlayback) {
            val previous = get(entry.animeId)
            if (previous == null || (entry.episode.startedEpisodeNumber() ?: 0) >
                (previous.episode.startedEpisodeNumber() ?: 0)
            ) put(entry.animeId, entry)
        }
    }
}

public fun weeklyEpisodes(
    schedule: List<ScheduleAnime>,
    today: LocalDate,
    zone: ZoneId,
    progress: Map<Long, PlaybackProgress>,
    startedThrough: Map<Long, Int> = emptyMap(),
    active: (Long) -> Boolean,
): List<ScheduledEpisode> {
    val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val start = monday.atStartOfDay(zone).toEpochSecond()
    val end = monday.plusWeeks(1).atStartOfDay(zone).toEpochSecond()
    return buildList<ScheduledEpisode> {
        for (item in schedule) {
            val id = item.anime.id
            if (id <= 0L || !active(id)) continue
            val lastStarted = maxOf(startedThrough[id] ?: 0, progress[id]?.episode?.startedEpisodeNumber() ?: 0)
            fun addEpisode(seconds: Long, number: Int?) {
                if (seconds <= 0L || seconds !in start until end) return
                if (number != null && number <= lastStarted) return
                add(ScheduledEpisode(item.anime, number, Instant.ofEpochSecond(seconds).atZone(zone)))
            }
            // Both timestamps may fall in this week. They describe broadcasts, never a particular dub.
            val aired = item.airedEpisodes
            addEpisode(item.previousEpisodeAtSeconds, aired?.takeIf { it > 0 })
            if (item.hasNextBroadcast) addEpisode(item.nextEpisodeAtSeconds, item.nextBroadcastNumber())
        }
    }.distinctBy { it.anime.id to it.time }
        .sortedWith(compareBy<ScheduledEpisode> { it.time }.thenBy { it.anime.title })
}
