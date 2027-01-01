package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

class ClientScheduleLoaderTest {
    @Test
    fun quietRefreshIsThrottledAtZeroAndFailureDoesNotReplaceTheMountedSchedule() = runBlocking {
        var clock = 0L
        var fetched = 0
        val changes = mutableListOf<ScheduleUpdate>()
        val loader = ClientScheduleLoader(this, { ContentContext() }, { clock }, {
            if (++fetched > 1) error("offline")
            emptyList()
        })
        fun visit(force: Boolean = false) = loader.load(force, changes.isNotEmpty(), { "mapped" }) { changes += it }
        visit()?.join()
        clock = 59_999
        assertNull(visit())
        clock++
        visit()?.join()
        assertEquals(2, fetched)
        assertEquals(listOf(ScheduleUpdate(LoadState.Loading), ScheduleUpdate(LoadState.Ready(emptyList()))), changes)
        visit(force = true)?.join()
        assertEquals(3, fetched)
        assertEquals(listOf(ScheduleUpdate(refreshing = true), ScheduleUpdate(refreshError = "mapped")), changes.takeLast(2))
    }

    @Test
    fun explicitRefreshRetainsMountedRowsAfterCacheClearButNeverForAnotherViewer() = runBlocking {
        var viewer = ContentContext(42, 1)
        val changes = mutableListOf<ScheduleUpdate>()
        val loader = ClientScheduleLoader(this, { viewer }, { 0L }, { error("offline") })
        fun refresh() = loader.load(true, hasReadySchedule = true, { "mapped" }) { changes += it }
        repeat(2) {
            loader.clear()
            requireNotNull(refresh()).join()
            assertEquals(listOf(ScheduleUpdate(refreshing = true), ScheduleUpdate(refreshError = "mapped")), changes)
            changes.clear()
        }
        loader.clear()
        viewer = viewer.copy(sessionRevision = 2)
        requireNotNull(refresh()).join()
        assertEquals(listOf(ScheduleUpdate(LoadState.Loading), ScheduleUpdate(LoadState.Error("mapped"))), changes)
    }

    @Test
    fun replacingAManualRefreshRejectsLateFailureAndPublishesTheNewEmptySchedule() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val changes = mutableListOf<ScheduleUpdate>()
        var calls = 0
        val loader = ClientScheduleLoader(this, { ContentContext() }, { 0L }, {
            if (++calls == 1) {
                withContext(NonCancellable) { release.await() }
                error("stale")
            }
            emptyList()
        })
        fun refresh() = requireNotNull(loader.load(true, true, { "failed" }) { changes += it })
        val previous = refresh()
        yield()
        try {
            refresh().join()
            assertTrue(previous.isCancelled)
        } finally {
            release.complete(Unit)
        }
        previous.join()
        assertEquals(listOf(
            ScheduleUpdate(refreshing = true), ScheduleUpdate(refreshing = true),
            ScheduleUpdate(LoadState.Ready(emptyList())),
        ), changes)
    }

    @Test
    fun previousSessionCannotReplaceTheNextViewerAndOfflineSkipsTheSite() = runBlocking {
        var context = ContentContext(42, 0)
        var requests = 0
        val pending = CompletableDeferred<Unit>()
        val results = mutableListOf<Long>()
        val loader = ClientScheduleLoader(this, { context }, { 0L }, {
            if (++requests == 1) pending.await()
            emptyList()
        })
        fun visit() = loader.load(false, false, { throw it }) {
            if (it.replacement is LoadState.Ready) results += context.sessionRevision
        }
        val old = visit()
        yield()
        assertNull(visit())
        context = context.copy(sessionRevision = 1)
        visit()?.join()
        pending.complete(Unit)
        old?.join()
        context = context.copy(sessionRevision = 2, offline = true)
        visit()?.join()
        assertEquals(2, requests)
        assertEquals(listOf(1L, 2L), results)
    }

    @Test
    fun scheduleLoadPlanRejectsFreshCacheAndCompetingBackgroundLoad() {
        assertNull(
            scheduleLoadPlan(
                force = false,
                hasReadySchedule = true,
                loadActive = false,
                refresh = ScheduleRefresh(cacheInitialized = true, refreshDue = false),
            ),
        )
        assertNull(
            scheduleLoadPlan(
                force = false,
                hasReadySchedule = false,
                loadActive = true,
                refresh = ScheduleRefresh(cacheInitialized = false, refreshDue = true),
            ),
        )
        assertEquals(
            ScheduleLoadPlan.Quiet,
            scheduleLoadPlan(
                force = false,
                hasReadySchedule = true,
                loadActive = false,
                refresh = ScheduleRefresh(cacheInitialized = true, refreshDue = true),
            ),
        )
    }

    @Test
    fun scheduleLoadPlanPrioritizesForcedLoadingThenQuietRefresh() {
        assertEquals(
            ScheduleLoadPlan.Retain,
            scheduleLoadPlan(
                force = true,
                hasReadySchedule = true,
                loadActive = true,
                refresh = ScheduleRefresh(cacheInitialized = true, refreshDue = false),
            ),
        )
        assertEquals(
            ScheduleLoadPlan.Quiet,
            scheduleLoadPlan(
                force = false,
                hasReadySchedule = true,
                loadActive = false,
                refresh = ScheduleRefresh(cacheInitialized = false, refreshDue = false),
            ),
        )
        assertEquals(
            ScheduleLoadPlan.Initial,
            scheduleLoadPlan(
                force = false,
                hasReadySchedule = false,
                loadActive = false,
                refresh = ScheduleRefresh(cacheInitialized = true, refreshDue = false),
            ),
        )
        assertEquals(
            ScheduleLoadPlan.Quiet,
            scheduleLoadPlan(
                force = false,
                hasReadySchedule = true,
                loadActive = false,
                refresh = ScheduleRefresh(cacheInitialized = true, refreshDue = true),
            ),
        )
    }
}
