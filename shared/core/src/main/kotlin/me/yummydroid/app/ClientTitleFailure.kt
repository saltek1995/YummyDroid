package me.yummydroid.app

import me.yummydroid.app.data.isOfflineTransportFailure

sealed interface TitleLoadFailure {
    data object Ignore : TitleLoadFailure
    data class RestorePrevious(
        val entry: NavigationEntry,
        val remainingBackStack: List<NavigationEntry>,
    ) : TitleLoadFailure
    data class Retry(val offlineUnavailable: Boolean) : TitleLoadFailure
}

/** Fallback when no viewer-local title can be opened. A root link has no visit to restore. */
fun ClientScreenPath.titleLoadFailure(
    animeId: Long,
    cause: Throwable,
    offline: Boolean = false,
): TitleLoadFailure {
    if (current.route != AppRoute.Details(animeId)) return TitleLoadFailure.Ignore
    val unavailable = offline || cause.isOfflineTransportFailure()
    val previous = parents.lastOrNull()
    return if (unavailable && previous != null) {
        TitleLoadFailure.RestorePrevious(previous, parents.dropLast(1))
    } else {
        TitleLoadFailure.Retry(unavailable)
    }
}
