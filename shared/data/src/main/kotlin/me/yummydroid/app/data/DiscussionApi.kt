package me.yummydroid.app.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

enum class CommentTarget(val path: String) { Anime("anime"), Post("post"), Review("review") }

@Serializable
private data class DiscussionResponse(val comments: List<CommentDto>)

suspend fun YummyAnimeApi.getDiscussionPage(
    target: CommentTarget, objectId: Long, token: String?, sort: CommentSort, page: PageWindow,
): List<AnimeComment> {
    val (offset, limit) = page
    require(objectId > 0 && offset >= 0 && limit in 1..100)
    require(token == null || token.isNotBlank())
    val response = transport.get<DiscussionResponse>(
        path = "/comments/${target.path}/$objectId",
        params = listOf("limit" to limit.toString(), "skip" to offset.toString(), "sort" to sort.value),
        authToken = token,
    )
    // Keep every server row so callers can advance skip before merging pages by id.
    return response.comments.map { it.toAnimeComment() }
}

suspend fun YummyAnimeApi.getCommentReplies(commentId: Long, token: String?): List<AnimeComment> {
    require(commentId > 0 && (token == null || token.isNotBlank()))
    val page = transport.get<DiscussionResponse>("/comments/$commentId/children", authToken = token)
    return page.comments.map { it.toAnimeComment() }.filter { it.id > 0 && it.id != commentId }.distinctBy { it.id }
}

class DiscussionCommentDraft(
    val target: CommentTarget,
    val objectId: Long,
    val text: String,
    val parentId: Long? = null,
    val replyToId: Long? = null,
) {
    internal fun requestBody(): CommentRequestDto {
        require(objectId > 0 && text.isNotBlank())
        require((parentId == null && replyToId == null) ||
            (parentId != null && parentId > 0 && replyToId != null && replyToId > 0))
        return CommentRequestDto(text = text.trim(), parentComment = parentId, replyToComment = replyToId)
    }
}

suspend fun YummyAnimeApi.postDiscussionComment(
    profileId: Long, draft: DiscussionCommentDraft, token: String,
): AnimeComment {
    require(profileId > 0 && token.isNotBlank())
    val fields = transport.post<JsonObject, CommentRequestDto>(
        path = "/comments/${draft.target.path}/${draft.objectId}",
        body = draft.requestBody(),
        authToken = token,
    )
    val created = checkNotNull((fields["comment"] as? JsonObject ?: fields).commentFields()).toAnimeComment()
    check(created.userId == profileId && created.rawText.isNotBlank())
    check(created.id > 0 && created.id != draft.parentId && created.id != draft.replyToId)
    return created
}

suspend fun YummyAnimeApi.voteComment(profileId: Long, comment: AnimeComment, vote: Int, token: String): AnimeComment {
    require(profileId > 0 && token.isNotBlank())
    requireCommentVote(profileId, comment, vote)
    val result = sendCommunityVote(token, VoteTarget(VoteKind.Comment, comment.id), vote)
    return comment.copy(vote = vote, likes = result.likes, dislikes = result.dislikes)
}

fun requireCommentVote(profileId: Long, comment: AnimeComment, vote: Int) {
    require(comment.id > 0 && !comment.deleted && comment.userId != profileId && vote in -1..1)
}

suspend fun YummyAnimeApi.editComment(profileId: Long, comment: AnimeComment, text: String, token: String): AnimeComment {
    require(profileId > 0 && token.isNotBlank() && text.isNotBlank())
    requireOwnComment(profileId, comment)
    val fields = transport.patch<JsonObject, CommentRequestDto>(
        path = "/comments/${comment.id}",
        body = CommentRequestDto(text = text.trim()),
        authToken = token,
    )
    val edited = checkNotNull(fields.commentFields()).toAnimeComment()
    check(edited.id == comment.id && edited.rawText.isNotBlank())
    check(edited.userId == 0L || edited.userId == profileId)
    // A partial edit response must not erase the author or disconnect a thread from its replies.
    return comment.copy(
        text = edited.text, rawText = edited.rawText, spoiler = edited.spoiler,
        likes = if ("likes" in fields) edited.likes else comment.likes,
        dislikes = if ("dislikes" in fields) edited.dislikes else comment.dislikes,
        childrenCount = if ("children_count" in fields) edited.childrenCount else comment.childrenCount,
    )
}

suspend fun YummyAnimeApi.deleteComment(profileId: Long, comment: AnimeComment, token: String) {
    require(profileId > 0 && token.isNotBlank())
    requireOwnComment(profileId, comment)
    val deleted = transport.read<JsonElement> {
        transport.requests.write(ApiWriteMethod.Delete, "/comments/${comment.id}", token) {
            transport.requests.jsonBody(JsonObject(emptyMap()))
        }
    }
    check(deleted == JsonPrimitive(true))
}

