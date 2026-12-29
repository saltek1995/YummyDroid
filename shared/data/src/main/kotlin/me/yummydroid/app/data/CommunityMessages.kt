package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

data class CommunityDialog(
    val userId: Long,
    val nickname: String,
    val avatarUrl: String,
    val preview: String,
    val deleted: Boolean,
    val unreadCount: Int,
    val date: Long,
    val blocked: Boolean?,
)

data class PrivateMessage(
    val id: Long,
    val text: String,
    val date: Long,
    val outgoing: Boolean,
    val read: Boolean,
    val deleted: Boolean,
    val senderId: Long,
    val rawText: String = text,
    val deletedById: Long = 0,
    val replyToId: Long? = null,
    val replyText: String = "",
) {
    val canRestore: Boolean
        get() = outgoing && deleted && (deletedById == 0L || deletedById == senderId)
}

data class CommunityMessagePage<T>(val items: List<T>, val next: Long?)

data class PrivateDialogStatus(val blocked: Boolean, val unreadCount: Int)

/** A single viewer's dialogs. Desktop owns the token for the lifetime of the signed-in UI. */
class MessageSession(
    internal val api: YummyAnimeApi,
    val profileId: Long,
    internal val tokenFor: (Long) -> String?,
) {
    constructor(api: YummyAnimeApi, profileId: Long, token: String) : this(api, profileId, { token }) {
        require(profileId > 0 && token.isNotBlank())
    }
}

suspend fun MessageSession.getCommunityDialogs(
    offset: Long = 0,
    limit: Int = 20,
): CommunityMessagePage<CommunityDialog> = withMessagingSession { token ->
    require(offset in 0L..100_000_000L && limit in 1..100)
    val rows = api.transport.get<DialogsResponse>(
        path = "/dialogs",
        params = listOf("limit" to limit.toString(), "offset" to offset.toString()),
        authToken = token,
    ).dialogs
    val items = rows.filter { it.userId > 0 }.distinctBy { it.userId }.map { row ->
        CommunityDialog(
            userId = row.userId,
            nickname = row.nickname.cleanApiText(),
            avatarUrl = row.avatars?.run { small.ifBlank { big }.ifBlank { full } }.normalizeUrl(),
            preview = row.preview.displayMessage(row.deleted),
            deleted = row.deleted,
            unreadCount = row.unreadCount.coerceAtLeast(0),
            date = row.date,
            blocked = row.banned,
        )
    }
    CommunityMessagePage(items, (offset + rows.size).takeIf { rows.size >= limit && it <= 100_000_000L })
}

suspend fun MessageSession.getPrivateMessages(
    recipientId: Long,
    startFrom: Long = 0,
    limit: Int = 20,
): CommunityMessagePage<PrivateMessage> = withMessagingSession { token ->
    require(recipientId > 0 && startFrom >= 0 && limit in 1..100)
    val rows = api.transport.get<List<PrivateMessageDto>>(
        path = "/dialogs/$recipientId/messages",
        params = listOf("limit" to limit.toString(), "start_from" to startFrom.toString()),
        authToken = token,
    )
    // Some pages include the cursor itself. Only advance to a strictly older message.
    val messages = rows.filter { it.id > 0 && (startFrom == 0L || it.id < startFrom) }
        .distinctBy { it.id }
        .sortedBy { it.id }
        .map { it.toMessage(profileId) }
    CommunityMessagePage(messages, messages.firstOrNull()?.id?.takeIf { rows.size >= limit })
}

suspend fun MessageSession.sendPrivateMessage(
    recipientId: Long,
    text: String,
    replyTo: PrivateMessage? = null,
): PrivateMessage = withMessagingSession { token ->
    require(recipientId > 0 && text.isNotBlank())
    if (replyTo != null) {
        require(replyTo.id > 0 && !replyTo.deleted)
        require(replyTo.senderId == if (replyTo.outgoing) profileId else recipientId)
    }
    val sent = api.transport.post<PrivateMessageDto, SendPrivateMessage>(
        path = "/dialogs/$recipientId/messages",
        body = SendPrivateMessage(message = text.trim(), replyToId = replyTo?.id),
        authToken = token,
    )
    check(sent.id > 0 && sent.fromId == profileId && !sent.deleted)
    check(sent.toId == null || sent.toId == recipientId)
    sent.toMessage(profileId)
}

suspend fun MessageSession.markPrivateMessagesRead(recipientId: Long) = withMessagingSession { token ->
    require(recipientId > 0)
    val receipt = api.transport.post<ReadReceipt, JsonObject>(
        path = "/dialogs/$recipientId/messages/read",
        body = JsonObject(emptyMap()),
        authToken = token,
    )
    check(receipt.ok)
}

suspend fun MessageSession.getPrivateDialogStatus(recipientId: Long): PrivateDialogStatus? = withMessagingSession { token ->
    require(recipientId > 0 && recipientId != profileId)
    val dialogs = api.transport.get<DialogsResponse>(
        path = "/dialogs",
        params = listOf("need_uid" to recipientId.toString(), "limit" to "1"),
        authToken = token,
    ).dialogs
    // need_uid prioritizes an existing dialog. There may be none before the first message.
    dialogs.firstOrNull { it.userId == recipientId }?.let { dialog ->
        PrivateDialogStatus(checkNotNull(dialog.banned), dialog.unreadCount.coerceAtLeast(0))
    }
}

