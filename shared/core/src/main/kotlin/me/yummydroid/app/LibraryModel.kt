package me.yummydroid.app

import kotlinx.serialization.Serializable
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.userMarkFilterOptions

public enum class LibrarySection(val mark: UserAnimeListMark? = null) {
    All,
    Watching(UserAnimeListMark.Watching),
    Planned(UserAnimeListMark.Planned),
    Favorites,
    Watched(UserAnimeListMark.Watched),
    Postponed(UserAnimeListMark.Postponed),
    Dropped(UserAnimeListMark.Dropped),
    OfflineHistory,
    ;

    companion object {
        val lists = entries.filterNot { it == OfflineHistory }
    }

    // History comes from the playback store. An empty set of marks would fetch the whole catalog.
    val filters: BrowseFilters?
        get() = when (this) {
            OfflineHistory -> null
            All -> BrowseFilters(userMarks = userMarkFilterOptions.mapTo(mutableSetOf()) { it.value })
            Favorites -> BrowseFilters(userMarks = setOf("4"))
            else -> BrowseFilters(userMarks = setOf(checkNotNull(mark).id.toString()))
        }
}

// Randomizing each server page independently can omit titles and repeat previously loaded rows.
public val librarySorts = listOf(
    AnimeSort.Top, AnimeSort.Rating, AnimeSort.Year, AnimeSort.Id, AnimeSort.Title, AnimeSort.Views, AnimeSort.RatingCounters,
)

@Serializable
public data class LibraryPreferences(
    val order: List<LibrarySection> = LibrarySection.lists,
    val sort: AnimeSort = AnimeSort.Top,
    val reverse: Boolean = false,
    val reopenLastSection: Boolean = false,
) {
    // Forced offline mode hides the main History tab. This local fallback never
    // participates in the viewer's saved order or last selected account list.
    fun sections(forcedOfflineMode: Boolean): List<LibrarySection> =
        if (forcedOfflineMode) order + LibrarySection.OfflineHistory else order

    fun normalized(): LibraryPreferences {
        val safeOrder = (order.filter { it in LibrarySection.lists } + LibrarySection.lists).distinct()
        val safeSort = sort.takeIf { it in librarySorts }
        return copy(order = safeOrder, sort = safeSort ?: AnimeSort.Top)
    }

    fun initialSection(last: String?): LibrarySection =
        order.firstOrNull { reopenLastSection && it.name == last } ?: order.first()

    fun move(section: LibrarySection, target: Int): LibraryPreferences {
        val index = order.indexOf(section)
        if (target !in order.indices || index < 0 || target == index) return this
        val updated = order.toMutableList()
        updated.removeAt(index)
        updated.add(target, section)
        return copy(order = updated)
    }

    fun filters(section: LibrarySection): BrowseFilters? =
        section.filters?.copy(sort = sort, sortForward = if (reverse) !sort.forward else null)

    fun gridKey(section: LibrarySection): String =
        if (section.filters == null) section.name else "${section.name}:${sort.name}:$reverse"
}

public fun LibrarySection.includes(mark: UserAnimeMark?): Boolean = when (this) {
    LibrarySection.All -> mark?.list != null || mark?.isFavorite == true
    LibrarySection.Favorites -> mark?.isFavorite == true
    LibrarySection.OfflineHistory -> false
    else -> mark?.list == this.mark
}

public fun List<Anime>.inLibraryOrder(filters: BrowseFilters, serverOrder: List<Anime>): List<Anime> {
    val comparator: Comparator<Anime> = when (filters.sort) {
        AnimeSort.Title -> compareBy { it.title.lowercase() }
        AnimeSort.Id -> compareBy { it.id }
        AnimeSort.Year -> compareBy { it.year }
        AnimeSort.Views -> compareBy { it.views }
        AnimeSort.Rating -> compareBy { it.rating }
        // Rank and vote totals are absent from local card metadata.
        else -> return serverOrder
    }
    return sortedWith(if (filters.effectiveSortForward) comparator else comparator.reversed())
}

// A host may persist the last section along with the settings or in a separate store.
// Validate a saved order before using it as a list of keyboard/gesture destinations.
@Serializable
public data class LibrarySelection(
    val settings: LibraryPreferences = LibraryPreferences(),
    val section: LibrarySection = LibrarySection.All,
) {
    fun change(
        nextSection: LibrarySection = section,
        preferences: LibraryPreferences = settings,
        offline: Boolean = false,
    ): LibraryChange? {
        val next = LibrarySelection(preferences, nextSection)
        if (next == this || nextSection !in preferences.sections(offline)) return null
        return LibraryChange(
            selection = next,
            resetGrid = settings.gridKey(section) != preferences.gridKey(section),
            saveSettings = settings != preferences,
            saveSection = preferences.reopenLastSection && nextSection in LibrarySection.lists,
        )
    }

    fun restored(): LibrarySelection {
        val normalized = settings.normalized()
        return LibrarySelection(normalized, normalized.initialSection(section.name))
    }
}

data class LibraryChange(
    val selection: LibrarySelection,
    val resetGrid: Boolean,
    val saveSettings: Boolean,
    val saveSection: Boolean,
)

public data class LibraryTitles(
    val titles: List<Anime> = emptyList(),
    val marks: Map<Long, UserAnimeMark> = emptyMap(),
) {
    val partial: Boolean get() = titles.size < marks.size

    fun page(selection: LibrarySelection): LibraryPage? {
        if (selection.settings.sort == AnimeSort.RatingCounters || selection.section == LibrarySection.OfflineHistory) return null
        return LibraryPage(LoadState.Ready(visible(selection)), PagingUiState(canLoadMore = false), truncated = partial)
    }

    fun visible(selection: LibrarySelection): List<Anime> {
        val filters = selection.settings.filters(selection.section) ?: return emptyList()
        val rows = titles.filter { selection.section.includes(marks[it.id]) }
        return rows.inLibraryOrder(filters, if (selection.settings.reverse) rows.asReversed() else rows)
    }
}