suspend fun YummyAnimeApi.reportComment(profileId: Long, comment: AnimeComment, token: String) {
    require(profileId > 0 && token.isNotBlank())
    require(comment.id > 0 && !comment.deleted && comment.userId > 0 && comment.userId != profileId)
    // The request requires an object, but the optional numeric reason has no documented labels.
    val result = transport.put<JsonElement, JsonObject>(
        path = "/comments/${comment.id}/claim",
        body = JsonObject(emptyMap()),
        authToken = token,
    )
    check(result == JsonPrimitive(true))
}

fun requireOwnComment(profileId: Long, comment: AnimeComment) {
    require(comment.id > 0 && !comment.deleted && comment.userId == profileId)
}

data class CommentVoter(val userId: Long, val name: String, val avatarUrl: String, val vote: Int?)

data class CommentRevision(val current: AnimeComment, val previous: AnimeComment?)

// These endpoints may omit the payload or restrict access. Only an explicit empty list means no records.
suspend fun YummyAnimeApi.getCommentVoters(commentId: Long, token: String?): List<CommentVoter>? {
    val groups = commentInfo(commentId, "vote/users", token).voterGroups()
    if (groups.isEmpty()) return null
    val voters = groups.flatMap { (rows, groupVote) ->
        rows.mapNotNull { (it as? JsonObject)?.toVoter(groupVote) }
    }.distinctBy { it.userId }
    return voters.takeIf { it.isNotEmpty() || groups.all { (rows, _) -> rows.isEmpty() } }
}

private fun JsonElement?.voterGroups(): List<Pair<JsonArray, Int?>> = when (this) {
    is JsonArray -> listOf(this to null)
    is JsonObject -> {
        val users = (get("users") ?: get("votes")) as? JsonArray
        if (users != null) listOf(users to null) else listOfNotNull(
            (get("likes") as? JsonArray)?.let { it to 1 },
            (get("dislikes") as? JsonArray)?.let { it to -1 },
        )
    }
    else -> emptyList()
}

private fun JsonObject.toVoter(groupVote: Int?): CommentVoter? {
    val user = commentFields()?.toAnimeComment() ?: return null
    // A vote record may have its own id, separate from a hidden or removed user.
    val id = if ("user_id" in this || "user" in this) user.userId else user.id
    if (id <= 0) return null
    val vote = ((get("vote") ?: get("action")) as? JsonPrimitive)?.intOrNull
    return CommentVoter(id, user.userName, user.avatarUrl, groupVote ?: vote?.takeIf { it == -1 || it == 1 })
}

suspend fun YummyAnimeApi.getCommentHistory(commentId: Long, token: String): List<CommentRevision>? {
    val rows = when (val payload = commentInfo(commentId, "history", token)) {
        is JsonArray -> payload
        is JsonObject -> payload["history"] as? JsonArray
        else -> null
    } ?: return null
    val revisions = rows.mapNotNull { item ->
        val row = item as? JsonObject ?: return@mapNotNull null
        val change = ((row["change_type"] ?: row["type"]) as? JsonPrimitive)?.contentOrNull
        if (change != null && change != "edit") return@mapNotNull null
        val fields = row.commentFields() ?: return@mapNotNull null
        if (fields.deletedAt > 0) return@mapNotNull null
        val current = fields.copy(text = row.textField("new_text") ?: fields.text).toAnimeComment()
        if (current.text.isBlank()) return@mapNotNull null
        val previous = row.textField("old_text")?.takeIf { it.isNotBlank() }?.let {
            fields.copy(text = it).toAnimeComment()
        }
        CommentRevision(current, previous)
    }
    return revisions.takeIf { it.isNotEmpty() || rows.isEmpty() }
}

private suspend fun YummyAnimeApi.commentInfo(commentId: Long, path: String, token: String?): JsonElement? {
    require(commentId > 0 && (token == null || token.isNotBlank()))
    return try {
        transport.get<JsonElement?>("/comments/$commentId/$path", authToken = token)
    } catch (error: ApiHttpException) {
        if (error.statusCode != 401 && error.statusCode != 403) throw error
        null
    }
}

private fun JsonObject.commentFields(): CommentDto? = try {
    YUMMY_ANIME_API_JSON.decodeFromJsonElement(CommentDto.serializer(), this)
} catch (_: SerializationException) {
    null
}

private fun JsonObject.textField(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
