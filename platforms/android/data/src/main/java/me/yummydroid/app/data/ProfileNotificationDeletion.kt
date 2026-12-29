package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// DELETE /profile/notifications clears the entire inbox, including hidden and unloaded rows.
// Always use the per-ID route and keep the original account's credential for the whole batch.
suspend fun YummyAnimeRepository.deleteSelectedProfileNotifications(
    profileId: Long,
    ids: Set<Long>,
): ProfileNotificationDeletion = withContext(Dispatchers.IO) {
    val token = authStorage?.tokenForProfile(profileId) ?: return@withContext ProfileNotificationDeletion(emptySet())
    api.deleteNotificationSelection(token, ids) { authStorage.tokenForProfile(profileId) == token }
}
