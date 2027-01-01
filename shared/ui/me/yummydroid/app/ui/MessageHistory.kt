package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.CommunityMessagePage

internal data class MessageHistoryUpdate<T>(
    val items: List<T>,
    val next: Long?,
    val hasNewMessages: Boolean,
)

/** The service returns messages in ascending ID order. Ignore stale, empty and unchanged refreshes. */
internal fun <T> mergeLatestMessages(
    current: List<T>,
    next: Long?,
    page: CommunityMessagePage<T>,
    id: (T) -> Long,
): MessageHistoryUpdate<T>? {
    if (page.items.isEmpty()) return null
    val previousId = current.lastOrNull()?.let(id) ?: 0L
    val latestId = id(page.items.last())
    if (latestId < previousId) return null
    val latest = page.items.distinctBy(id)
    val start = current.size - latest.size
    if (start >= 0 && current.subList(start, current.size) == latest) return null

    // A gap requires the new page's cursor. Overlap keeps the loaded prefix and its cursor,
    // including null when an earlier request already reached the start of the conversation.
    val firstId = id(latest.first())
    val older = if (firstId <= previousId) current.takeWhile { id(it) < firstId } else emptyList()
    val sameStart = older.isNotEmpty() || firstId == current.firstOrNull()?.let(id)
    return MessageHistoryUpdate(
        items = older + latest,
        next = if (sameStart) next else page.next?.takeIf { it > 0 },
        hasNewMessages = latestId > previousId,
    )
}

internal class MessagePages<T>(
    val id: (T) -> Long,
    val history: Boolean = false,
    val fetch: suspend (Long) -> CommunityMessagePage<T>,
) {
    val list = LazyListState()
    var items by mutableStateOf(emptyList<T>())
    var next by mutableStateOf<Long?>(null)
    var failedAt by mutableStateOf<Long?>(null)
    var focusId by mutableStateOf<Long?>(null)
    var refreshCount by mutableIntStateOf(0)
    var loading by mutableStateOf(false)
    var writing by mutableStateOf(false)
    val busy get() = loading || writing

    fun mergeLatest(page: CommunityMessagePage<T>, explicitRefresh: Boolean = false): Boolean {
        val update = mergeLatestMessages(items, next, page, id)
        if (update != null) {
            items = update.items
            next = update.next
        } else if (!explicitRefresh) return false
        refreshCount++
        if (explicitRefresh) focusId = items.lastOrNull()?.let(id)
        if (explicitRefresh || update?.hasNewMessages == true) showNewest()
        return update?.hasNewMessages == true
    }

    fun canLoad(cursor: Long) = !busy && (cursor == 0L || cursor == next)

    suspend fun load(cursor: Long) {
        if (!canLoad(cursor)) return
        loading = true
        try {
            val page = fetch(cursor)
            currentCoroutineContext().ensureActive()
            failedAt = null
            applyPage(cursor, page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failedAt = cursor
        } finally {
            loading = false
        }
    }

    private fun applyPage(cursor: Long, page: CommunityMessagePage<T>) {
        if (history && cursor == 0L) {
            mergeLatest(page, explicitRefresh = true)
            return
        }
        // Inbox offsets advance, while history walks back through positive message IDs.
        // A filtered or overlapping page can still have a valid continuation.
        next = page.next?.takeIf { candidate ->
            candidate > 0 && (cursor == 0L || if (history) candidate < cursor else candidate > cursor)
        }
        if (cursor == 0L) {
            items = page.items.distinctBy(id)
            refreshCount++
            focusId = items.firstOrNull()?.let(id)
            list.requestScrollToItem(0)
        } else {
            extend(page.items)
        }
    }

    private fun extend(rows: List<T>) {
        val seen = items.mapTo(hashSetOf(), id)
        val added = rows.filter { seen.add(id(it)) }
        if (added.isEmpty() && next != null) return
        // Place focus at the boundary with the previous page, even if the paging button disappears.
        val index = if (history) added.lastIndex.coerceAtLeast(0) else items.size
        items = if (history) added + items else items + added
        val target = index.coerceAtMost(items.lastIndex)
        focusId = items.getOrNull(target)?.let(id)
        if (target >= 0) list.requestScrollToItem(target + if (history && next != null) 1 else 0)
    }

    fun showNewest() {
        val offset = if (next != null) 1 else 0
        list.requestScrollToItem((items.lastIndex + offset).coerceAtLeast(0))
    }
}
