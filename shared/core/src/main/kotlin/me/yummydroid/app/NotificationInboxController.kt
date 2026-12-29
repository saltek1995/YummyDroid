package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

sealed interface NotificationInboxCommand {
    data object Refresh : NotificationInboxCommand
    data object Append : NotificationInboxCommand
    data class Read(val id: Long) : NotificationInboxCommand
    data object ReadAll : NotificationInboxCommand
    data class Delete(val ids: Set<Long>, val onRemaining: (Set<Long>) -> Unit = {}) : NotificationInboxCommand
}

/** UI commands for one active session. The coordinator also serializes device background work. */
class NotificationInboxController(
    private val coordinator: ProfileNotificationCoordinator,
    private val activeViewer: () -> Long?,
    private val current: () -> NotificationInboxSnapshot,
    private val publish: (NotificationInboxSnapshot) -> Unit,
    private val loadError: (Throwable, Boolean) -> String,
    private val onStarted: () -> Unit = {},
    private val onUnread: (Int) -> Unit = {},
    private val onFailure: (NotificationInboxCommand, Throwable, (() -> Unit)?) -> Unit = { _, _, _ -> },
) {
    private val operations = SerialStateOperationCoordinator()
    private var pendingAppend: Job? = null
    // A later command must not invalidate an earlier confirmation. Only session changes do that.
    private var session = 0L

    fun cancel() {
        session++
        pendingAppend = null
        operations.cancel()
    }

    fun submit(scope: CoroutineScope, command: NotificationInboxCommand) {
        val viewer = activeViewer()?.takeIf { it > 0 } ?: return
        val owner = session
        fun active() = session == owner && activeViewer() == viewer
        if (command == NotificationInboxCommand.Append && pendingAppend?.isActive == true) return
        val request = if (command is NotificationInboxCommand.Delete) command.copy(ids = command.ids.toSet()) else command
        val job = operations.launch(scope) {
            if (!active()) return@launch
            val previous = current()
            val append = request == NotificationInboxCommand.Append
            val loading = append || request == NotificationInboxCommand.Refresh
            val paging = previous.paging
            val offset = if (append) paging.nextOffset?.takeIf { paging.canLoadMore } ?: return@launch else 0
            onStarted()
            if (loading) publish(previous.copy(
                loading = !append, error = null,
                paging = paging.copy(isLoadingMore = append, error = null),
            ))
            val result = try {
                execute(viewer, request, previous, offset)
            } catch (failure: Exception) {
                if (failure is CancellationException || !currentCoroutineContext().isActive) {
                    // A covered screen can lose its composition while retaining this session.
                    if (loading && active()) publish(previous.copy(unread = current().unread))
                    currentCoroutineContext().ensureActive()
                    throw failure
                }
                Outcome(failure = failure)
            }
            currentCoroutineContext().ensureActive()
            if (!active()) return@launch
            result.update?.let { update ->
                val next = update(current())
                publish(next)
                if (active()) next.unread?.let(onUnread)
            }
            if (!active()) return@launch
            var failure = result.failure
            var retry = request.takeIf { result.update == null }
            if (request is NotificationInboxCommand.Delete) {
                val remaining = current().rows.mapNotNullTo(linkedSetOf()) {
                    it.id.takeIf { id -> id > 0 && id in request.ids }
                }
                request.onRemaining(remaining)
                retry = if (remaining.isEmpty()) null else request.copy(ids = remaining)
                if (failure == null && remaining.isNotEmpty()) failure = IllegalStateException(NOTIFICATION_DELETE_FAILED_KEY)
            }
            if (failure == null || !active()) return@launch
            if (loading) {
                val message = loadError(failure, append)
                publish(current().copy(
                    loading = false, error = message.takeUnless { append },
                    paging = paging.copy(isLoadingMore = false, error = message.takeIf { append }),
                ))
            }
            onFailure(request, failure, retry?.let { pending -> { if (active()) submit(scope, pending) } })
        }
        if (request == NotificationInboxCommand.Append) pendingAppend = job
    }

    // A confirmed change and a device synchronization error can arrive together.
    private class Outcome(
        val update: ((NotificationInboxSnapshot) -> NotificationInboxSnapshot)? = null,
        val failure: Throwable? = null,
    )

    private suspend fun execute(
        viewer: Long,
        command: NotificationInboxCommand,
        previous: NotificationInboxSnapshot,
        offset: Int,
    ): Outcome = when (command) {
        NotificationInboxCommand.Refresh, NotificationInboxCommand.Append -> {
            val rows = if (command == NotificationInboxCommand.Append) previous.rows else emptyList()
            val next = coordinator.load(viewer, offset, rows, previous.unread).inboxSnapshot(offset, rows.size)
            Outcome({ next })
        }
        is NotificationInboxCommand.Read -> {
            val read = previous.read(command.id)
            if (read == previous) Outcome() else {
                val failure = coordinator.markRead(viewer, command.id, read.rows, read.unread)
                Outcome({ it.read(command.id) }, failure)
            }
        }
        NotificationInboxCommand.ReadAll -> {
            val read = previous.readAll()
            if (read == previous) Outcome() else {
                val failure = coordinator.markAllRead(viewer, read.rows)
                Outcome(NotificationInboxSnapshot::readAll, failure)
            }
        }
        is NotificationInboxCommand.Delete -> {
            val result = coordinator.deleteSelected(viewer, command.ids, previous.rows, previous.unread)
            if (result.deletedIds.isEmpty()) Outcome(failure = result.failure)
            else Outcome({ it.deleted(result.deletedIds) }, result.failure)
        }
    }
}
