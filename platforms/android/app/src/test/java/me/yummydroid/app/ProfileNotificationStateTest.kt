package me.yummydroid.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.ProfileNotificationDeletion
import me.yummydroid.app.data.ProfileNotificationPage
import me.yummydroid.app.data.ProfileNotificationUpdate
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.UserProfile

class ProfileNotificationStateTest {
    @Test
    fun unreadNotificationsNeverDropBelowZero() {
        val auth = AuthUiState(profile = userProfile(unreadNotifications = 2))

        assertEquals(0, auth.withUnreadNotifications(-4).profile?.unreadNotifications)
    }

    @Test
    fun partialPageEditsKeepTheAccountTotalAndFailedRefreshKeepsTheNextPage() = runBlocking {
        var requests = 0
        val fixture = RuntimeFixture(this, uiState(unreadNotifications = 103), fetchPage = { _, _, limit ->
            if (++requests == 2) error("offline")
            ProfileNotificationPage(listOf(notification(5, false), notification(4, false)), limit)
        })
        fixture.runtime.refresh()
        yield()
        assertEquals(103, fixture.state.auth.profile?.unreadNotifications)
        fixture.runtime.markRead(notification(5, false))
        yield()
        assertEquals(102, fixture.state.auth.profile?.unreadNotifications)
        val rows = fixture.state.profileNotifications
        fixture.runtime.refresh()
        yield()
        assertEquals(rows, fixture.state.profileNotifications)
        assertTrue(fixture.state.profileNotificationPaging.retryRefresh)
        assertEquals(PROFILE_NOTIFICATION_FETCH_LIMIT, fixture.state.profileNotificationPaging.nextOffset)
        fixture.runtime.delete(notification(4, false))
        yield()
        assertEquals(101, fixture.state.auth.profile?.unreadNotifications)
        assertEquals(PROFILE_NOTIFICATION_FETCH_LIMIT - 1, fixture.state.profileNotificationPaging.nextOffset)
    }

    @Test
    fun completePageWithoutServerCountDerivesExactUnreadCount() = runBlocking {
        val notifications = listOf(notification(1, false), notification(2, true))
        val fixture = RuntimeFixture(this, uiState(unreadNotifications = 8), fetch = { notifications })
        fixture.runtime.refresh()
        yield()
        assertEquals(notifications.sortedByDescending { it.dateSeconds }, fixture.state.profileNotifications.readyDataOrNull())
        assertEquals(1, fixture.state.auth.profile?.unreadNotifications)
    }

    @Test
    fun markingOneNotificationReadUpdatesOnlyThatItemAndExactCount() {
        val state = uiState(
            notifications = listOf(
                notification(id = 1, viewed = false),
                notification(id = 2, viewed = false),
            ),
            unreadNotifications = 9,
        )

        val updated = state.withProfileNotificationRead(notificationId = 2)
        val notifications = assertIs<LoadState.Ready<List<SiteNotification>>>(updated.profileNotifications).data

        assertEquals(listOf(false, true), notifications.map(SiteNotification::viewed))
        assertEquals(8, updated.auth.profile?.unreadNotifications)
    }

    @Test
    fun markingAllNotificationsReadPreservesItemsAndClearsCount() {
        val state = uiState(
            notifications = listOf(notification(id = 1, viewed = false), notification(id = 2, viewed = true)),
            unreadNotifications = 4,
        )

        val updated = state.withAllProfileNotificationsRead()
        val notifications = assertIs<LoadState.Ready<List<SiteNotification>>>(updated.profileNotifications).data

        assertEquals(listOf(1L, 2L), notifications.map(SiteNotification::id))
        assertEquals(listOf(true, true), notifications.map(SiteNotification::viewed))
        assertEquals(0, updated.auth.profile?.unreadNotifications)
    }

    @Test
    fun deletingOneNotificationKeepsUnreadOutsideThePage() {
        val removed = notification(id = 1, viewed = false)
        val state = uiState(
            notifications = listOf(removed, notification(id = 2, viewed = false), notification(id = 3, viewed = true)),
            unreadNotifications = 9,
        )

        val updated = state.withoutProfileNotification(removed)
        val notifications = assertIs<LoadState.Ready<List<SiteNotification>>>(updated.profileNotifications).data

        assertEquals(listOf(2L, 3L), notifications.map(SiteNotification::id))
        assertEquals(8, updated.auth.profile?.unreadNotifications)
    }

    @Test
    fun retryingDeleteDoesNotDecrementUnreadCountTwice() {
        val state = uiState(
            notifications = listOf(notification(id = 2, viewed = false)),
            unreadNotifications = 1,
        )

        val updated = state.withoutProfileNotification(notification(id = 1, viewed = false))

        assertEquals(1, updated.auth.profile?.unreadNotifications)
    }

