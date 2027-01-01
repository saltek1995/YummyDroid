package me.yummydroid.app

import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.offlineStatusKey
import me.yummydroid.app.ui.matchesProgressEpisode

public val BrowseFilters.preservesHistoryOrder: Boolean
    get() = !sortExplicitlySelected && sort == AnimeSort.Top && effectiveSortForward == AnimeSort.Top.forward

public fun PlaybackProgress.hasResumePosition(): Boolean =
    animeId > 0 && (videoId > 0 || episode.isNotBlank()) && PlaybackPosition(positionMs, durationMs).unfinished

public inline fun PlaybackProgress.canResume(
    policy: WatchedPolicy,
    summary: () -> Anime?,
): Boolean {
    if (!hasResumePosition()) return false
    if (!isEpisodeWatched(policy)) return true
    // The last available dub or download is not necessarily the series finale.
    val anime = summary() ?: return true
    return anime.id != animeId || !anime.isReleasedFinale(episode)
}

@PublishedApi
internal fun Anime.isReleasedFinale(episode: String): Boolean {
    if (status.offlineStatusKey() != "released") return false
    if (episodeCount > 0 && episodeAired > 0 && episodeCount != episodeAired) return false
    val finale = maxOf(episodeCount, episodeAired)
    return finale > 0 && episode.matchesProgressEpisode(finale.toString())
}

// Reduce before filtering. A completed finale rules out the entire title,
// including any older episode that was left unfinished.
fun Iterable<PlaybackProgress>.latestResumeCandidate(
    marks: Map<Long, UserAnimeMark>,
    policy: WatchedPolicy,
    readSummary: (Long) -> Anime?,
    hidden: Map<Long, Long> = emptyMap(),
    available: (PlaybackProgress) -> Boolean = { true },
): PlaybackProgress? = latestHistoryByAnime().firstOrNull { progress ->
    val id = progress.animeId
    !progress.hiddenOnHome(hidden) && marks[id]?.list != UserAnimeListMark.Watched && progress.canResume(policy) { readSummary(id) } &&
        available(progress)
}

fun PlaybackProgress?.currentResume(
    requested: PlaybackProgress,
    title: Anime,
    policy: WatchedPolicy,
    mark: UserAnimeMark?,
): PlaybackProgress? {
    if (this == null || animeId != requested.animeId || animeId != title.id || mark?.list == UserAnimeListMark.Watched) return null
    val sameEpisode = if (requested.episode.isBlank()) requested.videoId > 0 && requested.videoId == videoId
        else episode.matchesProgressEpisode(requested.episode)
    return takeIf { sameEpisode && canResume(policy) { title } }
}

// A provider can reuse a video ID. Do not resume a different episode at the saved timestamp.
public fun VideoVariant.matchesShelfProgress(progress: PlaybackProgress): Boolean {
    if (animeId != progress.animeId || animeId <= 0) return false
    if (progress.episode.isBlank() || episode.isBlank()) return id > 0 && id == progress.videoId
    return episode.matchesProgressEpisode(progress.episode) || matchingEpisodeKey.matchesProgressEpisode(progress.episode)
}

val BrowseFilters.historyFields: BrowseFilters
    get() = if (unfinishedOnly) copy(unfinishedOnly = false) else this

// Full-text aliases need the site. Plain title matches can be answered from the
// viewer's snapshot, including when offline. An empty scope never queries the catalog.
internal class HistorySelection(
    private val source: List<Anime>,
    query: String,
    filters: BrowseFilters,
) {
    val fields = filters.historyFields
    val term = query.trim()
    private fun String.normalized() = lowercase().replace('ё', 'е')
    private val local = when {
        source.isEmpty() -> emptyList()
        fields != BrowseFilters() -> null
        term.isBlank() -> source
        else -> {
            val words = term.normalized().split(' ').filter(String::isNotBlank)
            source.filter { anime ->
                val title = anime.title.normalized()
                words.all(title::contains)
            }.takeIf { it.isNotEmpty() || term.length < 2 }
        }
    }

    val needsLookup get() = local == null
    val ids: Set<Long> by lazy(LazyThreadSafetyMode.NONE) {
        source.mapNotNullTo(linkedSetOf()) { it.id.takeIf { id -> id > 0 } }
    }

    fun titles(matches: List<Anime>?): List<Anime> {
        if (local != null) return local
        val matching = matches.orEmpty().filter { it.id in ids }.distinctBy { it.id }
        if (!fields.preservesHistoryOrder) return matching
        val byId = matching.associateBy { it.id }
        return source.mapNotNull { byId[it.id] }.distinctBy { it.id }
    }
}

fun List<Anime>.unfinishedHistory(
    progress: Map<Long, PlaybackProgress>,
    marks: Map<Long, UserAnimeMark>,
    policy: WatchedPolicy,
): List<Anime> = filter { anime ->
    marks[anime.id]?.list != UserAnimeListMark.Watched && progress[anime.id]?.canResume(policy) { anime } == true
}
