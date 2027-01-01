package me.yummydroid.app

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.OfflineAccountAction.Rating
import me.yummydroid.app.data.OfflineAccountActionQueue
import me.yummydroid.app.data.TitleRatingActions
import me.yummydroid.app.data.UserAnimeMark

class ClientRatingDeliveryTest {
    @Test
    fun unreadableCacheClearsPreviousViewerAndFailedSaveKeepsConfirmedVote() = runBlocking {
        val ratings = AnimeRatingCoordinator(
            readRatings = { if (it == 1L) mapOf(10L to 3) else throw IOException("read") },
            saveRatings = { _, _ -> throw IOException("save") },
            ratings = TitleRatingActions { _, _ -> AnimeRatingSummary() },
            fetchUserRating = { 8 },
            ioDispatcher = Dispatchers.Unconfined,
        )
        ratings.restore(1)
        ratings.restore(2)
        assertEquals(AnimeCardRatingsSnapshot(2, emptyMap()), ratings.cardRatings.value)

        val confirmed = ratings.submit(ratings.stage(11, 9))
        assertEquals(8, confirmed.userRating)
        assertEquals(AnimeCardRatingsSnapshot(2, mapOf(11L to 8)), ratings.cardRatings.value)
    }

    @Test
    fun queuedDeletionPersistsWithoutLeakingPendingVotesOrOtherViewersChanges() = runBlocking {
        val saved = mutableListOf<AnimeCardRatingsSnapshot>()
        val ratings = AnimeRatingCoordinator(
            readRatings = { mapOf(10L to 3, 11L to 4) },
            saveRatings = { user, values -> saved += AnimeCardRatingsSnapshot(user, values) },
            ratings = TitleRatingActions { _, _ -> error("Unexpected write") },
            fetchUserRating = { error("Unexpected refresh") },
            ioDispatcher = Dispatchers.Unconfined,
        )
        ratings.restore(1)
        ratings.stage(10, 9)
        ratings.acceptQueuedRating(2, 11, 5)
        ratings.acceptQueuedRating(1, 10, 6)
        ratings.acceptQueuedRating(1, 11, null)

        assertEquals(AnimeCardRatingsSnapshot(1, mapOf(10L to 3, 11L to null)), saved.single())
        assertEquals(AnimeCardRatingsSnapshot(1, mapOf(10L to 9, 11L to null)), ratings.cardRatings.value)
    }

    @Test
    fun cancellingFirstVoteRemovesOptimisticEntryWithoutReportingRejection() = runBlocking {
        val ratings = AnimeRatingCoordinator(
            ratings = TitleRatingActions { _, _ -> throw CancellationException("route closed") },
            fetchUserRating = { error("Unexpected refresh") },
            ioDispatcher = Dispatchers.Unconfined,
        )
        ratings.restore(1)
        val vote = ratings.stage(10, 7)
        assertFailsWith<CancellationException> {
            ratings.deliver(vote, { true }, { error("Unexpected success") }, { _, _ -> error("Unexpected rejection") })
        }
        assertFalse(ratings.hasPendingMutation(10))
        assertTrue(ratings.cardRatings.value.ratings.isEmpty())
    }

    @Test
    fun brokenOfflineIndexReleasesCardsAndReconnectFillsMissingMarks() = runBlocking {
        var viewer = CardMarksViewer(1, 0, offline = true)
        var visible = CardMarksSnapshot()
        val failure = IOException("read")
        val errors = mutableListOf<Throwable>()
        val favorite = UserAnimeMark(isFavorite = true)
        var requests = 0
        val cards = ClientCardMarks(
            viewer = { viewer },
            onSnapshot = { visible = it },
            fetchMarks = { requests++; mapOf(11L to favorite) },
            readCachedMarks = { throw failure },
            onLoadFailure = { errors += it },
        )
        cards.observe(flowOf(viewer))
        assertEquals(failure, errors.single())
        assertEquals(0, requests)
        assertTrue(visible.ready)
        assertFalse(visible.complete)

        cards.recordMark(1, 10, LoadState.Ready(favorite))
        viewer = viewer.copy(offline = false)
        cards.synchronize()
        assertEquals(1, requests)
        assertTrue(visible.complete)
        assertEquals(mapOf(10L to favorite, 11L to favorite), visible.marks)
    }

