package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One viewer's requests. The discussion state owns the target and object ID. */
interface CommentBackend {
    val viewer: Long?
    val signedIn: Boolean
    val voteOwner: Long? get() = viewer
    suspend fun page(
        target: CommentTarget, objectId: Long, sort: CommentSort, offset: Int, limit: Int,
    ): List<AnimeComment>
    suspend fun replies(id: Long): List<AnimeComment>
    suspend fun voters(id: Long): List<CommentVoter>?
    suspend fun history(id: Long): List<CommentRevision>?
    suspend fun report(comment: AnimeComment)
    suspend fun post(
        target: CommentTarget, objectId: Long, text: String, parentId: Long? = null, replyTo: Long? = null,
    ): AnimeComment?
    suspend fun edit(comment: AnimeComment, text: String): AnimeComment
    suspend fun delete(comment: AnimeComment)
    suspend fun vote(comment: AnimeComment, value: Int): AnimeComment?
    fun selection(comment: AnimeComment): Int = comment.vote
}

class CommentVotes(
    val owner: Long,
    val submit: suspend (VoteTarget, Int) -> ReadingVotes?,
    val selection: (VoteTarget, Int, Long) -> Int = { _, server, _ -> server },
)

class ClientCommentBackend private constructor(
    private val api: YummyAnimeApi,
    override val viewer: Long?,
    override val signedIn: Boolean,
    private val token: () -> String?,
    private val votes: CommentVotes?,
) : CommentBackend {
    companion object {
        /** Credentials from storage must be resolved off the UI thread, even for the first page. */
        fun forProfile(
            api: YummyAnimeApi, viewerId: Long?, tokenForProfile: (Long) -> String?, votes: CommentVotes? = null,
        ): ClientCommentBackend {
            val viewer = viewerId?.takeIf { it > 0 }
            return ClientCommentBackend(api, viewer, viewer != null, { viewer?.let(tokenForProfile) }, votes)
        }

        fun forSession(
            api: YummyAnimeApi, target: CommentTarget, token: String?, viewerId: Long?, votes: CommentVotes? = null,
        ): ClientCommentBackend {
            val viewer = viewerId?.takeIf { it > 0 && !token.isNullOrBlank() }
            // Only the anime endpoint accepts a session before the profile is known.
            val session = token?.takeIf { it.isNotBlank() && (target == CommentTarget.Anime || viewer != null) }
            return ClientCommentBackend(api, viewer, session != null, { session }, votes)
        }
    }

    private suspend fun <T> request(action: suspend (String?) -> T): T = withContext(Dispatchers.IO) {
        val session = token()
        if (signedIn) check(!session.isNullOrBlank())
        val result = action(session)
        currentCoroutineContext().ensureActive()
        check(token() == session)
        result
    }

    override suspend fun page(target: CommentTarget, objectId: Long, sort: CommentSort, offset: Int, limit: Int) =
        request { api.getDiscussionPage(target, objectId, it, sort, PageWindow(offset, limit)) }
    override suspend fun replies(id: Long) = request { api.getCommentReplies(id, it) }
    override suspend fun voters(id: Long) = request { api.getCommentVoters(id, it) }
    override suspend fun history(id: Long) = request {
        checkNotNull(viewer)
        api.getCommentHistory(id, checkNotNull(it))
    }
    override suspend fun report(comment: AnimeComment) =
        request { api.reportComment(checkNotNull(viewer), comment, checkNotNull(it)) }

    override suspend fun post(
        target: CommentTarget, objectId: Long, text: String, parentId: Long?, replyTo: Long?,
    ) = request { session ->
        val credential = checkNotNull(session)
        if (target == CommentTarget.Anime && parentId == null && replyTo == null) {
            // A top-level anime post may be acknowledged without returning a comment.
            api.addAnimeComment(objectId, text, credential)?.also {
                check(it.id > 0 && it.rawText.isNotBlank() && !it.deleted)
                // Some successful responses include only the new ID and text.
                check(viewer == null || it.userId == 0L || it.userId == viewer)
            }
        } else {
            val draft = DiscussionCommentDraft(target, objectId, text, parentId, replyTo)
            api.postDiscussionComment(checkNotNull(viewer), draft, credential)
        }
    }

    override suspend fun edit(comment: AnimeComment, text: String) =
        request { api.editComment(checkNotNull(viewer), comment, text, checkNotNull(it)) }
    override suspend fun delete(comment: AnimeComment) =
        request { api.deleteComment(checkNotNull(viewer), comment, checkNotNull(it)) }

    override val voteOwner get() = votes?.owner ?: viewer
    override fun selection(comment: AnimeComment): Int {
        val queue = votes?.takeIf { it.owner == viewer } ?: return comment.vote
        return queue.selection(VoteTarget(VoteKind.Comment, comment.id), comment.vote, comment.voteRevision)
    }

    override suspend fun vote(comment: AnimeComment, value: Int): AnimeComment? {
        val owner = checkNotNull(viewer)
        check(owner == voteOwner)
        requireCommentVote(owner, comment, value)
        if (votes == null) return request { api.voteComment(owner, comment, value, checkNotNull(it)) }
        // The queue checks the active session itself. A pending vote has no confirmed totals.
        val confirmed = votes.submit(VoteTarget(VoteKind.Comment, comment.id), value) ?: return null
        return comment.copy(vote = confirmed.vote, likes = confirmed.likes, dislikes = confirmed.dislikes)
    }
}
