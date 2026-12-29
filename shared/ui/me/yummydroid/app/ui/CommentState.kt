package me.yummydroid.app.ui

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import me.yummydroid.app.CaptchaRetry
import me.yummydroid.app.data.*

private const val COMMENT_LIMIT = 20

internal enum class CommentFailure { Send, Change, Vote, Report, Captcha }

internal enum class CommentMenuAction { Voters, History, Report }

internal sealed class CommentPanel(val comment: AnimeComment) {
    class Menu(comment: AnimeComment, val preferred: CommentMenuAction = CommentMenuAction.Voters) : CommentPanel(comment)
    class Report(comment: AnimeComment) : CommentPanel(comment)
    class Voters(comment: AnimeComment, load: suspend () -> List<CommentVoter>?) : CommentPanel(comment) {
        val records = CommentRecords(load)
    }
    class History(comment: AnimeComment, load: suspend () -> List<CommentRevision>?) : CommentPanel(comment) {
        val records = CommentRecords(load)
    }
}

// Both endpoints return a single snapshot. Index it locally because edits can share a comment ID.
internal class CommentRecords<T>(load: suspend () -> List<T>?) {
    private var snapshot: List<T>? = null
    val feed = CommunityFeed<IndexedValue<T>>({ it.index + 1L }) { offset ->
        val rows = snapshot ?: load().also { snapshot = it }.orEmpty()
        val end = minOf(rows.size, offset + 20)
        CommunityBatch((offset until end).map { IndexedValue(it, rows[it]) }, end.takeIf { it < rows.size })
    }
    val unavailable get() = !feed.loading && !feed.failed && snapshot == null
}

internal enum class DiscussionAction { Reply, Edit, Delete }

internal class DiscussionEditor(val action: DiscussionAction, val target: AnimeComment, val rootId: Long) {
    var draft by mutableStateOf(if (action == DiscussionAction.Edit) target.rawText else "")
    var spoiler by mutableStateOf(false)
}

internal fun String.commentText(spoiler: Boolean) = if (spoiler) "[spoiler]${trim()}[/spoiler]" else trim()

private class DiscussionThread(
    root: AnimeComment,
    private val storage: CommentSnapshotStorage?,
    replies: suspend () -> List<AnimeComment>,
) {
    private var checked = false
    private var generation: Long? = null
    var revision by mutableIntStateOf(0)
        private set
    var saveFailed by mutableStateOf(false)
        private set

    val feed = CommunityFeed(AnimeComment::id, listOf(root)) {
        // Keep the original consent through retries. A clear during the request invalidates this generation.
        if (!checked) {
            withStorage { generation = it.recordingGeneration() }
            checked = true
        }
        CommunityBatch(replies(), null)
    }.apply {
        if (root.childrenCount == 0 && storage == null) loading = false
    }

    suspend fun save(animeId: Long, title: String, explicitOptIn: Long?) {
        if (feed.loading || feed.failed || feed.nextOffset != null) return
        val active = explicitOptIn ?: generation ?: return
        val rows = feed.rows
        withStorage {
            if (it.save(active, animeId, title, rows.first(), rows.subList(1, rows.size))) revision++
        }
    }

    private suspend fun withStorage(action: suspend (CommentSnapshotStorage) -> Unit) {
        val local = storage ?: return
        try {
            action(local)
            saveFailed = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            saveFailed = true
        }
    }
}

