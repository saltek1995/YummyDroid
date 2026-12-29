package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.NotificationInboxCommand
import me.yummydroid.app.NotificationInboxController
import me.yummydroid.app.NotificationInboxSnapshot
import me.yummydroid.app.ProfileNotificationCoordinator
import me.yummydroid.app.data.NotificationLink
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.deleteNotificationSelection
import me.yummydroid.app.data.viewerNotificationPage

internal class DesktopNotificationInbox(
    private val api: YummyAnimeApi,
    private val token: String,
    val viewerId: Long,
    private val revision: Long = 0,
    onUnread: (Int) -> Unit,
) {
    private var released = false
    val available get() = !released && viewerId > 0 && token.isNotBlank()
    val scroll = LazyListState()
    var lastOpened by mutableStateOf<Long?>(null)
    private var snapshot by mutableStateOf(NotificationInboxSnapshot(emptyList()))
    private var actionError by mutableStateOf<String?>(null)
    private var openError by mutableStateOf<String?>(null)
    val state get() = snapshot.copy(error = openError ?: actionError ?: snapshot.error)
    val rows get() = snapshot.rows
    val nextOffset get() = snapshot.paging.nextOffset.takeIf { snapshot.paging.canLoadMore }
    val unread get() = snapshot.unread
    val busy get() = snapshot.loading || snapshot.paging.isLoadingMore
    val error get() = state.error ?: snapshot.paging.error

    private val controller = NotificationInboxController(
        coordinator = ProfileNotificationCoordinator(
            fetchNotifications = { viewer, offset, limit -> api.viewerNotificationPage(viewer, token, offset, limit) },
            markNotificationRead = { _, id -> check(api.markProfileNotificationRead(id, token)) },
            markAllNotificationsRead = { check(api.markProfileNotificationsRead(token)) },
            deleteNotifications = { _, ids -> api.deleteNotificationSelection(token, ids) },
        ),
        activeViewer = { viewerId.takeIf { available } },
        current = { snapshot },
        publish = { snapshot = it },
        onStarted = { actionError = null },
        onUnread = onUnread,
        loadError = { _, append ->
            if (append) "Не удалось загрузить следующие уведомления" else "Не удалось обновить уведомления"
        },
        onFailure = { request, _, _ ->
            actionError = when (request) {
                is NotificationInboxCommand.Read -> "Не удалось отметить уведомление прочитанным"
                NotificationInboxCommand.ReadAll -> "Не удалось отметить уведомления прочитанными"
                is NotificationInboxCommand.Delete -> "Не удалось удалить все выбранные уведомления"
                else -> null
            }
        },
    )

    fun belongsTo(api: YummyAnimeApi, token: String, viewerId: Long, revision: Long) =
        !released && this.api === api && this.token == token && this.viewerId == viewerId && this.revision == revision

    fun release() {
        released = true
        controller.cancel()
    }

    suspend fun loadIfNeeded() {
        if (snapshot.paging.nextOffset == null && !snapshot.loading) load()
    }

    private suspend fun request(command: NotificationInboxCommand) = coroutineScope {
        openError = null
        if (available) controller.submit(this, command)
        else if (!released) actionError = "Не удалось обновить уведомления"
    }

    suspend fun load(more: Boolean = false) =
        request(if (more) NotificationInboxCommand.Append else NotificationInboxCommand.Refresh)

    suspend fun read(item: SiteNotification, open: (suspend SiteNotification.(NotificationLink?) -> Unit)? = null) =
        coroutineScope {
            if (!available) return@coroutineScope
            val row = rows.firstOrNull { it.id == item.id } ?: return@coroutineScope
            openError = null
            controller.submit(this, NotificationInboxCommand.Read(row.id))
            // A read receipt can be slow or rejected. The link still belongs to the viewer.
            if (open != null) try {
                val target = row.destination(viewerId) { alias -> api.getAnimeWithVideos(alias, token).first.id }
                currentCoroutineContext().ensureActive()
                if (available) {
                    lastOpened = row.id
                    row.open(target)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                if (available) openError = "Не удалось открыть уведомление"
            }
        }

    suspend fun readAll() = request(NotificationInboxCommand.ReadAll)

    suspend fun delete(ids: Set<Long>, onRemaining: (Set<Long>) -> Unit = {}) =
        request(NotificationInboxCommand.Delete(ids, onRemaining))
}
