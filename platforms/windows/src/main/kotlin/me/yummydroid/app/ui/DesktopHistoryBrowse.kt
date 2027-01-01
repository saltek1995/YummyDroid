package me.yummydroid.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.CardMarksSnapshot
import me.yummydroid.app.ClientCardMarks
import me.yummydroid.app.ClientHistoryBrowse
import me.yummydroid.app.filterError
import me.yummydroid.app.ContentContext
import me.yummydroid.app.LoadState
import me.yummydroid.app.historyRequest
import me.yummydroid.app.visibleHistory
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ViewerHistoryFilter
import me.yummydroid.app.data.filterViewerHistory
import me.yummydroid.app.data.YummyAnimeApi

// Adapt persisted desktop progress and the current credentials to the client session.
internal class DesktopHistoryBrowse(
    scope: CoroutineScope,
    private val api: YummyAnimeApi,
    private val publish: (List<Anime>) -> Unit,
    notice: (String) -> Unit,
    private val policy: () -> WatchedPolicy,
    private val marks: () -> CardMarksSnapshot,
    cardMarks: ClientCardMarks,
    private val saved: suspend () -> List<OfflineAnimeEntry>,
) {
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var render: (() -> Unit)? = null
    private val session = ClientHistoryBrowse(
        scope, marks = cardMarks, marksComplete = { marks().complete }, notice = notice,
        onResult = { reproject() },
        onLoading = { busy ->
            loading = busy
            if (!busy) reproject()
        },
    )

    fun cancel() = clear(invalidate = false)
    fun invalidate() = clear(invalidate = true)

    private fun clear(invalidate: Boolean) {
        render = null
        error = null
        if (invalidate) session.invalidate() else session.cancel()
    }

    fun reproject() {
        render?.invoke()
    }

    fun update(
        history: List<DesktopProgress>, query: String, filters: BrowseFilters, context: ContentContext, token: String?,
    ) {
        val input = context.historyRequest(LoadState.Ready(history.map { it.anime }), query, filters)
        render = {
            val result = input.visibleHistory(session.result, filters.unfinishedOnly, marks().marks, policy()) {
                history.associate { it.anime.id to it.asProgress() }
            }
            error = input.filterError(session.result)
            publish((result as? LoadState.Ready)?.data.orEmpty())
        }
        session.update(input, filters.unfinishedOnly) { ids, term, fields ->
            val filter = ViewerHistoryFilter(ids, term, fields, connected = !context.offline)
            api.filterViewerHistory(filter, token, context.profileId, saved)
        }
        if (loading) reproject()
    }
}
