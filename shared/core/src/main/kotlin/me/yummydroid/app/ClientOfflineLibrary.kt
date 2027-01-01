package me.yummydroid.app

import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.overlayMarks
import me.yummydroid.app.data.readJsonOrNull
import me.yummydroid.app.data.toAnimeSummary
import me.yummydroid.app.data.writeJson

@Serializable
data class LibrarySnapshot(
    val profileId: Long,
    val language: ContentLanguage,
    val section: String,
    val cards: List<Anime>,
    val marks: Map<Long, UserAnimeMark>,
    val complete: Boolean,
    val sort: AnimeSort,
    val forward: Boolean,
)

/** Separate from catalog pages, whose offline fallback is the device's download inventory. */
class LibrarySectionCache(private val directory: File) {
    private fun file(profileId: Long, language: ContentLanguage, section: LibrarySection) =
        File(directory, "v1_${profileId}_${language.apiCode}_${section.name}.json")

    fun read(context: ContentContext, section: LibrarySection): LibrarySnapshot? {
        val owner = context.profileId?.takeIf { it > 0 } ?: return null
        val file = file(owner, context.language, section)
        return file.readJsonOrNull<LibrarySnapshot>()?.takeIf {
            it.profileId == owner && it.language == context.language && it.section == section.name
        }
    }

    /** Borrow only the metadata of known members. Other lists cannot establish membership. */
    fun readOtherSections(
        context: ContentContext,
        section: LibrarySection,
        missing: Set<Long>,
    ): Map<Long, Anime> = buildMap {
        for (tab in LibrarySection.lists) {
            if (size == missing.size) break
            if (tab == section) continue
            for (card in read(context, tab)?.cards.orEmpty()) {
                if (card.id in missing) putIfAbsent(card.id, card)
            }
        }
    }

    fun save(
        context: ContentContext,
        section: LibrarySection,
        filters: BrowseFilters,
        page: LibraryPage,
        marks: Map<Long, UserAnimeMark>,
    ) {
        val owner = context.profileId?.takeIf { it > 0 } ?: return
        if (context.offline || !page.canCache(section, filters)) return
        val rows = page.items.readyDataOrNull() ?: return
        // Revisiting page one should not discard later pages already seen by this user.
        // A terminal response, including an empty one, always replaces the previous copy.
        val partial = page.paging.canLoadMore || page.truncated
        val previous = if (partial && rows.size < MAX_CARDS) read(context, section) else null
        val cards = (rows.asSequence() + previous?.cards.orEmpty().asSequence())
            .filter { it.id > 0 }.distinctBy { it.id }.take(MAX_CARDS)
            .map { it.copy(description = "", animeUrl = "", genres = emptyList(), userRating = null) }.toList()
        val snapshot = LibrarySnapshot(
            owner, context.language, section.name, cards,
            cards.mapNotNull { card ->
                (marks[card.id] ?: previous?.marks?.get(card.id))?.let { card.id to it }
            }.toMap(),
            complete = !partial && cards.size == rows.size,
            sort = filters.sort, forward = filters.effectiveSortForward,
        )
        try {
            file(owner, context.language, section).writeJson(snapshot)
        } catch (_: IOException) {
            // A full cache must not turn a successful online page into an error.
        }
    }

    private fun LibraryPage.canCache(section: LibrarySection, filters: BrowseFilters): Boolean =
        !offlineFallback && paging.error == null && filters.userMarks == section.filters?.userMarks && !filters.offlineOnly

    private companion object {
        const val MAX_CARDS = 1_000
    }
}

data class OfflineLibraryPage(
    val items: List<Anime>,
    val marks: Map<Long, UserAnimeMark>,
    val progress: Map<Long, PlaybackProgress> = emptyMap(),
    val partial: Boolean = true,
)