    @Test
    fun failedReplayKeepsTheVoteRetryableUntilItIsAcknowledged() = runBlocking {
        val vote = Rating(10, 8)
        queue.saved = vote
        queue.beforeReplay = { throw IOException("queue unavailable") }
        val runtime = runtime()
        val observer = launch { runtime.observe() }
        try {
            val failed = withTimeout(3_000) { state.first { it.failed } }
            assertTrue(failed.canRetry)
            assertEquals(vote, failed.pending.single())
            assertTrue(applied.isEmpty())

            queue.beforeReplay = {}
            runtime.retry()
            withTimeout(3_000) { state.first { !it.syncing && it.pending.isEmpty() } }
            assertEquals(vote, applied.single())
            assertFalse(state.value.blocksLibraryImport)
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun failedLocalSaveNotifiesOnlyTheSessionThatRequestedIt() = runBlocking {
        session.value = AccountEditSession(1, 0, online = false)
        val runtime = runtime()
        val release = CompletableDeferred<Unit>()
        queue.beforeSave = { release.await(); throw IOException("disk full") }
        fun vote() = runtime.deferIfNeeded(10, UserAnimeMark()) { id, _ -> Rating(id, 8) }
        assertTrue(vote())
        session.value = AccountEditSession(1, 1, online = false)
        release.complete(Unit)
        runtime.awaitWrites()
        assertEquals(0, saveFailures)

        assertTrue(vote())
        runtime.awaitWrites()
        assertEquals(1, saveFailures)
        assertTrue(state.value.pending.isEmpty())
    }

    @Test
    fun cancelledLocalSaveDoesNotReportAnErrorOrBlockTheNextOfflineEdit() = runBlocking {
        session.value = AccountEditSession(1, 0, online = false)
        val runtime = runtime()
        queue.beforeSave = { throw CancellationException("cancelled save") }
        assertTrue(runtime.deferIfNeeded(10, UserAnimeMark()) { id, _ -> Rating(id, 8) })
        runtime.awaitWrites()
        assertEquals(0, saveFailures)
        assertTrue(state.value.pending.isEmpty())

        queue.beforeSave = {}
        assertTrue(runtime.deferIfNeeded(10, UserAnimeMark()) { id, _ -> Rating(id, 5) })
        runtime.awaitWrites()
        assertEquals(Rating(10, 5), state.value.pending.single())
    }

    private val session = MutableStateFlow(AccountEditSession(1, 0, online = true))
    private val state = MutableStateFlow(AccountEditState(loading = false))
    private val applied = mutableListOf<OfflineAccountAction>()
    private var saveFailures = 0
    private val queue = object : OfflineAccountActionQueue {
        var saved: OfflineAccountAction? = null
        var beforeSave: suspend () -> Unit = {}
        var beforeReplay: () -> Unit = {}

        override suspend fun pending(profileId: Long) = listOfNotNull(saved)

        override suspend fun enqueue(profileId: Long, action: OfflineAccountAction): Int {
            beforeSave()
            saved = action
            return 1
        }

        override suspend fun flush(
            profileId: Long,
            onApplied: suspend (OfflineAccountAction, UserAnimeMark?) -> Unit,
        ): Int {
            beforeReplay()
            val vote = saved ?: return 0
            saved = null
            onApplied(vote, null)
            return 0
        }
    }

    private fun CoroutineScope.runtime() = ClientAccountEditRuntime(
        scope = this,
        sessions = session,
        currentSession = { session.value },
        edits = { state.value },
        update = { state.value = it(state.value) },
        storage = queue,
        connected = { true },
        applied = { _, action, _ -> applied += action },
        saveFailed = { saveFailures++ },
        uiDispatcher = Dispatchers.Unconfined,
    )
}
