package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.ProfileNotificationDeletion
import me.yummydroid.app.data.ProfileNotificationPage
import me.yummydroid.app.data.ProfileNotificationUpdate
import me.yummydroid.app.data.SiteNotification

class ClientNotificationInboxTest {
    @Test
    fun queuedCommandsUseEachConfirmationAndReadTheAdjustedCursorAtExecution() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val steps = mutableListOf<String>()
        val counts = mutableListOf<Int>()
        var state = NotificationInboxSnapshot(
            listOf(notification(3), notification(2), notification(1)), 12,
            PagingUiState(nextOffset = PROFILE_NOTIFICATION_FETCH_LIMIT),
        )
        val controller = NotificationInboxController(
            coordinator = ProfileNotificationCoordinator(
                fetchNotifications = { _, offset, _ ->
                    steps += "load:$offset"
                    ProfileNotificationPage(listOf(notification(4)))
                },
                markNotificationRead = { _, id ->
                    steps += "read:$id"
                    release.await()
                },
                markAllNotificationsRead = { steps += "all" },
                deleteNotifications = { _, ids ->
                    steps += "delete:$ids"
                    ProfileNotificationDeletion(ids)
                },
            ),
            activeViewer = { 42L }, current = { state }, publish = { state = it },
            loadError = { _, _ -> error("Unexpected load failure") }, onUnread = counts::add,
        )
        coroutineScope {
            controller.submit(this, NotificationInboxCommand.Read(3))
            controller.submit(this, NotificationInboxCommand.Read(3))
            controller.submit(this, NotificationInboxCommand.Delete(setOf(2)))
            controller.submit(this, NotificationInboxCommand.Append)
            controller.submit(this, NotificationInboxCommand.Append)
            controller.submit(this, NotificationInboxCommand.ReadAll)
            yield()
            assertEquals(listOf("read:3"), steps)
            assertTrue(state.rows.none { it.viewed })
            release.complete(Unit)
        }
        assertEquals(listOf("read:3", "delete:[2]", "load:79", "all"), steps)
        assertEquals(listOf(11, 10, 10, 0), counts)
        assertEquals(listOf(4L, 3L, 1L), state.rows.map { it.id })
        assertTrue(state.rows.all { it.viewed })
    }

    @Test
    fun partialDeleteRetriesOnlyUnconfirmedRowsAndExpiresOnSameViewerRelogin() = runBlocking {
        val selected = mutableListOf<Set<Long>>()
        val remaining = mutableListOf<Set<Long>>()
        var retry: (() -> Unit)? = null
        var state = NotificationInboxSnapshot((1L..3L).map { notification(it) }, 5)
        val controller = NotificationInboxController(
            coordinator = ProfileNotificationCoordinator(
                fetchNotifications = { _, _, _ -> error("Unexpected refresh") },
                markNotificationRead = { _, _ -> error("Unexpected mark") },
                markAllNotificationsRead = { error("Unexpected mark") },
                deleteNotifications = { _, ids ->
                    selected += ids
                    ProfileNotificationDeletion(setOf(1L, 3L), IllegalStateException("captcha"))
                },
            ),
            activeViewer = { 42L }, current = { state }, publish = { state = it },
            loadError = { _, _ -> error("Unexpected load failure") },
            onFailure = { _, _, again -> retry = again },
        )
        controller.submit(this, NotificationInboxCommand.Delete(setOf(1, 2, 99)) { remaining += it })
        yield()
        checkNotNull(retry).invoke()
        yield()
        controller.cancel()
        checkNotNull(retry).invoke()
        yield()
        assertEquals(listOf(setOf(1L, 2L), setOf(2L)), selected)
        assertEquals(listOf(setOf(2L), setOf(2L)), remaining)
        assertEquals(listOf(2L, 3L), state.rows.map { it.id })
        assertEquals(4, state.unread)
    }

    @Test
    fun cancelledRefreshRestoresTheCursorWithoutRevertingAnUnreadUpdate() = runBlocking {
        val original = NotificationInboxSnapshot(listOf(notification(1)), 4, PagingUiState(nextOffset = 80))
        var state = original
        val controller = NotificationInboxController(
            coordinator = coordinator(fetchNotifications = {
                assertTrue(state.loading)
                state = state.copy(unread = 3)
                throw CancellationException("screen closed")
            }),
            activeViewer = { 42L }, current = { state }, publish = { state = it },
            loadError = { _, _ -> error("Cancellation is not a load error") },
        )
        coroutineScope { controller.submit(this, NotificationInboxCommand.Refresh) }
        assertEquals(original.copy(unread = 3), state)
    }

    @Test
    fun failedRefreshAndAppendKeepRowsAndExposeDifferentRetryActions() = runBlocking {
        val original = NotificationInboxSnapshot(listOf(notification(1)), 93, PagingUiState(nextOffset = 80))
        var state = original
        val controller = NotificationInboxController(
            coordinator = coordinator(fetchNotifications = { error("offline") }),
            activeViewer = { 42L }, current = { state }, publish = { state = it },
            loadError = { _, append -> if (append) "append" else "refresh" },
        )
        controller.submit(this, NotificationInboxCommand.Refresh)
        yield()
        assertEquals(original.copy(error = "refresh"), state)
        controller.submit(this, NotificationInboxCommand.Append)
        yield()
        assertEquals(original.copy(paging = original.paging.copy(error = "append")), state)
    }

    @Test
    fun independentNotificationOwnersCannotPublishRefreshDuringMutation() = runBlocking {
        val releaseMutation = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val first = coordinator(markNotificationRead = {
            events += "mutation"
            releaseMutation.await()
        })
        val second = coordinator(fetchNotifications = {
            events += "refresh"
            emptyList()
        })
        val mutation = launch(start = CoroutineStart.UNDISPATCHED) { first.markRead(42, 7, emptyList()) }
        val refresh = launch(start = CoroutineStart.UNDISPATCHED) { second.load(42) }
        assertEquals(listOf("mutation"), events)
        releaseMutation.complete(Unit)
        mutation.join()
        refresh.join()
        assertEquals(listOf("mutation", "refresh"), events)
    }

    @Test
    fun loadUsesCanonicalLimitSortsNewestFirstAndSynchronizesRuntime() = runBlocking {
        val events = mutableListOf<String>()
        val runtime = RecordingRuntime(events)
        val coordinator = coordinator(
            runtime = runtime,
            fetchNotifications = { limit ->
                events += "fetch:$limit"
                listOf(notification(1, dateSeconds = 10), notification(2, dateSeconds = 30))
            },
        )

        val result = coordinator.load(profileId = 42)

        assertEquals(listOf(2L, 1L), result.notifications.map(SiteNotification::id))
        assertEquals(listOf("fetch:80", "runtime"), events)
        assertEquals(42, runtime.calls.single().profileId)
        assertEquals(listOf(2L, 1L), runtime.calls.single().notifications.map(SiteNotification::id))
        assertEquals(ProfileNotificationUpdate.Complete, runtime.calls.single().update)
    }

    @Test
    fun snapshotCompletenessFollowsRawPageLengthRatherThanMappedOrMergedCount() = runBlocking {
        val runtime = RecordingRuntime()
        val coordinator = ProfileNotificationCoordinator(
            runtime = runtime,
            fetchNotifications = { _, offset, limit ->
                if (offset == 0) ProfileNotificationPage(listOf(notification(81)), received = limit)
                else ProfileNotificationPage(listOf(notification(1)))
            },
            markNotificationRead = { _, _ -> },
            markAllNotificationsRead = {},
            deleteNotifications = { _, ids -> ProfileNotificationDeletion(ids) },
        )
        val first = coordinator.load(42)
        coordinator.load(42, first.received, first.notifications)
        assertEquals(
            listOf(ProfileNotificationUpdate.Partial, ProfileNotificationUpdate.Complete),
            runtime.calls.map { it.update },
        )
    }

    @Test
    fun markReadSynchronizesSnapshotAfterBackendMutation() = runBlocking {
        val events = mutableListOf<String>()
        val runtime = RecordingRuntime(events)
        val coordinator = coordinator(
            runtime = runtime,
            markNotificationRead = { id -> events += "mark:$id" },
        )
        val notifications = listOf(notification(7, viewed = true), notification(8))

        coordinator.markRead(profileId = 42, notificationId = 7, notifications = notifications)

        assertEquals(listOf("mark:7", "runtime"), events)
        assertEquals(ProfileNotificationUpdate.MarkRead(7), runtime.calls.single().update)
        assertEquals(notifications, runtime.calls.single().notifications)
    }

    @Test
    fun markAllReadPublishesTheConfirmedUpdate() = runBlocking {
        val events = mutableListOf<String>()
        val runtime = RecordingRuntime(events)
        val coordinator = coordinator(
            runtime = runtime,
            markAllNotificationsRead = { events += "mark-all" },
        )
        val notifications = listOf(notification(7, viewed = true), notification(8, viewed = true))

        coordinator.markAllRead(profileId = 42, notifications = notifications)

        assertEquals(listOf("mark-all", "runtime"), events)
        assertEquals(ProfileNotificationUpdate.MarkAllRead, runtime.calls.single().update)
    }

    @Test
    fun deleteSynchronizesRemainingSnapshotAfterBackendMutation() = runBlocking {
        val events = mutableListOf<String>()
        val runtime = RecordingRuntime(events)
        val coordinator = coordinator(
            runtime = runtime,
            deleteNotification = { id -> events += "delete:$id" },
        )
        val remaining = listOf(notification(8))

        coordinator.delete(profileId = 42, notificationId = 7, notifications = remaining)

        assertEquals(listOf("delete:7", "runtime"), events)
        assertEquals(ProfileNotificationUpdate.Delete(setOf(7L)), runtime.calls.single().update)
        assertEquals(remaining, runtime.calls.single().notifications)
    }

    @Test
    fun cancellationFromBackendMutationPropagates() = runBlocking {
        val runtime = RecordingRuntime()
        val coordinator = coordinator(
            runtime = runtime,
            markNotificationRead = { throw CancellationException("cancelled") },
        )

        assertFailsWith<CancellationException> {
            coordinator.markRead(
                profileId = 42,
                notificationId = 7,
                notifications = listOf(notification(7, viewed = true)),
            )
        }

        assertEquals(0, runtime.calls.size)
    }

    @Test
    fun failedMutationLeavesPersistedUnreadStateUntouched() = runBlocking {
        val runtime = RecordingRuntime()
        val coordinator = coordinator(
            runtime = runtime,
            deleteNotification = { error("offline") },
        )

        assertFailsWith<IllegalStateException> {
            coordinator.delete(42, 7, emptyList())
        }

        assertTrue(runtime.calls.isEmpty())
    }

    @Test
    fun serverTotalSurvivesPartialPageAndOnlyAcceptedDeletesMoveTheCursor() = runBlocking {
        val inbox = ProfileNotificationCoordinator(
            fetchNotifications = { _, _, limit ->
                ProfileNotificationPage(listOf(notification(1), notification(1), notification(2)), limit, unread = 95)
            },
            markNotificationRead = { _, _ -> error("unexpected read") },
            markAllNotificationsRead = { error("unexpected read") },
            deleteNotifications = { _, ids ->
                assertEquals(setOf(1L, 2L), ids)
                ProfileNotificationDeletion(setOf(1L))
            },
        )
        val state = inbox.load(42).inboxSnapshot(0, 0)
        assertEquals(95, state.unread)
        assertEquals(listOf(2L, 1L), state.rows.map { it.id })
        val result = inbox.deleteSelected(42, setOf(1L, 2L, 99L), state.rows, state.unread)
        val after = state.deleted(result.deletedIds)
        assertEquals(94, after.unread)
        assertEquals(PROFILE_NOTIFICATION_FETCH_LIMIT - 1, after.paging.nextOffset)
        assertEquals(listOf(2L), after.rows.map { it.id })
        assertSame(after, after.deleted(result.deletedIds))
        assertEquals(93, after.read(2).unread)
        assertEquals(0, after.readAll().unread)
    }

    private fun coordinator(
        runtime: ProfileNotificationRuntime = RecordingRuntime(),
        fetchNotifications: suspend (Int) -> List<SiteNotification> = { emptyList() },
        markNotificationRead: suspend (Long) -> Unit = {},
        markAllNotificationsRead: suspend () -> Unit = {},
        deleteNotification: suspend (Long) -> Unit = {},
    ): ProfileNotificationCoordinator {
        return ProfileNotificationCoordinator(
            runtime = runtime,
            fetchNotifications = { _, _, limit -> ProfileNotificationPage(fetchNotifications(limit)) },
            markNotificationRead = { _, id -> markNotificationRead(id) },
            markAllNotificationsRead = { markAllNotificationsRead() },
            deleteNotifications = { _, ids ->
                ids.forEach { deleteNotification(it) }
                ProfileNotificationDeletion(ids)
            },
        )
    }

    private fun notification(
        id: Long,
        dateSeconds: Long = id,
        viewed: Boolean = false,
    ): SiteNotification {
        return SiteNotification(
            id = id,
            title = "Title $id",
            text = "",
            clickUrl = "",
            type = "",
            subType = "",
            objectId = 0,
            dateSeconds = dateSeconds,
            viewed = viewed,
        )
    }

    private class RecordingRuntime(
        private val events: MutableList<String>? = null,
    ) : ProfileNotificationRuntime {
        val calls = mutableListOf<RuntimeCall>()

        override suspend fun synchronize(
            profileId: Long,
            notifications: List<SiteNotification>,
            update: ProfileNotificationUpdate,
            unread: Int?,
        ) {
            events?.add("runtime")
            calls += RuntimeCall(profileId, notifications, update)
        }
    }

    private data class RuntimeCall(
        val profileId: Long,
        val notifications: List<SiteNotification>,
        val update: ProfileNotificationUpdate,
    )
}
