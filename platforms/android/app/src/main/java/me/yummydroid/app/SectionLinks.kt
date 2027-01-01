package me.yummydroid.app

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.PlaybackProgressStorage

internal suspend fun openSectionLink(
    target: LinkedContent.Section,
    state: StateFlow<YummyDroidUiState>,
    readLatest: suspend (YummyDroidUiState) -> Long?,
    consume: () -> Boolean,
    closeDialogs: () -> Unit,
    selectSection: (BrowseSection) -> Unit,
    openAnime: (Long) -> Unit,
) {
    val continuing = target == LinkedContent.Section.ContinueWatching
    val ready = state.sectionLinkViewer(continuing)
    if (ready == null) {
        consume()
        return
    }
    val animeId = if (continuing) readLatest(ready) else null
    // A replacement intent, logout or account switch can win while storage is being read.
    if (!consume()) return
    val current = state.value
    if (continuing && (current.auth.loading || current.contentContext() != ready.contentContext())) return
    closeDialogs()
    if (animeId != null) openAnime(animeId) else selectSection(target.destination(current.forcedOfflineMode))
}

private suspend fun StateFlow<YummyDroidUiState>.sectionLinkViewer(continuing: Boolean): YummyDroidUiState? {
    val initial = value
    if (!continuing) return initial
    // At cold start a null profile can mean either a guest or an account still being restored.
    val ready = first { !it.auth.loading && (it.auth.profile == null || it.cardAnimeMarksReady) }
    val restoring = initial.auth.loading && initial.auth.profile == null
    return if (restoring || ready.contentContext() == initial.contentContext()) ready else null
}

private fun LinkedContent.Section.destination(offline: Boolean) = when {
    offline || this == LinkedContent.Section.Downloads -> BrowseSection.Downloads
    this == LinkedContent.Section.Schedule -> BrowseSection.Schedule
    else -> BrowseSection.History
}

// Like the widget, open only the title. Never take a viewer, playback URL or position from the link.
internal suspend fun Context.latestContinueAnimeId(state: YummyDroidUiState): Long? = withContext(Dispatchers.IO) {
    try {
        val history = PlaybackProgressStorage(this@latestContinueAnimeId).readForProfile(state.auth.profile?.id)
        val downloads = if (state.forcedOfflineMode) {
            state.offlineEntries.readyDataOrNull() ?: OfflineAnimeStorage(this@latestContinueAnimeId).readAll()
        } else null
        val summaries = HistoryAnimeCacheStorage(this@latestContinueAnimeId)
        history.latestUnfinishedAnime(
            state.withAccountEdits().cardAnimeMarks, downloads, state.settings.watchedPolicy,
            HomeContinueStorage(this@latestContinueAnimeId).read(state.auth.profile?.id), summaries::read,
        )?.animeId
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
