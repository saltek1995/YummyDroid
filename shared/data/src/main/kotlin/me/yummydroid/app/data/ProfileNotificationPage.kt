package me.yummydroid.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

// Offset counts server rows, including malformed rows omitted by the DTO mapper.
data class ProfileNotificationPage(
    val notifications: List<SiteNotification>,
    val received: Int = notifications.size,
    val unread: Int? = null,
)

fun ProfileNotificationPage.merge(
    previous: List<SiteNotification>,
    previousUnread: Int?,
    offset: Int,
    limit: Int,
): ProfileNotificationPage {
    val merged = (previous + notifications).distinctBy(SiteNotification::id)
        .sortedByDescending(SiteNotification::dateSeconds)
    val loaded = merged.count { !it.viewed }
    // A partial response supplies a lower bound. Keep any known account total.
    val total = unread ?: previousUnread.takeIf { offset != 0 || received >= limit }
    return copy(notifications = merged, unread = total?.coerceAtLeast(loaded) ?: loaded.takeIf { received < limit })
}

suspend fun YummyAnimeApi.viewerNotificationPage(
    profileId: Long,
    token: String,
    offset: Int,
    limit: Int,
): ProfileNotificationPage {
    val page = getProfileNotificationPage(token, offset, limit)
    if (offset != 0) return page
    val total = try {
        getProfile(token).takeIf { it.id == profileId }?.unreadNotifications
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }
    return page.copy(unread = total)
}

data class ProfileNotificationDeletion(val deletedIds: Set<Long>, val failure: Throwable? = null)

// Unqualified DELETE clears hidden rows and pages the user never saw.
suspend fun YummyAnimeApi.deleteNotificationSelection(
    token: String,
    ids: Set<Long>,
    active: () -> Boolean = { true },
): ProfileNotificationDeletion {
    val deleted = linkedSetOf<Long>()
    for (id in ids) {
        currentCoroutineContext().ensureActive()
        if (id <= 0L) continue
        if (!active()) break
        try {
            if (deleteProfileNotification(id, token)) deleted += id
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            // A rejected row need not block the rest. Stop on session, captcha, transport or server errors.
            if (failure.isRejectedNotification()) continue
            return ProfileNotificationDeletion(deleted, failure)
        }
    }
    currentCoroutineContext().ensureActive()
    return ProfileNotificationDeletion(deleted)
}

private fun Exception.isRejectedNotification(): Boolean =
    this is ApiHttpException && statusCode in setOf(400, 404, 409, 422)

@Serializable
data class CachedProfileNotifications(
    val profileId: Long,
    val savedAtMs: Long,
    val notifications: List<SiteNotification>,
)

sealed interface ProfileNotificationUpdate {
    data object Complete : ProfileNotificationUpdate
    data object Partial : ProfileNotificationUpdate
    data class MarkRead(val id: Long) : ProfileNotificationUpdate
    data object MarkAllRead : ProfileNotificationUpdate
    data class Delete(val ids: Set<Long>) : ProfileNotificationUpdate
}

const val MAX_CACHED_NOTIFICATIONS = 320

suspend fun ProfileNotificationUpdate.offlineNotifications(
    notifications: List<SiteNotification>,
    previous: suspend () -> List<SiteNotification>?,
): List<SiteNotification> {
    val incoming = notifications.take(MAX_CACHED_NOTIFICATIONS)
    val updated = when (val update = this) {
        ProfileNotificationUpdate.Complete -> incoming
        ProfileNotificationUpdate.Partial -> {
            if (incoming.size == MAX_CACHED_NOTIFICATIONS) incoming else {
                val previous = previous().orEmpty()
                val ids = incoming.mapTo(hashSetOf(), SiteNotification::id)
                // The server replaces the entire covered prefix, including any rows since deleted.
                // Use the last overlap to distinguish rows sharing the boundary timestamp.
                val boundary = previous.indexOfLast { it.id in ids }
                val oldest = incoming.lastOrNull()?.dateSeconds ?: Long.MAX_VALUE
                incoming + previous.drop(boundary + 1).filter { it.dateSeconds <= oldest }
            }
        }
        // An edit only describes the affected IDs. Other pages can be absent from the UI.
        is ProfileNotificationUpdate.Delete ->
            (previous() ?: incoming).filterNot { it.id in update.ids }
        is ProfileNotificationUpdate.MarkRead ->
            (previous() ?: incoming).map { if (it.id == update.id) it.copy(viewed = true) else it }
        ProfileNotificationUpdate.MarkAllRead ->
            (previous() ?: incoming).map { it.copy(viewed = true) }
    }
    return updated.take(MAX_CACHED_NOTIFICATIONS).map {
        // The offline reader cannot follow links or perform account actions.
        it.copy(
            title = it.title.take(256), text = it.text.take(2048), type = it.type.take(64),
            subType = it.subType.take(64), clickUrl = "", objectId = 0L,
        )
    }
}
