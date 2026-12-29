package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun YummyAnimeRepository.commentBackend(viewerId: Long?): ClientCommentBackend =
    ClientCommentBackend.forProfile(
        api, viewerId, tokenForProfile = { authStorage?.tokenForProfile(it) },
        votes = viewerId?.let { owner ->
            CommentVotes(
                owner,
                submit = { target, value -> communityVotes.submit(owner, target, value) },
                selection = { target, server, revision ->
                    communityVotes.state.value.takeIf { it.profileId == owner }?.selection(target, server, revision) ?: server
                },
            )
        },
    )

suspend fun YummyAnimeRepository.getDiscussionPage(
    target: CommentTarget, objectId: Long, viewerId: Long?, sort: CommentSort, offset: Int, limit: Int,
): List<AnimeComment> = commentBackend(viewerId).page(target, objectId, sort, offset, limit)

suspend fun YummyAnimeRepository.getCommentReplies(commentId: Long): List<AnimeComment> = withContext(Dispatchers.IO) {
    getCommentReplies(commentId, authStorage?.readProfile()?.id)
}

suspend fun YummyAnimeRepository.getCommentReplies(
    commentId: Long, viewerId: Long?,
): List<AnimeComment> = commentBackend(viewerId).replies(commentId)

suspend fun YummyAnimeRepository.postCommentReply(
    profileId: Long, animeId: Long, parentId: Long, replyToId: Long, text: String,
): AnimeComment = postDiscussionComment(profileId, CommentTarget.Anime, animeId, text, parentId, replyToId)

suspend fun YummyAnimeRepository.postDiscussionComment(
    profileId: Long,
    target: CommentTarget,
    objectId: Long,
    text: String,
    parentId: Long? = null,
    replyToId: Long? = null,
): AnimeComment = checkNotNull(commentBackend(profileId).post(target, objectId, text, parentId, replyToId))

suspend fun YummyAnimeRepository.voteComment(
    profileId: Long, comment: AnimeComment, vote: Int,
): AnimeComment = commentBackend(profileId).vote(comment, vote) ?: comment

suspend fun YummyAnimeRepository.editComment(
    profileId: Long, comment: AnimeComment, text: String,
): AnimeComment = commentBackend(profileId).edit(comment, text)

suspend fun YummyAnimeRepository.deleteComment(profileId: Long, comment: AnimeComment) =
    commentBackend(profileId).delete(comment)

suspend fun YummyAnimeRepository.reportComment(profileId: Long, comment: AnimeComment) =
    commentBackend(profileId).report(comment)

suspend fun YummyAnimeRepository.getCommentVoters(
    commentId: Long, viewerId: Long?,
): List<CommentVoter>? = commentBackend(viewerId).voters(commentId)

suspend fun YummyAnimeRepository.getCommentHistory(
    commentId: Long, viewerId: Long,
): List<CommentRevision>? = commentBackend(viewerId).history(commentId)
