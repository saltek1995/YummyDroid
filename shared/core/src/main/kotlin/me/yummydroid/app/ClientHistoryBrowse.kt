package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.WatchedPolicy

// Only the viewer, titles and metadata criteria identify a lookup. Playback,
// marks and the completion policy are projected from the latest local state.
data class HistoryBrowseRequest(
    val context: ContentContext,
    val anime: LoadState<List<Anime>>,
    val query: String,
    val filters: BrowseFilters,
    val revision: Long,
)

data class HistoryBrowseResult(val request: HistoryBrowseRequest, val content: LoadState<List<Anime>>)

fun ContentContext.historyRequest(
    source: LoadState<List<Anime>>,
    query: String,
    filters: BrowseFilters,
    revision: Long = 0L,
): HistoryBrowseRequest = HistoryBrowseRequest(this, source, query.trim(), filters.historyFields, revision)

private fun HistoryBrowseRequest.sameCriteria(other: HistoryBrowseRequest): Boolean =
    context == other.context && query == other.query && filters == other.filters

private val HistoryBrowseRequest.needsMetadata: Boolean
    get() = query.isNotBlank() || filters != BrowseFilters()

private val HistoryBrowseRequest.hasAccountTitles: Boolean
    get() = !context.offline && context.profileId != null && anime.readyListOrEmpty().isNotEmpty()

private suspend fun HistorySelection.resolveTitles(
    previous: HistoryBrowseResult?,
    request: HistoryBrowseRequest,
    filter: suspend (Set<Long>, String, BrowseFilters) -> List<Anime>,
): List<Anime> {
    if (!needsLookup || ids.isEmpty()) return titles(null)
    if (previous?.request?.sameCriteria(request) != true) delay(250)
    return titles(filter(ids, term, fields))
}

private suspend fun HistoryBrowseRequest.resolveHistory(
    previous: HistoryBrowseResult?,
    filter: suspend (Set<Long>, String, BrowseFilters) -> List<Anime>,
): HistoryBrowseResult? {
    if (!needsMetadata || anime !is LoadState.Ready) return null
    if (previous?.request == this && previous.content is LoadState.Ready) return previous
    val content = try {
        val selection = HistorySelection(anime.data, query, filters)
        LoadState.Ready(selection.resolveTitles(previous, this, filter))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        LoadState.Error("Не удалось применить фильтры истории. Повторите попытку или сбросьте фильтры.")
    }
    currentCoroutineContext().ensureActive()
    return HistoryBrowseResult(this, content)
}

// Keep a matching snapshot during refresh, excluding any titles just removed.
// A change of viewer, session, language or offline mode invalidates the snapshot.
private fun HistoryBrowseRequest.matched(previous: HistoryBrowseResult?): LoadState<List<Anime>> {
    if (!needsMetadata || anime !is LoadState.Ready) return anime
    if (previous == null || !sameCriteria(previous.request)) return LoadState.Loading
    if (previous.request == this) return previous.content
    val ready = previous.content as? LoadState.Ready ?: return LoadState.Loading
    if (previous.request.anime == anime) return ready
    val ids = anime.data.mapTo(hashSetOf()) { it.id }
    return LoadState.Ready(ready.data.filter { it.id in ids })
}

fun HistoryBrowseRequest.visibleHistory(
    result: HistoryBrowseResult?,
    unfinishedOnly: Boolean,
    marks: Map<Long, UserAnimeMark>,
    policy: WatchedPolicy,
    progress: () -> Map<Long, PlaybackProgress>,
): LoadState<List<Anime>> {
    val titles = matched(result)
    if (!unfinishedOnly || titles !is LoadState.Ready) return titles
    return LoadState.Ready(titles.data.unfinishedHistory(progress(), marks, policy))
}

fun HistoryBrowseRequest.filterError(result: HistoryBrowseResult?): String? =
    (result?.takeIf { it.request == this }?.content as? LoadState.Error)?.message

/**
 * One metadata query per viewer, history and criteria. Progress/marks can change
 * while it runs, so publication projects against live data, never a captured list.
 * Called from the host's UI scope. A slow old transport cannot block a new viewer.
 */
class ClientHistoryBrowse(
    private val scope: CoroutineScope,
    private val onResult: (HistoryBrowseResult) -> Unit,
    private val marks: ClientCardMarks? = null,
    private val marksComplete: () -> Boolean = { true },
    private val notice: (String) -> Unit = {},
    private val onLoading: (Boolean) -> Unit = {},
    initial: HistoryBrowseResult? = null,
) {
    var result: HistoryBrowseResult? = initial
        private set
    private var generation = 0L
    private var job: Job? = null
    private var active: HistoryBrowseRequest? = null
    private var unfinished = false

    fun cancel() {
        ++generation
        active = null
        job?.cancel()
        job = null
        onLoading(false)
    }

    fun invalidate() {
        cancel()
        result = null
    }

    fun update(
        input: HistoryBrowseRequest, unfinishedOnly: Boolean,
        filter: suspend (Set<Long>, String, BrowseFilters) -> List<Anime>,
    ) {
        unfinished = unfinishedOnly
        if (active == input) return
        val ticket = ++generation
        job?.cancel()
        active = input
        if (result?.request?.context != input.context) result = null
        // Start local title matching synchronously, including the empty/guest case.
        val next = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                input.resolveHistory(result, filter)?.let {
                    if (ticket != generation) return@launch
                    result = it
                    onResult(it)
                }
                synchronizeMarks(input, ticket)
            } finally {
                if (ticket == generation) {
                    active = null
                    job = null
                    onLoading(false)
                }
            }
        }
        if (ticket == generation && next.isActive) {
            job = next
            onLoading(true)
        }
    }

    private suspend fun synchronizeMarks(input: HistoryBrowseRequest, ticket: Long) {
        if (!stillFilteringUnfinished(ticket) || !input.hasAccountTitles) return
        if (input.filterError(result) != null || marks == null || marksComplete()) return
        marks.synchronize()
        currentCoroutineContext().ensureActive()
        if (stillFilteringUnfinished(ticket) && !marksComplete()) {
            notice("Списки сайта недоступны. Учтён только прогресс просмотра.")
        }
    }

    private fun stillFilteringUnfinished(ticket: Long) = ticket == generation && unfinished
}
