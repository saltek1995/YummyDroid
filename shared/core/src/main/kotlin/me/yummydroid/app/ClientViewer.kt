package me.yummydroid.app

import me.yummydroid.app.data.UserProfile

data class AuthUiState(
    val profile: UserProfile? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val captchaRequestNonce: Long = 0L,
)

// A cached identity is published while validation is pending. It is not a new
// login. Storage has already committed before this non-suspending handover.
enum class ViewerActivation { Cached, Restored, Interactive }

fun <Queue> activateClientViewer(
    previous: Long?,
    profile: UserProfile?,
    activation: ViewerActivation,
    history: GuestHistorySession,
    readSiteHistory: Boolean = true,
    retireSession: () -> Unit,
    changeOwner: () -> Unit = {},
    bindHistory: (viewer: Long?, cached: Boolean) -> Unit,
    bindDownloads: (viewer: Long?) -> Queue,
    publish: (AuthUiState, Queue) -> Unit,
) {
    val cached = activation == ViewerActivation.Cached
    val owner = profile?.id
    if (!cached) retireSession()
    if (previous != owner) changeOwner()
    // Rebinding the local history may invalidate a previous consent. Set up
    // the new transfer only after it has switched to the right viewer.
    bindHistory(owner, cached)
    if (readSiteHistory) {
        history.commit(previous, owner, activation)
    } else history.clear()
    val queue = bindDownloads(owner)
    publish(AuthUiState(profile = profile, loading = cached), queue)
}

// A title ID is public. Do not retain its payload, parent pages, player,
// or any playback choice from the previous viewer.
fun AppRoute.afterViewerChange(): AppRoute = when (this) {
    is AppRoute.Details -> this
    AppRoute.Home, is AppRoute.Player -> AppRoute.Home
}

fun AppRoute.restoreVisibleContent(
    section: BrowseSection,
    contextChanged: Boolean,
    loadSection: (BrowseSection) -> Unit,
    loadTitle: (Long) -> Unit,
) {
    when (this) {
        AppRoute.Home -> loadSection(section)
        is AppRoute.Details -> if (contextChanged) loadTitle(animeId)
        is AppRoute.Player -> Unit
    }
}