    @Test
    fun failedReadLeavesNotificationsAndOtherProfileChangesIntact() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val original = uiState(listOf(notification(1, false), notification(2, false)), 2)
        val fixture = RuntimeFixture(this, original, mark = { release.await(); error("offline") })

        fixture.runtime.markRead(notification(1, false))
        yield()
        assertEquals(2, fixture.state.auth.profile?.unreadNotifications)
        fixture.state = fixture.state.copy(
            auth = fixture.state.auth.copy(profile = fixture.state.auth.profile!!.copy(nickname = "updated")),
        )
        release.complete(Unit)
        yield()

        assertEquals(original.profileNotifications, fixture.state.profileNotifications)
        assertEquals(2, fixture.state.auth.profile?.unreadNotifications)
        assertEquals("updated", fixture.state.auth.profile?.nickname)
        assertEquals(listOf("offline"), fixture.errors)
        assertTrue(fixture.persisted.isEmpty())
    }

    @Test
    fun queuedDeleteAfterFailedReadPersistsOnlyConfirmedChanges() = runBlocking {
        val releaseRead = CompletableDeferred<Unit>()
        val deleted = CompletableDeferred<Unit>()
        val fixture = RuntimeFixture(
            this,
            uiState(listOf(notification(1, false), notification(2, false)), 2),
            mark = { releaseRead.await(); error("offline") },
            delete = { deleted.complete(Unit) },
        )

        fixture.runtime.markRead(notification(1, false))
        yield()
        fixture.runtime.delete(notification(2, false))
        releaseRead.complete(Unit)
        deleted.await()
        yield()

        assertEquals(listOf(notification(1, false)), fixture.state.profileNotifications.readyDataOrNull())
        assertEquals(1, fixture.state.auth.profile?.unreadNotifications)
        assertEquals(listOf(listOf(notification(1, false))), fixture.persisted)
        assertEquals(listOf("offline"), fixture.errors)
    }

    @Test
    fun refreshWaitsForMutationAndPublishesTheResultBeforeQueuedEdits() = runBlocking {
        val releaseDelete = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        val fetched = CompletableDeferred<Unit>()
        val marked = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val fixture = RuntimeFixture(
            this,
            uiState(listOf(notification(1, false), notification(2, false)), 2),
            delete = { events += "delete"; releaseDelete.await() },
            fetch = {
                events += "fetch"
                fetched.complete(Unit)
                releaseFetch.await()
                listOf(notification(1, false), notification(3, false))
            },
            mark = { events += "mark"; marked.complete(Unit) },
        )

        fixture.runtime.delete(notification(2, false))
        yield()
        fixture.runtime.refresh()
        yield()
        assertEquals(listOf("delete"), events)
        releaseDelete.complete(Unit)
        fetched.await()
        fixture.runtime.markRead(notification(1, false))
        releaseFetch.complete(Unit)
        marked.await()
        yield()

        assertEquals(listOf("delete", "fetch", "mark"), events)
        assertEquals(
            listOf(notification(3, false), notification(1, true)),
            fixture.state.profileNotifications.readyDataOrNull(),
        )
        assertEquals(1, fixture.state.auth.profile?.unreadNotifications)
    }

    @Test
    fun cancellingAccountOperationsDoesNotRestoreSignedOutProfile() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val fixture = RuntimeFixture(
            this,
            uiState(listOf(notification(1, false)), 1),
            mark = { release.await() },
        )

        fixture.runtime.markRead(notification(1, false))
        yield()
        fixture.runtime.cancel()
        val guest = fixture.state.copy(auth = AuthUiState(), profileNotifications = LoadState.Ready(emptyList()))
        fixture.state = guest
        release.complete(Unit)
        yield()

        assertEquals(guest, fixture.state)
        assertTrue(fixture.errors.isEmpty())
        assertTrue(fixture.persisted.isEmpty())
    }

    @Test
    fun captchaRefreshPublishesTerminalErrorWithoutAdditionalRequests() = runBlocking {
        var requests = 0
        var capturedRetry: (suspend () -> Unit)? = null
        val fixture = RuntimeFixture(
            this,
            uiState(unreadNotifications = 0),
            fetch = {
                requests += 1
                throw CaptchaRequiredException("captcha")
            },
            captchaRetry = { _, retry ->
                capturedRetry = retry
                true
            },
        )

        fixture.runtime.refresh()
        yield()
        fixture.runtime.cancel()
        yield()

        assertIs<LoadState.Error>(fixture.state.profileNotifications)
        assertTrue(capturedRetry != null)
        assertEquals(1, requests)
    }

    @Test
    fun appendCountsRawRowsDeduplicatesAndAdjustsOffsetAfterConfirmedDeletes() = runBlocking {
        val requested = mutableListOf<Int>()
        val fixture = RuntimeFixture(
            this, uiState(unreadNotifications = 0),
            fetchPage = { profileId, offset, limit ->
                assertEquals(10L, profileId)
                assertEquals(80, limit)
                requested += offset
                when (offset) {
                    0 -> ProfileNotificationPage((81L..160L).map { notification(it, false) })
                    79 -> ProfileNotificationPage((2L..81L).map { notification(it, false) })
                    159 -> ProfileNotificationPage(listOf(notification(1, true)))
                    else -> error("Unexpected offset")
                }
            },
        )
        fixture.runtime.refresh()
        yield()
        fixture.runtime.deleteSelected(10, setOf(90)) { assertTrue(it.isEmpty()) }
        yield()
        fixture.runtime.loadMore()
        fixture.runtime.loadMore()
        yield()
        assertEquals(159, fixture.state.profileNotificationPaging.nextOffset)
        fixture.runtime.loadMore()
        yield()
        fixture.runtime.loadMore()
        yield()
        assertEquals(listOf(0, 79, 159), requested)
        val loaded = fixture.state.profileNotifications.readyDataOrNull().orEmpty()
        assertEquals((160L downTo 1L).filterNot { it == 90L }, loaded.map { it.id })
        assertEquals(158, fixture.state.auth.profile?.unreadNotifications)
        assertEquals(loaded, fixture.persisted.last())
        assertTrue(!fixture.state.profileNotificationPaging.canLoadMore)
    }

    @Test
    fun failedAppendPreservesRowsAndRetriesAtTheSameOffsetThenStopsOnDuplicatePage() = runBlocking {
        val first = (1L..80L).map { notification(it, false) }
        val offsets = mutableListOf<Int>()
        val fixture = RuntimeFixture(this, uiState(unreadNotifications = 0), fetchPage = { _, offset, _ ->
            offsets += offset
            if (offsets.size == 2) error("test failure")
            ProfileNotificationPage(first)
        })
        fixture.runtime.refresh()
        yield()
        fixture.runtime.loadMore()
        yield()
        assertEquals(first.reversed(), fixture.state.profileNotifications.readyDataOrNull())
        assertEquals("test failure", fixture.state.profileNotificationPaging.error)
        fixture.runtime.loadMore()
        yield()
        assertEquals(listOf(0, 80, 80), offsets)
        assertEquals(null, fixture.state.profileNotificationPaging.error)
        assertTrue(!fixture.state.profileNotificationPaging.canLoadMore)
    }

    @Test
    fun cancellationDuringAppendPublishesNoLateSnapshot() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val fixture = RuntimeFixture(this, uiState(unreadNotifications = 0), fetchPage = { _, offset, _ ->
            if (offset != 0) release.await()
            ProfileNotificationPage((1L..80L).map { notification(it + offset, false) })
        })
        fixture.runtime.refresh()
        yield()
        fixture.runtime.loadMore()
        yield()
        fixture.runtime.cancel()
        val guest = fixture.state.copy(auth = AuthUiState(), profileNotifications = LoadState.Ready(emptyList()))
        fixture.state = guest
        release.complete(Unit)
        yield()
        assertEquals(guest, fixture.state)
        assertEquals(1, fixture.persisted.size)
    }

    @Test
    fun rejectedSingleDeleteRestoresUiAndKeepsDeviceNotifications() = runBlocking {
        val initial = uiState(listOf(notification(1, false)), 1)
        val fixture = RuntimeFixture(this, initial, deleteSelected = { _, _ -> ProfileNotificationDeletion(emptySet()) })
        fixture.runtime.delete(notification(1, false))
        yield()
        assertEquals(initial, fixture.state)
        assertTrue(fixture.persisted.isEmpty())
        assertEquals(listOf(NOTIFICATION_DELETE_FAILED_KEY), fixture.errors)
    }

    @Test
    fun batchDeletesOnlyLoadedIdsAndPublishesOneSnapshotOfConfirmedChanges() = runBlocking {
        val initial = listOf(notification(1, false), notification(2, false), notification(3, true), notification(4, false))
        val fixture = RuntimeFixture(this, uiState(initial, 3), deleteSelected = { profile, ids ->
            assertEquals(10L, profile)
            assertEquals(setOf(1L, 2L, 3L), ids)
            ProfileNotificationDeletion(setOf(1L, 3L))
        })
        var retry: Set<Long>? = null
        fixture.runtime.deleteSelected(10, setOf(3, 2, 1, 909, -1)) { retry = it }
        yield()
        val remaining = listOf(initial[1], initial[3])
        assertEquals(setOf(2L), retry)
        assertEquals(remaining, fixture.persisted.single())
        assertEquals(listOf(1L, 3L), fixture.cancelledIds.single())
        assertEquals(ProfileNotificationUpdate.Delete(setOf(1L, 3L)), fixture.updates.single())
        assertEquals(remaining, fixture.state.profileNotifications.readyDataOrNull())
        assertEquals(2, fixture.state.auth.profile?.unreadNotifications)
    }

    @Test
    fun captchaRetryNeverResubmitsDeletedRowsOrRunsUnderAnotherProfile() = runBlocking {
        val requests = mutableListOf<Set<Long>>()
        var retry: (suspend () -> Unit)? = null
        val fixture = RuntimeFixture(
            this, uiState(listOf(notification(1, false), notification(2, false)), 2),
            deleteSelected = { _, ids ->
                requests += ids
                ProfileNotificationDeletion(setOf(1L).intersect(ids), CaptchaRequiredException("captcha"))
            },
            captchaRetry = { _, action -> retry = action; true },
        )
        fixture.runtime.deleteSelected(10, setOf(1L, 2L)) { assertEquals(setOf(2L), it) }
        yield()
        checkNotNull(retry).invoke()
        yield()
        fixture.state = fixture.state.copy(auth = AuthUiState(profile = userProfile(0).copy(id = 55)))
        checkNotNull(retry).invoke()
        yield()
        assertEquals(listOf(setOf(1L, 2L), setOf(2L)), requests)
        assertEquals(1, fixture.persisted.size)
    }

    @Test
    fun cancellingBatchOnSignOutLeavesNewStateUntouched() = runBlocking {
        val request = CompletableDeferred<Unit>()
        val fixture = RuntimeFixture(
            this, uiState(listOf(notification(1, false)), 1),
            deleteSelected = { _, ids -> request.await(); ProfileNotificationDeletion(ids) },
        )
        fixture.runtime.deleteSelected(10, setOf(1L)) { error("Stale callback") }
        yield()
        fixture.runtime.cancel()
        val guest = fixture.state.copy(auth = AuthUiState(), profileNotifications = LoadState.Ready(emptyList()))
        fixture.state = guest
        request.complete(Unit)
        yield()
        assertEquals(guest, fixture.state)
        assertTrue(fixture.persisted.isEmpty())
    }

    private class RuntimeFixture(
        scope: CoroutineScope,
        initialState: YummyDroidUiState,
        mark: suspend (Long) -> Unit = {},
        delete: suspend (Long) -> Unit = {},
        deleteSelected: suspend (Long, Set<Long>) -> ProfileNotificationDeletion = { _, ids ->
            ids.forEach { delete(it) }
            ProfileNotificationDeletion(ids)
        },
        fetch: suspend (Int) -> List<SiteNotification> = { emptyList() },
        fetchPage: suspend (Long, Int, Int) -> ProfileNotificationPage = { _, _, limit ->
            ProfileNotificationPage(fetch(limit))
        },
        captchaRetry: (Throwable, suspend () -> Unit) -> Boolean = { _, _ -> false },
    ) {
        var state = initialState
        val errors = mutableListOf<String>()
        val persisted = mutableListOf<List<SiteNotification>>()
        val cancelledIds = mutableListOf<List<Long>>()
        val updates = mutableListOf<ProfileNotificationUpdate>()
        val runtime = ProfileNotificationStateRuntime(
            scope = scope,
            coordinator = ProfileNotificationCoordinator(
                runtime = object : ProfileNotificationRuntime {
                    override suspend fun synchronize(
                        profileId: Long,
                        notifications: List<SiteNotification>,
                        update: ProfileNotificationUpdate,
                        unread: Int?,
                    ) {
                        persisted += notifications
                        updates += update
                        cancelledIds += update.cancelledNotificationIds(notifications)
                    }
                },
                fetchNotifications = fetchPage,
                markNotificationRead = { _, id -> mark(id) },
                markAllNotificationsRead = {},
                deleteNotifications = deleteSelected,
            ),
            currentState = { state },
            updateState = { state = it(state) },
            requestCaptchaRetry = captchaRetry,
            showErrorNotice = errors::add,
        )
    }

    private fun uiState(
        notifications: List<SiteNotification> = emptyList(),
        unreadNotifications: Int,
    ): YummyDroidUiState {
        return YummyDroidUiState(
            auth = AuthUiState(profile = userProfile(unreadNotifications)),
            profileNotifications = LoadState.Ready(notifications),
        )
    }

    private fun userProfile(unreadNotifications: Int): UserProfile {
        return UserProfile(
            id = 10,
            nickname = "test",
            avatarUrl = "",
            about = "",
            roles = emptyList(),
            unreadNotifications = unreadNotifications,
        )
    }

    private fun notification(id: Long, viewed: Boolean): SiteNotification {
        return SiteNotification(
            id = id,
            title = "Title",
            text = "",
            clickUrl = "",
            type = "",
            subType = "",
            objectId = 0,
            dateSeconds = id,
            viewed = viewed,
        )
    }
}