suspend fun MessageSession.setPrivateDialogBlocked(recipientId: Long, blocked: Boolean) = withMessagingSession { token ->
    require(recipientId > 0 && recipientId != profileId)
    val transport = api.transport
    val path = "/dialogs/$recipientId/ban"
    // The path identifies the peer. The request body's user_id is for a member of a group chat.
    val body = JsonObject(emptyMap())
    val accepted = if (blocked) {
        transport.post<Boolean, JsonObject>(path, body, token)
    } else {
        transport.read<Boolean> {
            transport.requests.write(ApiWriteMethod.Delete, path, token) { transport.requests.jsonBody(body) }
        }
    }
    check(accepted)
}

suspend fun MessageSession.reportPrivateMessage(recipientId: Long, message: PrivateMessage) = withMessagingSession { token ->
    require(recipientId > 0 && recipientId != profileId && message.senderId == recipientId)
    require(message.id > 0 && !message.outgoing && !message.deleted)
    val transport = api.transport
    // The optional numeric reason defaults to 0. No other codes are specified for message reports.
    val accepted = transport.read<Boolean> {
        transport.requests.write(ApiWriteMethod.Post, "/dialogs/messages/${message.id}/claim", token)
    }
    check(accepted)
}

suspend fun MessageSession.editPrivateMessage(message: PrivateMessage, text: String): PrivateMessage = withMessagingSession { token ->
    require(text.isNotBlank())
    message.requireOwnedBy(profileId)
    api.transport.put<PrivateMessageDto, EditPrivateMessage>(
        path = "/dialogs/messages/${message.id}",
        body = EditPrivateMessage(text.trim()),
        authToken = token,
    ).changedMessage(profileId, message, deleted = false)
}

suspend fun MessageSession.deletePrivateMessage(message: PrivateMessage): PrivateMessage = withMessagingSession { token ->
    message.requireOwnedBy(profileId)
    val transport = api.transport
    // DELETE requires a JSON object. The reason is optional for one's own message.
    transport.read<PrivateMessageDto> {
        transport.requests.write(ApiWriteMethod.Delete, "/dialogs/messages/${message.id}", token) {
            transport.requests.jsonBody(JsonObject(emptyMap()))
        }
    }.changedMessage(profileId, message, deleted = true)
}

suspend fun MessageSession.restorePrivateMessage(message: PrivateMessage): PrivateMessage = withMessagingSession { token ->
    message.requireOwnedBy(profileId, restoring = true)
    val transport = api.transport
    transport.read<PrivateMessageDto> {
        transport.requests.write(ApiWriteMethod.Post, "/dialogs/messages/${message.id}/restore", token)
    }.changedMessage(profileId, message, deleted = false)
}

private fun PrivateMessage.requireOwnedBy(profileId: Long, restoring: Boolean = false) {
    require(id > 0 && outgoing && senderId == profileId)
    require(if (restoring) canRestore else !deleted)
}

private fun PrivateMessageDto.changedMessage(profileId: Long, original: PrivateMessage, deleted: Boolean): PrivateMessage {
    check(id == original.id && fromId == profileId)
    if (!deleted) check(!this.deleted)
    // A successful DELETE can return the original message in the API example. Never expose its text.
    return copy(deleted = deleted, date = date.takeIf { it > 0 } ?: original.date).toMessage(profileId)
}

private suspend fun <T> MessageSession.withMessagingSession(
    request: suspend (String) -> T,
): T = withContext(Dispatchers.IO) {
    val token = checkNotNull(tokenFor(profileId))
    val result = request(token)
    check(tokenFor(profileId) == token)
    result
}

private fun String.displayMessage(deleted: Boolean): String {
    if (deleted) return ""
    // A literal message such as "[ok]" can look like markup to the site's text cleaner.
    return cleanApiText().ifEmpty { trim() }
}

@Serializable
private data class DialogsResponse(val dialogs: List<DialogDto>)

@Serializable
private data class DialogDto(
    @SerialName("user_id") val userId: Long,
    val nickname: String = "",
    val banned: Boolean? = null,
    val avatars: AvatarDto? = null,
    @SerialName("last_message") val preview: String = "",
    @SerialName("last_message_deleted") val deleted: Boolean = false,
    @SerialName("unread_count") val unreadCount: Int = 0,
    val date: Long = 0,
)

@Serializable
private data class PrivateMessageDto(
    val id: Long,
    @SerialName("from_id") val fromId: Long,
    @SerialName("to_id") val toId: Long? = null,
    @SerialName("answer_to_id") val replyToId: Long = 0,
    @SerialName("message_to_answer") val replyText: String = "",
    val text: String = "",
    val date: Long = 0,
    val read: Boolean = false,
    val deleted: Boolean = false,
    @SerialName("deleted_by_id") val deletedById: Long = 0,
) {
    fun toMessage(profileId: Long) = PrivateMessage(
        id = id,
        text = text.displayMessage(deleted),
        date = date,
        outgoing = fromId == profileId,
        read = read,
        deleted = deleted,
        senderId = fromId,
        rawText = if (deleted) "" else text,
        deletedById = deletedById,
        replyToId = replyToId.takeIf { it > 0 && !deleted },
        replyText = if (replyToId > 0 && !deleted) replyText.displayMessage(false) else "",
    )
}

@Serializable
private data class SendPrivateMessage(val message: String, @SerialName("answer_msg_id") val replyToId: Long?)

@Serializable
private data class EditPrivateMessage(@SerialName("new_text") val text: String)

@Serializable
private data class ReadReceipt(val ok: Boolean)