fun recoverOfflineLibrary(
    context: ContentContext,
    section: LibrarySection,
    filters: BrowseFilters?,
    snapshot: LibrarySnapshot?,
    viewerMarks: CardMarksSnapshot,
    pending: List<OfflineAccountAction>,
    history: List<Anime>,
    progress: List<PlaybackProgress>,
    metadata: Sequence<Anime>,
    readSummaries: (Set<Long>) -> Map<Long, Anime> = { emptyMap() },
): OfflineLibraryPage {
    if (section != LibrarySection.OfflineHistory && (context.profileId ?: 0L) <= 0L) {
        return OfflineLibraryPage(emptyList(), emptyMap())
    }
    val cached = snapshot?.takeIf {
        it.profileId == context.profileId && it.language == context.language && it.section == section.name
    }
    val edited = pending.filterNot { it is OfflineAccountAction.Rating }.mapTo(hashSetOf()) { it.animeId }
    val marks = pending.overlayMarks(viewerMarks.libraryMarks(section, cached, edited))
    val recent = progress.latestHistoryByAnime().associateBy(PlaybackProgress::animeId)
    val ids = if (filters == null) {
        recent.keys + history.map(Anime::id)
    } else {
        section.memberIds(cached, viewerMarks, edited, marks)
    }
    val cards = resolveLibraryCards(ids, cached, history, metadata, readSummaries, recent.values)
    val ordered = ids.mapNotNull { cards[it] }
    if (filters == null) {
        return OfflineLibraryPage(ordered, marks, recent)
    }
    return OfflineLibraryPage(
        ordered.libraryOrder(filters, cached), marks,
        partial = cards.size < ids.size || cached?.complete != true,
    )
}

private fun CardMarksSnapshot.libraryMarks(
    section: LibrarySection,
    cached: LibrarySnapshot?,
    edited: Set<Long>,
): Map<Long, UserAnimeMark> {
    if (complete) return marks
    return buildMap {
        for (card in cached?.cards.orEmpty()) {
            val known = cached?.marks?.get(card.id) ?: UserAnimeMark()
            put(card.id, known.copy(
                list = section.mark ?: known.list,
                isFavorite = section == LibrarySection.Favorites || known.isFavorite,
            ))
        }
        for ((id, mark) in marks) {
            // The UI's pending overlay may know only one dimension of a cached mark.
            val old = get(id)
            put(id, if (old != null && id in edited) {
                UserAnimeMark(mark.list ?: old.list, mark.isFavorite || old.isFavorite)
            } else mark)
        }
    }
}

private fun LibrarySection.memberIds(
    cached: LibrarySnapshot?,
    viewerMarks: CardMarksSnapshot,
    edited: Set<Long>,
    marks: Map<Long, UserAnimeMark>,
): Set<Long> {
    val visited = cached?.cards.orEmpty().mapTo(linkedSetOf(), Anime::id)
    return (visited + marks.keys).filterTo(linkedSetOf()) { id ->
        includes(marks[id]) ||
            (this == LibrarySection.All && !viewerMarks.complete &&
                id in visited && id !in edited && id !in viewerMarks.marks)
    }
}

private fun resolveLibraryCards(
    ids: Set<Long>,
    cached: LibrarySnapshot?,
    history: List<Anime>,
    metadata: Sequence<Anime>,
    readSummaries: (Set<Long>) -> Map<Long, Anime>,
    recent: Collection<PlaybackProgress>,
): Map<Long, Anime> = buildMap {
    fun add(card: Anime) {
        if (card.id in ids) putIfAbsent(card.id, card.copy(userRating = null))
    }
    cached?.cards?.forEach(::add)
    history.forEach(::add)
    // Downloads and other local cards are metadata, never evidence of membership.
    metadata.forEach(::add)
    val missing = ids - keys
    if (missing.isNotEmpty()) readSummaries(missing).values.forEach(::add)
    recent.forEach { add(it.toAnimeSummary()) }
}

private fun List<Anime>.libraryOrder(filters: BrowseFilters, cached: LibrarySnapshot?): List<Anime> {
    // New members from queued edits are appended after the visited rows. The saved server order
    // only covers the original members, so re-sort where the local cards have all the sort keys.
    val serverOrder = if (cached?.sort == filters.sort && cached.forward != filters.effectiveSortForward) asReversed() else this
    if (cached?.sort == filters.sort && cached.cards.size >= size) {
        val savedIds = cached.cards.mapTo(hashSetOf(), Anime::id)
        if (all { it.id in savedIds }) return serverOrder
    }
    return inLibraryOrder(filters, serverOrder)
}
