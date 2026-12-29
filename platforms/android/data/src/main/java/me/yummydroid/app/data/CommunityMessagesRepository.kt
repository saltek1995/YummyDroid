package me.yummydroid.app.data

fun YummyAnimeRepository.messages(profileId: Long) =
    MessageSession(api, profileId) { authStorage?.tokenForProfile(it) }

suspend fun YummyAnimeRepository.getCommunityDialogs(
    profileId: Long,
    offset: Long = 0,
    limit: Int = 20,
) = messages(profileId).getCommunityDialogs(offset, limit)

suspend fun YummyAnimeRepository.getPrivateMessages(
    profileId: Long,
    recipientId: Long,
    startFrom: Long = 0,
    limit: Int = 20,
) = messages(profileId).getPrivateMessages(recipientId, startFrom, limit)

suspend fun YummyAnimeRepository.sendPrivateMessage(
    profileId: Long,
    recipientId: Long,
    text: String,
    replyTo: PrivateMessage? = null,
) = messages(profileId).sendPrivateMessage(recipientId, text, replyTo)

suspend fun YummyAnimeRepository.markPrivateMessagesRead(
    profileId: Long,
    recipientId: Long,
) = messages(profileId).markPrivateMessagesRead(recipientId)

suspend fun YummyAnimeRepository.getPrivateDialogStatus(
    profileId: Long,
    recipientId: Long,
) = messages(profileId).getPrivateDialogStatus(recipientId)

suspend fun YummyAnimeRepository.setPrivateDialogBlocked(
    profileId: Long,
    recipientId: Long,
    blocked: Boolean,
) = messages(profileId).setPrivateDialogBlocked(recipientId, blocked)

suspend fun YummyAnimeRepository.reportPrivateMessage(
    profileId: Long,
    recipientId: Long,
    message: PrivateMessage,
) = messages(profileId).reportPrivateMessage(recipientId, message)

suspend fun YummyAnimeRepository.editPrivateMessage(
    profileId: Long,
    message: PrivateMessage,
    text: String,
) = messages(profileId).editPrivateMessage(message, text)

suspend fun YummyAnimeRepository.deletePrivateMessage(
    profileId: Long,
    message: PrivateMessage,
) = messages(profileId).deletePrivateMessage(message)

suspend fun YummyAnimeRepository.restorePrivateMessage(
    profileId: Long,
    message: PrivateMessage,
) = messages(profileId).restorePrivateMessage(message)
