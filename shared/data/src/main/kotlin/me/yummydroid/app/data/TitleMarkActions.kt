package me.yummydroid.app.data

import kotlinx.coroutines.CancellationException

/** Targets are absolute, so a delayed action never toggles a newer server value. */
sealed interface MarkIntent {
    fun applyTo(mark: UserAnimeMark): UserAnimeMark
    fun changes(mark: UserAnimeMark?): Boolean = mark == null || applyTo(mark) != mark

    data class Favorite(val value: Boolean) : MarkIntent {
        override fun applyTo(mark: UserAnimeMark) = mark.copy(isFavorite = value)
    }

    data class ListMark(val value: UserAnimeListMark?, val preserveWatched: Boolean = false) : MarkIntent {
        override fun applyTo(mark: UserAnimeMark) =
            if (preserveWatched && mark.list == UserAnimeListMark.Watched) mark else mark.copy(list = value)
    }
}

/** A failed read after PUT/DELETE must never cause another write. */
data class TitleCommit<T>(
    val value: T,
    val refreshFailure: CommittedMutationRefreshException? = null,
)

private suspend fun <T> commitTitleEdit(fallback: T, write: suspend () -> T): TitleCommit<T> = try {
    TitleCommit(write())
} catch (committed: CommittedMutationRefreshException) {
    TitleCommit(fallback, committed)
}

class TitleMarkActions(
    val load: suspend (Long) -> UserAnimeMark?,
    val write: suspend (Long, MarkIntent) -> UserAnimeMark,
) {
    constructor(api: YummyAnimeApi, token: String) : this(
        load = { id -> api.getAnimeMark(id, token) },
        write = { id, intent -> api.writeTitleMark(id, intent, token) },
    )

    suspend fun commit(animeId: Long, current: UserAnimeMark?, intent: MarkIntent): TitleCommit<UserAnimeMark> {
        val target = intent.applyTo(current ?: UserAnimeMark())
        if (intent is MarkIntent.ListMark && intent.preserveWatched && target == current) return TitleCommit(target)
        return commitTitleEdit(target) { write(animeId, intent) }
    }
}

suspend fun YummyAnimeApi.writeTitleMark(animeId: Long, intent: MarkIntent, token: String): UserAnimeMark =
    when (intent) {
        is MarkIntent.Favorite -> setFavorite(animeId, intent.value, token)
        is MarkIntent.ListMark -> if (intent.value == null) removeAnimeListMark(animeId, token)
            else setAnimeListMark(animeId, intent.value, token)
    }

fun Int?.normalizedRating(): Int? = this?.takeIf { it in 1..10 }

class TitleRatingActions(val write: suspend (Long, Int?) -> AnimeRatingSummary) {
    constructor(api: YummyAnimeApi, token: String) : this({ id, value -> api.writeTitleRating(id, value, token) })

    suspend fun commit(
        animeId: Long,
        rating: Int?,
        fetchUserRating: (suspend (Long) -> Int?)? = null,
    ): TitleCommit<AnimeRatingSummary> {
        require(rating == rating.normalizedRating())
        val result = commitTitleEdit(AnimeRatingSummary(userRating = rating)) { write(animeId, rating) }
        if (result.refreshFailure != null) return result
        // The public histogram and the viewer's own vote are independent.
        val personal = if (rating == null || fetchUserRating == null) rating else try {
            fetchUserRating(animeId).normalizedRating() ?: rating
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            rating
        }
        return TitleCommit(result.value.copy(userRating = personal))
    }
}

suspend fun YummyAnimeApi.writeTitleRating(animeId: Long, value: Int?, token: String): AnimeRatingSummary =
    if (value == null) deleteAnimeRating(animeId, token) else setAnimeRating(animeId, value, token)