internal class AnimeDiscussionState(
    private val backend: CommentBackend,
    val objectId: Long,
    val target: CommentTarget = CommentTarget.Anime,
    snapshots: CommentSnapshotStorage? = null,
    private val reported: MutableState<LongArray> = mutableStateOf(longArrayOf()),
    private val onAdded: (AnimeComment) -> Unit = {},
    private val onChanged: (AnimeComment) -> Unit = {},
) {
    val viewer = backend.viewer?.takeIf { it > 0 && backend.signedIn }
    val snapshots = snapshots?.takeIf { target == CommentTarget.Anime }
    val canPost = backend.signedIn && (target == CommentTarget.Anime || viewer != null)
    var expanded by mutableStateOf(true)
    var posted by mutableIntStateOf(0)
        private set
    private var pendingPost: String? = null
    var draft by mutableStateOf("")
    var spoiler by mutableStateOf(false)
    var sending by mutableStateOf(false)
        private set
    private var writeRevision = 0L
    var captchaRetry: CaptchaRetry? = null
        set(value) {
            field = value
            writeRevision++
        }
    var error by mutableStateOf<CommentFailure?>(null)
        private set
    val failed get() = error != null
    var order by mutableStateOf(CommentSort.New)
        private set
    var feed by mutableStateOf(comments(order))
        private set
    private var refreshJob by mutableStateOf<Job?>(null)
    val refreshing get() = refreshJob != null
    var refreshFailed by mutableStateOf(false)
        private set
    private var opened by mutableStateOf<DiscussionThread?>(null)
    val thread get() = opened?.feed
    val snapshotFailed get() = opened?.saveFailed == true
    val snapshotRevision get() = opened?.revision ?: 0
    var editor by mutableStateOf<DiscussionEditor?>(null)
        private set
    var panel by mutableStateOf<CommentPanel?>(null)
        private set

    private fun comments(sort: CommentSort, created: AnimeComment? = null): CommunityFeed<AnimeComment> {
        val initial = listOfNotNull(created?.takeIf { it.id > 0 && it.text.isNotBlank() })
        lateinit var page: CommunityFeed<AnimeComment>
        page = CommunityFeed(AnimeComment::id, initial) { offset ->
            val rows = backend.page(target, objectId, sort, offset, COMMENT_LIMIT)
            // The offset counts raw rows. A repeated page must not keep an automatic loader running.
            val more = rows.size >= COMMENT_LIMIT && (offset == 0 || run {
                val known = page.rows.mapTo(hashSetOf(), AnimeComment::id)
                rows.any { it.id > 0 && it.id !in known }
            })
            CommunityBatch(rows, (offset + rows.size).takeIf { more })
        }
        return page
    }

    fun sortBy(sort: CommentSort) {
        if (order == sort || sending || thread != null || editor != null || panel != null) return
        resetFeed(sort)
        error = null
    }

    private fun resetFeed(sort: CommentSort, created: AnimeComment? = null) {
        refreshJob = null
        refreshFailed = false
        order = sort
        feed = comments(sort, created)
    }

    suspend fun refresh() {
        if (feed.loading || sending || refreshJob?.isActive == true) return
        // A cancelled effect can still be waiting for IO when the user returns again.
        val request = currentCoroutineContext().job
        refreshJob = request
        refreshFailed = false
        try {
            // Preserve the loaded extent on a return from the separate discussion. Do not
            // replace the visible rows with a partial refresh if a later page fails.
            val depth = feed.nextOffset ?: feed.rows.size
            val fresh = comments(order)
            do {
                fresh.load()
                if (!request.isActive || refreshJob !== request) return
            } while (!fresh.failed && (fresh.nextOffset ?: Int.MAX_VALUE) < depth)
            if (fresh.failed) refreshFailed = true else feed = fresh
        } finally {
            if (refreshJob === request) refreshJob = null
        }
    }

    fun openThread(id: Long) {
        if (sending || thread != null || feed.loading || editor != null || panel != null) return
        val root = feed.rows.firstOrNull { it.id == id && it.childrenCount > 0 } ?: return
        openRoot(root)
    }

    /** Preview cards also open a thread for a root with no replies. */
    fun openRoot(root: AnimeComment) {
        if (sending || thread != null || editor != null || panel != null) return
        error = null
        opened = DiscussionThread(root, snapshots) {
            if (root.childrenCount > 0) backend.replies(root.id) else emptyList()
        }
    }

    suspend fun saveReadThread(current: CommunityFeed<AnimeComment>, title: String, explicitOptIn: Long? = null) {
        opened?.takeIf { it.feed === current }?.save(objectId, title, explicitOptIn)
    }

    fun begin(action: DiscussionAction, id: Long) {
        val current = thread ?: feed
        if (viewer == null || sending || current.loading || editor != null || panel != null) return
        val target = current.rows.firstOrNull { it.id == id && !it.deleted } ?: return
        if (action != DiscussionAction.Reply && target.userId != viewer) return
        error = null
        editor = DiscussionEditor(action, target, thread?.rows?.first()?.id ?: target.id)
    }

    fun openActions(id: Long) {
        val current = thread ?: feed
        if (sending || current.loading || editor != null || panel != null || id <= 0) return
        val comment = current.rows.firstOrNull { it.id == id && !it.deleted } ?: return
        error = null
        panel = CommentPanel.Menu(comment)
    }

    fun openVoters() {
        val comment = (panel as? CommentPanel.Menu)?.comment ?: return
        panel = CommentPanel.Voters(comment) { backend.voters(comment.id) }
    }

    fun openHistory() {
        if (viewer == null) return
        val comment = (panel as? CommentPanel.Menu)?.comment ?: return
        panel = CommentPanel.History(comment) { backend.history(comment.id) }
    }

    fun hasReported(id: Long) = id in reported.value

    fun canReport(comment: AnimeComment) =
        viewer != null && comment.userId > 0 && comment.userId != viewer && !comment.deleted &&
            comment.id > 0 && !hasReported(comment.id)

    fun requestReport() {
        val comment = (panel as? CommentPanel.Menu)?.comment ?: return
        if (canReport(comment)) panel = CommentPanel.Report(comment)
    }

    suspend fun confirmReport() {
        val confirmation = panel as? CommentPanel.Report ?: return
        val comment = confirmation.comment
        if (!canReport(comment)) return
        write(
            CommentFailure.Report, retryIf = { panel === confirmation && canReport(comment) },
            request = { backend.report(comment) },
        ) {
            reported.value += comment.id
            panel = CommentPanel.Menu(comment)
        }
    }

    // The dialog close button, Escape and right click all pop exactly one level.
    fun back(): Boolean {
        if (sending) return true
        writeRevision++
        val current = panel
        when {
            current is CommentPanel.Menu -> panel = null
            current is CommentPanel.Voters -> panel = CommentPanel.Menu(current.comment, CommentMenuAction.Voters)
            current is CommentPanel.History -> panel = CommentPanel.Menu(current.comment, CommentMenuAction.History)
            current is CommentPanel.Report -> panel = CommentPanel.Menu(current.comment, CommentMenuAction.Report)
            editor != null -> editor = null
            thread != null -> opened = null
            else -> return false
        }
        error = null
        return true
    }

    // A host may own a write across navigation or a CAPTCHA challenge. Its acknowledgement
    // must not clear a new draft or replay an earlier success after the screen is restored.
    fun requestPost(text: String, submit: (String) -> Unit) {
        if (!canPost || sending || text.isBlank() || thread != null) return
        writeRevision++
        val body = text.commentText(spoiler)
        draft = text
        pendingPost = body
        submit(body)
    }

    fun acknowledgePost(text: String, created: AnimeComment?) {
        if (pendingPost != text) return
        pendingPost = null
        posted(text, created)
    }

    private fun posted(text: String, created: AnimeComment?) {
        if (draft.commentText(spoiler) == text) {
            draft = ""
            spoiler = false
        }
        posted++
        // A confirmed post can omit the created row. Keep confirmation independent of the GET.
        resetFeed(CommentSort.New, created)
        if (created != null) onAdded(created)
    }

    suspend fun send(text: String = draft, submitted: (String) -> Unit = {}) {
        if (!canPost || sending || thread != null || text.isBlank() || editor != null || panel != null) return
        draft = text
        val hidden = spoiler
        val body = text.commentText(hidden)
        val page = feed
        write(
            CommentFailure.Send,
            retryIf = {
                feed === page && thread == null && editor == null && panel == null && draft == text && spoiler == hidden
            },
            request = { backend.post(target, objectId, body) },
        ) { created ->
            posted(body, created)
            submitted(text)
        }
    }

    suspend fun submitEditor(submitted: () -> Unit = {}) {
        if (viewer == null) return
        val current = thread
        val form = editor ?: return
        if (form.action != DiscussionAction.Delete && form.draft.isBlank()) return
        val comment = form.target
        val root = current?.rows?.first() ?: comment
        val input = form.draft
        val hidden = form.spoiler
        val text = input.commentText(hidden)
        write(
            CommentFailure.Change,
            retryIf = { editor === form && form.draft == input && form.spoiler == hidden },
            request = {
                when (form.action) {
                    DiscussionAction.Reply -> checkNotNull(backend.post(target, objectId, text, form.rootId, comment.id))
                    DiscussionAction.Edit -> backend.edit(comment, text)
                    DiscussionAction.Delete -> {
                        backend.delete(comment)
                        comment.copy(text = "", rawText = "", deleted = true, spoiler = false)
                    }
                }
            },
        ) { result ->
            when {
                form.action != DiscussionAction.Reply -> replace(result)
                current == null -> replace(root.copy(childrenCount = root.childrenCount + 1))
                else -> {
                    if (current.rows.none { it.id == result.id }) {
                        current.upsert(result)
                        replace(root.copy(childrenCount = maxOf(root.childrenCount + 1, current.rows.size - 1)))
                    }
                    current.scroll.requestScrollToItem(current.rows.indexOfFirst { it.id == result.id })
                }
            }
            editor = null
            submitted()
        }
    }

    fun canVote(comment: AnimeComment) =
        viewer != null && viewer != comment.userId && !comment.deleted && comment.id > 0 &&
            backend.voteOwner == viewer

    suspend fun vote(id: Long, direction: Int, selection: Int? = null) {
        val current = thread ?: feed
        if (current.loading || editor != null || panel != null || (direction != 1 && direction != -1)) return
        val comment = current.rows.firstOrNull { it.id == id && canVote(it) } ?: return
        val selected = selection ?: backend.selection(comment)
        val value = if (selected == direction) 0 else direction
        write(
            CommentFailure.Vote,
            retryIf = {
                editor == null && panel == null && (thread ?: feed) === current &&
                    current.rows.any { it === comment } && canVote(comment) && backend.selection(comment) == selected
            },
            request = { backend.vote(comment, value) },
        ) { it?.let(::replace) }
    }

    fun confirmVote(id: Long, result: ReadingVotes) {
        val comment = (thread ?: feed).rows.firstOrNull { it.id == id && canVote(it) } ?: return
        replace(comment.copy(vote = result.vote, likes = result.likes, dislikes = result.dislikes))
    }

    private fun replace(comment: AnimeComment) {
        val current = thread
        current?.upsert(comment)
        if (current == null || current.rows.first().id == comment.id) {
            feed.upsert(comment)
            onChanged(comment)
        }
    }

    private suspend fun <T> write(
        failure: CommentFailure, retryIf: (() -> Boolean)?, request: suspend () -> T, confirmed: (T) -> Unit,
    ) {
        if (sending || !canPost) return
        val revision = ++writeRevision
        sending = true
        error = null
        var committed = false
        try {
            val result = request()
            committed = true
            if (revision == writeRevision) confirmed(result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (challenge: CaptchaRequiredException) {
            // Only a rejected request may be repeated. A confirmation can trigger a separate refresh.
            if (committed || revision != writeRevision) return
            val accepted = retryIf != null && retryIf() && captchaRetry?.invoke(challenge) {
                if (revision == writeRevision) {
                    writeRevision++
                    if (retryIf()) write(failure, null, request, confirmed)
                }
            } == true
            if (!accepted) {
                writeRevision++
                error = CommentFailure.Captcha
            }
        } catch (_: Exception) {
            if (!committed && revision == writeRevision) error = failure
        } finally {
            sending = false
        }
    }
}
