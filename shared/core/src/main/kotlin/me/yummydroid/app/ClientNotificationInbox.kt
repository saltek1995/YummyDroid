package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.data.ProfileNotificationDeletion
import me.yummydroid.app.data.ProfileNotificationPage
import me.yummydroid.app.data.ProfileNotificationUpdate
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.merge

const val PROFILE_NOTIFICATION_FETCH_LIMIT = 80
const val NOTIFICATION_DELETE_FAILED_KEY = "notification_delete_rejected"

class ProfileNotificationCoordinator(
    private val runtime: ProfileNotificationRuntime? = null,
    private val fetchNotifications: suspend (Long, Int, Int) -> ProfileNotificationPage,
    private val markNotificationRead: suspend (Long, Long) -> Unit,
    private val markAllNotificationsRead: suspend (Long) -> Unit,
    private val deleteNotifications: suspend (Long, Set<Long>) -> ProfileNotificationDeletion,
) {
    companion object {
        // UI reads, edits and background refreshes share one ordered operation stream.
        val operationMutex = Mutex()
    }

    suspend fun load(
        profileId: Long,
        offset: Int = 0,
        previous: List<SiteNotification> = emptyList(),
        previousUnread: Int? = null,
    ): ProfileNotificationPage = operationMutex.withLock {
        val page = fetchNotifications(profileId, offset, PROFILE_NOTIFICATION_FETCH_LIMIT)
        currentCoroutineContext().ensureActive()
        val merged = page.merge(previous, previousUnread, offset, PROFILE_NOTIFICATION_FETCH_LIMIT)
        val update = if (page.received >= PROFILE_NOTIFICATION_FETCH_LIMIT) {
            ProfileNotificationUpdate.Partial
        } else {
            ProfileNotificationUpdate.Complete
        }
        runtime?.synchronize(profileId, merged.notifications, update, merged.unread)
        currentCoroutineContext().ensureActive()
        merged
    }

    suspend fun markRead(
        profileId: Long,
        notificationId: Long,
        notifications: List<SiteNotification>,
        unread: Int? = null,
    ) = operationMutex.withLock {
        synchronizeAfterMutation(profileId, notifications, unread, ProfileNotificationUpdate.MarkRead(notificationId)) {
            markNotificationRead(profileId, notificationId)
        }
    }

    suspend fun markAllRead(
        profileId: Long,
        notifications: List<SiteNotification>,
    ) = operationMutex.withLock {
        synchronizeAfterMutation(profileId, notifications, 0, ProfileNotificationUpdate.MarkAllRead) {
            markAllNotificationsRead(profileId)
        }
    }

    suspend fun delete(
        profileId: Long,
        notificationId: Long,
        notifications: List<SiteNotification>,
        unread: Int? = null,
    ) = operationMutex.withLock {
        synchronizeAfterMutation(profileId, notifications, unread, ProfileNotificationUpdate.Delete(setOf(notificationId))) {
            val result = deleteNotifications(profileId, setOf(notificationId))
            result.failure?.let { throw it }
            check(notificationId in result.deletedIds) { NOTIFICATION_DELETE_FAILED_KEY }
        }
    }

    suspend fun deleteSelected(
        profileId: Long,
        ids: Set<Long>,
        notifications: List<SiteNotification>,
        unread: Int? = null,
    ): ProfileNotificationDeletion = operationMutex.withLock {
        val selected = notifications.mapNotNullTo(linkedSetOf()) { it.id.takeIf { id -> id > 0L && id in ids } }
        if (selected.isEmpty()) return@withLock ProfileNotificationDeletion(emptySet())
        val response = deleteNotifications(profileId, selected)
        val result = response.copy(deletedIds = response.deletedIds.intersect(selected))
        currentCoroutineContext().ensureActive()
        if (result.deletedIds.isNotEmpty()) {
            try {
                val remaining = NotificationInboxSnapshot(notifications, unread).deleted(result.deletedIds)
                runtime?.synchronize(
                    profileId, remaining.rows, ProfileNotificationUpdate.Delete(result.deletedIds), remaining.unread,
                )
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (failure is CancellationException) throw failure
                // A failed device badge update must not restore rows already deleted on the server.
                return@withLock result.copy(failure = result.failure ?: failure)
            }
        }
        result
    }

    private suspend fun synchronizeAfterMutation(
        profileId: Long,
        notifications: List<SiteNotification>,
        unread: Int?,
        update: ProfileNotificationUpdate,
        mutation: suspend () -> Unit,
    ): Throwable? {
        mutation()
        currentCoroutineContext().ensureActive()
        return try {
            runtime?.synchronize(profileId, notifications, update, unread)
            null
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (failure is CancellationException) throw failure
            // The site already accepted the change. Report a device error without retrying the write.
            failure
        }
    }
}

interface ProfileNotificationRuntime {
    suspend fun synchronize(
        profileId: Long,
        notifications: List<SiteNotification>,
        update: ProfileNotificationUpdate,
        unread: Int?,
    )
}

data class NotificationInboxSnapshot(
    val rows: List<SiteNotification>,
    val unread: Int? = null,
    val paging: PagingUiState = PagingUiState(canLoadMore = false),
    val loading: Boolean = false,
    val error: String? = null,
) {
    fun read(id: Long): NotificationInboxSnapshot {
        if (rows.none { it.id == id && !it.viewed }) return this
        return updated(rows.map { if (it.id == id) it.copy(viewed = true) else it })
    }

    fun readAll() = copy(rows = rows.map { it.copy(viewed = true) }, unread = 0)

    fun deleted(ids: Set<Long>): NotificationInboxSnapshot {
        val remaining = rows.filterNot { it.id in ids }
        val removed = rows.size - remaining.size
        if (removed == 0) return this
        return updated(remaining).copy(
            paging = paging.copy(nextOffset = paging.nextOffset?.let { (it - removed).coerceAtLeast(0) }),
        )
    }

    private fun updated(remaining: List<SiteNotification>): NotificationInboxSnapshot {
        val loaded = remaining.count { !it.viewed }
        val outside = unread?.let { (it - rows.count { row -> !row.viewed }).coerceAtLeast(0) }
        return copy(rows = remaining, unread = outside?.plus(loaded))
    }
}

fun ProfileNotificationPage.inboxSnapshot(offset: Int, previousSize: Int): NotificationInboxSnapshot {
    val next = offset + received
    val advanced = offset == 0 || notifications.size > previousSize
    return NotificationInboxSnapshot(
        notifications, unread,
        PagingUiState(
            nextOffset = next,
            canLoadMore = advanced && received >= PROFILE_NOTIFICATION_FETCH_LIMIT && next in (offset + 1)..100_000_000,
        ),
    )
}
