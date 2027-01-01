package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import me.yummydroid.app.data.CommentTarget
import me.yummydroid.app.data.PostCategory
import me.yummydroid.app.data.ReadingOrder
import me.yummydroid.app.data.ReadingPage
import me.yummydroid.app.data.ReadingSummary
import me.yummydroid.app.data.ReviewStatus
import me.yummydroid.app.data.VoteKind
import me.yummydroid.app.data.VoteTarget

internal data class ReadingRoute(
    val news: Boolean,
    val animeId: Long?,
    val ownerId: Long?,
    val profileId: Long?,
) {
    val ownReviews get() = !news && ownerId != null && ownerId == profileId
    val canWritePost get() = news && profileId != null && (ownerId == null || ownerId == profileId)
    val commentTarget get() = if (news) CommentTarget.Post else CommentTarget.Review

    fun voteTarget(id: Long) = VoteTarget(if (news) VoteKind.Post else VoteKind.Review, id)

    fun canCreate(feed: ReadingFeed) =
        canWritePost || (!news && animeId != null && profileId != null && feed.canWrite)

    fun reviewAnime(entry: ReadingSummary): Long? = if (news) null else animeId ?: checkNotNull(entry.animeId)
}

// Capture the filters for the life of a feed. Pagination must never read a newer picker selection.
internal data class ReadingQuery(
    val route: ReadingRoute,
    val order: ReadingOrder,
    val status: ReviewStatus,
    val category: String?,
)

internal class ReadingPages(
    val source: Any,
    private val news: suspend (Int, Long?, Long?, ReadingOrder, String?) -> ReadingPage,
    private val animeReviews: suspend (Long, Long?, Int, ReadingOrder) -> ReadingPage,
    private val userReviews: suspend (Long, Int, ReviewStatus) -> ReadingPage,
    private val reviews: suspend (Int, ReadingOrder) -> ReadingPage,
) {
    suspend fun load(query: ReadingQuery, offset: Int) = with(query) {
        when {
            route.news -> news(offset, route.animeId, route.ownerId, order, category)
            route.animeId != null -> animeReviews(route.animeId, route.profileId, offset, order)
            route.ownerId != null -> userReviews(route.ownerId, offset, status)
            else -> reviews(offset, order)
        }
    }
}

internal class ReadingFeed(
    scroll: LazyListState = LazyListState(),
    loadPage: suspend (Int) -> ReadingPage,
) {
    var canWrite by mutableStateOf(false)
        private set
    val feed = CommunityFeed(ReadingSummary::id, scroll = scroll) { offset ->
        val page = loadPage(offset)
        if (offset == 0) canWrite = page.canAdd
        CommunityBatch(page.entries, page.nextOffset)
    }

    suspend fun load() = feed.load()
}

// All entry points for the current viewer observe the same edits. Posts and reviews
// have independent numeric ID spaces.
internal class ReadingChanges {
    var revision by mutableIntStateOf(0)
        private set
    private val lastChange = mutableMapOf<Long, Int>()

    fun changed(id: Long) {
        lastChange[id] = revision + 1
        revision++
    }

    fun changedAfter(id: Long, opened: Int) = revision > opened && (lastChange[id] ?: 0) > opened
}

internal class ReadingUpdates(val viewer: Long?) {
    private val posts = ReadingChanges()
    private val reviews = ReadingChanges()

    fun forRoute(route: ReadingRoute): ReadingChanges? = when {
        viewer == null || viewer != route.profileId -> null
        route.news -> posts
        else -> reviews
    }
}

internal val LocalReadingUpdates = staticCompositionLocalOf<ReadingUpdates?> { null }

@Composable
internal fun ReadingRoute.updates(): ReadingChanges? {
    val updates = LocalReadingUpdates.current ?: remember(profileId) { ReadingUpdates(profileId) }
    return updates.forRoute(this)
}

internal enum class ReadingAction { Sort, Filter, Write, Edit, Delete, Discussion }

internal class ReadingBrowserState {
    private data class RetainedFeed(
        val source: Any,
        val query: ReadingQuery,
        val revision: Int,
        val changes: ReadingChanges?,
        val feed: ReadingFeed,
    )

    var order by mutableStateOf(ReadingOrder.Newest)
    var status by mutableStateOf(ReviewStatus.Approved)
    var category by mutableStateOf<PostCategory?>(null)
    var action by mutableStateOf<ReadingAction?>(null)
    private var selected by mutableStateOf<ReadingSummary?>(null)
    private var openedAt = 0
    var returnToRow: Long? = null
        private set
    var articleScroll = LazyListState()
        private set
    private var retainedFeed: RetainedFeed? = null

    fun retainedFeed(
        pages: ReadingPages,
        query: ReadingQuery,
        changes: ReadingChanges?,
        scroll: LazyListState? = null,
    ): ReadingFeed {
        val revision = changes?.revision ?: 0
        retainedFeed?.takeIf {
            it.source === pages.source &&
                it.query == query &&
                it.revision == revision &&
                it.changes === changes
        }?.let { return it.feed }
        return ReadingFeed(scroll ?: LazyListState()) { offset -> pages.load(query, offset) }.also { feed ->
            retainedFeed = RetainedFeed(pages.source, query, revision, changes, feed)
        }
    }

    fun open(entry: ReadingSummary, revision: Int) {
        articleScroll = LazyListState()
        openedAt = revision
        selected = entry
    }

    fun current(changes: ReadingChanges? = retainedFeed?.changes) =
        selected?.takeUnless { changes?.changedAfter(it.id, openedAt) == true }

    fun close(restoreFocus: Boolean = true) {
        action = null
        returnToRow = if (restoreFocus) selected?.id else null
        selected = null
    }

    fun rowRestored() {
        returnToRow = null
    }
}

internal fun ReadingBrowserState.query(route: ReadingRoute, filter: ReviewStatus = status) = ReadingQuery(
    route, order, if (route.ownReviews) filter else ReviewStatus.Approved, category?.uri,
)
