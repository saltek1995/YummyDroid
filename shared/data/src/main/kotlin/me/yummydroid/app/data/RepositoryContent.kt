package me.yummydroid.app.data

enum class OfflineFilterField { Statuses, Types, Genres, Seasons, Translations, AgeRatings, UserMarks, Sort }

// The origin belongs to this response, never to the repository's latest request.
data class RepositoryContent<out T>(
    val value: T,
    val offlineFallback: Boolean = false,
    val page: AnimePageCursor? = null,
    val unsupportedOfflineFilters: Set<OfflineFilterField> = emptySet(),
    /** Optional metadata maintenance, owned and scheduled by the displaying caller after publication. */
    val cacheAfterLoad: (() -> Unit)? = null,
    /** Complete account index for a page of the viewer’s unfiltered library. */
    val libraryMarks: Map<Long, UserAnimeMark>? = null,
)

data class AnimePageCursor(val nextOffset: Int, val canLoadMore: Boolean)
