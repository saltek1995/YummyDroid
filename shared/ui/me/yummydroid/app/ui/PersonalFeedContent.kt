package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.R
import me.yummydroid.app.FeedSection
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LoadState
import me.yummydroid.app.ScheduledEpisode
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeCollectionSummary
import me.yummydroid.app.data.PersonalFeedPicks
import me.yummydroid.app.data.PersonalFeedSource
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.hasNextBroadcast
import me.yummydroid.app.nextBroadcastNumber

private const val FeedPageSize = 12

internal sealed interface FeedCard {
    val id: Long

    data class Title(
        val anime: Anime,
        val progress: PlaybackProgress? = null,
        val airing: ScheduledEpisode? = null,
    ) : FeedCard {
        override val id get() = anime.id
    }

    data class Collection(val summary: AnimeCollectionSummary) : FeedCard {
        override val id get() = summary.id
    }
}

private inline fun <T> LoadState<T>.cards(transform: (T) -> List<FeedCard>): LoadState<List<FeedCard>> = when (this) {
    is LoadState.Ready -> LoadState.Ready(transform(data).filter { it.id > 0 }.distinctBy { it.id }.take(FeedPageSize))
    is LoadState.Error -> this
    LoadState.Loading -> LoadState.Loading
}

internal fun feedSchedule(schedule: List<ScheduleAnime>, now: Instant, zone: ZoneId): List<FeedCard.Title> =
    schedule.asSequence().filter { it.hasNextBroadcast && it.nextEpisodeAtSeconds >= now.epochSecond }
        .sortedBy { it.nextEpisodeAtSeconds }.distinctBy { it.anime.id }.take(FeedPageSize)
        .map {
            val time = Instant.ofEpochSecond(it.nextEpisodeAtSeconds).atZone(zone)
            FeedCard.Title(it.anime, airing = ScheduledEpisode(it.anime, it.nextBroadcastNumber(), time))
        }.toList()

// A child title or collection can unmount the grid. Reuse completed requests only,
// so that cancellation while leaving the feed cannot strand a row in Loading.
internal class FeedPage<T> {
    private var loaded by mutableIntStateOf(-1)
    private var page by mutableStateOf<LoadState<T>>(LoadState.Loading)

    @Composable
    fun read(enabled: Boolean, revision: Int, load: suspend () -> T): LoadState<T> {
        if (enabled && loaded != revision) LaunchedEffect(this, revision) {
            page = try {
                LoadState.Ready(withContext(Dispatchers.IO) { load() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                LoadState.Error("")
            }
            loaded = revision
        }
        return if (loaded == revision) page else LoadState.Loading
    }
}

internal class PersonalFeedSession(
    val grid: LazyGridState = LazyGridState(),
    openedCard: MutableState<Pair<FeedSection, Long>?> = mutableStateOf(null),
    editor: MutableState<Boolean> = mutableStateOf(false),
) {
    var editing by editor
    var opened by openedCard
    var openedSection by mutableStateOf<FeedSection?>(null)
    var requested by mutableStateOf(emptySet<FeedSection>())
    val counts = mutableStateMapOf<Long, Int>()
    val retained = mutableStateMapOf<FeedSection, List<FeedCard>>()
    val schedule = FeedPage<List<ScheduleAnime>>()
    val picks = FeedPage<PersonalFeedPicks>()
    val latest = FeedPage<List<Anime>>()
    val collections = FeedPage<List<AnimeCollectionSummary>>()
    val library = FeedPage<List<Anime>>()
    var historyRevision = -1
    var revision by mutableIntStateOf(0)
        private set

    var collectionRevision by mutableIntStateOf(0)
        private set

    fun toolbarTools() = ShelfPageTools(
        action = ShelfPageAction(::refresh),
        leading = ShelfPageAction({ editing = true }, Icons.Default.Tune, R.string.personal_feed_customize),
        focusOnEntry = opened == null && openedSection == null,
    )

    fun refresh() {
        collectionRevision++
        counts.clear()
        revision++
    }

    fun collectionChanged(id: Long) {
        counts.remove(id)
        collectionRevision++
    }
}

@Composable
internal fun personalFeedContent(
    session: PersonalFeedSession,
    source: PersonalFeedSource,
    cachedSchedule: List<ScheduleAnime>?,
    history: LoadState<List<Anime>>,
    progress: Map<Long, PlaybackProgress>,
    loadHistory: (Boolean) -> Unit,
): Map<FeedSection, LoadState<List<FeedCard>>> {
    val sections = session.requested
    val revision = session.revision
    if (FeedSection.History in sections) LaunchedEffect(session, revision) {
        if (session.historyRevision != revision) {
            loadHistory(revision > 0)
            session.historyRevision = revision
        }
    }
    val schedule = if (cachedSchedule != null && revision == 0) LoadState.Ready(cachedSchedule) else {
        session.schedule.read(FeedSection.Schedule in sections, revision, source.schedule)
    }
    val picks = session.picks.read(FeedSection.Recommendations in sections || FeedSection.Upcoming in sections, revision) {
        source.picks()
    }
    val latest = session.latest.read(FeedSection.Latest in sections, revision) {
        source.titles(checkNotNull(CatalogTarget.Latest.selection).filters, FeedPageSize)
    }
    val collections = session.collections.read(FeedSection.Collections in sections, session.collectionRevision) {
        source.collections(FeedPageSize)
    }
    val library = session.library.read(FeedSection.Library in sections && source.viewer != null, revision) {
        source.titles(checkNotNull(LibrarySection.All.filters), FeedPageSize)
    }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    return remember(
        sections, schedule, picks, latest, collections, library, zone, today,
        history, progress,
    ) {
        sections.associateWith { section ->
            when (section) {
                FeedSection.History -> history.cards { list ->
                    list.take(FeedPageSize).map { FeedCard.Title(it, progress[it.id]) }
                }
                FeedSection.Schedule -> schedule.cards { feedSchedule(it, Instant.now(), zone) }
                FeedSection.Latest -> latest.cards { list -> list.map { FeedCard.Title(it) } }
                FeedSection.Recommendations -> picks.cards { feed -> feed.recommendations.map { FeedCard.Title(it) } }
                FeedSection.Upcoming -> picks.cards { feed -> feed.upcoming.map { FeedCard.Title(it) } }
                FeedSection.Collections -> collections.cards { list -> list.map { FeedCard.Collection(it) } }
                FeedSection.Library -> library.cards { list -> list.map { FeedCard.Title(it) } }
            }
        }
    }
}
