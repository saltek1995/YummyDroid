package me.yummydroid.app

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.CommittedMutationRefreshException
import me.yummydroid.app.data.MarkIntent
import me.yummydroid.app.data.TitleMarkActions
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark

class ClientTitleMarkControllerTest {
    private var viewer: Long? = 1L
    private var online = true
    private val updates = mutableListOf<ClientTitleMarkUpdate<Long>>()
    private val deferred = mutableListOf<MarkIntent>()
    private val initial = UserAnimeMark(UserAnimeListMark.Planned)

    private fun controller(
        read: suspend (Long) -> UserAnimeMark? = { initial },
        queueOffline: Boolean = false,
        write: suspend (Long, MarkIntent) -> UserAnimeMark,
    ) = ClientTitleMarkController(
        actions = TitleMarkActions(read, write),
        currentOwner = { viewer },
        errorMessage = { "Failed" },
        online = { online },
        defer = { _, _, intent, _ -> queueOffline && deferred.add(intent) },
        publish = { updates += it },
    )

    @Test
    fun readyWithoutAMarkAcceptsASelectionAndIndexRemovalsRespectConcurrentWrites() = runBlocking {
        val writes = mutableListOf<MarkIntent>()
        val marks = controller(read = { null }) { _, intent ->
            writes += intent
            intent.applyTo(UserAnimeMark())
        }
        marks.load(8)
        marks.select(8, MarkIntent.ListMark(UserAnimeListMark.Planned))
        marks.reconcileIndex(1, emptyMap(), setOf(8))
        marks.reconcileIndex(2, emptyMap(), emptySet())
        assertEquals(initial, updates.last().projected.readyDataOrNull())
        marks.reconcileIndex(1, emptyMap(), emptySet())
        assertEquals(UserAnimeMark(), updates.last().projected.readyDataOrNull())
        assertEquals(false, updates.last().updatesCards)
        marks.select(8, MarkIntent.ListMark(null))
        assertEquals(listOf<MarkIntent>(MarkIntent.ListMark(UserAnimeListMark.Planned)), writes)
    }

    @Test
    fun automaticStatusCannotOverrideAnUnconfirmedManualListChoice() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<MarkIntent>()
        val marks = controller { _, intent ->
            writes += intent
            release.await()
            intent.applyTo(initial)
        }
        marks.load(8)
        val manual = MarkIntent.ListMark(null)
        val selection = launch(start = CoroutineStart.UNDISPATCHED) { marks.select(8, manual) }
        val automatic = launch(start = CoroutineStart.UNDISPATCHED) {
            marks.automatic(8, MarkIntent.ListMark(UserAnimeListMark.Watched))
        }
        release.complete(Unit)
        selection.join()
        automatic.join()
        assertEquals(listOf<MarkIntent>(manual), writes)
        assertNull(updates.last().projected.readyDataOrNull()?.list)
    }

    @Test
    fun failedAutomaticEditsNeverDeferOrOfferManualRetry() = runBlocking {
        val failure = IOException()
        val marks = controller(queueOffline = true) { _, _ -> throw failure }
        marks.load(8)
        marks.automatic(8, MarkIntent.ListMark(UserAnimeListMark.Watched))
        val update = updates.last()
        assertTrue(update.automatic)
        assertEquals(ClientTitleMarkPhase.Settled, update.phase)
        assertEquals(failure, update.failure)
        assertNull(update.retry)
        assertTrue(deferred.isEmpty())
        assertEquals(initial, update.projected.readyDataOrNull())
    }

    @Test
    fun cancellingAWriteRestoresBothTheTitleAndTheList() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val marks = controller { _, _ -> release.await(); UserAnimeMark() }
        marks.load(8)
        val writing = launch(start = CoroutineStart.UNDISPATCHED) { marks.toggleFavorite(8) }
        assertEquals(true, updates.last().projected.readyDataOrNull()?.isFavorite)
        writing.cancel()
        writing.join()
        assertEquals(initial, updates.last().projected.readyDataOrNull())
        assertEquals(ClientTitleMarkPhase.Settled, updates.last().phase)
        assertEquals(true, updates.last().updatesCards)
    }

    @Test
    fun explicitChoiceRequiresAValueAndTogglesUseTheProjectionAcrossAnAmbiguousFailure() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<MarkIntent>()
        val marks = controller(queueOffline = true) { _, intent ->
            writes += intent
            if (writes.size == 1) {
                release.await()
                throw IOException()
            }
            intent.applyTo(initial)
        }
        marks.select(8, MarkIntent.Favorite(true))
        marks.load(8)
        marks.select(8, MarkIntent.ListMark(initial.list))
        assertTrue(writes.isEmpty())
        val first = launch(start = CoroutineStart.UNDISPATCHED) { marks.toggleFavorite(8) }
        assertEquals(initial.copy(isFavorite = true), updates.last().projected.readyDataOrNull())
        assertEquals(initial, updates.last().confirmed.readyDataOrNull())
        val second = launch(start = CoroutineStart.UNDISPATCHED) { marks.toggleFavorite(8) }
        assertEquals(initial, updates.last().projected.readyDataOrNull())
        assertTrue(marks.hasPendingMutation(8))
        release.complete(Unit)
        marks.awaitPendingMutations()
        assertFalse(marks.hasPendingMutation(8))
        assertEquals(listOf<MarkIntent>(MarkIntent.Favorite(true), MarkIntent.Favorite(false)), writes)
        assertTrue(deferred.isEmpty())
        assertTrue(updates.all { it.failure == null })
        first.join()
        second.join()
    }

    @Test
    fun committedEditWithFailedRefreshPreservesTheOtherFieldAndCannotBeRetriedOrDeferred() = runBlocking {
        var calls = 0
        val marks = controller(queueOffline = true) { _, _ ->
            calls++
            throw CommittedMutationRefreshException(IOException())
        }
        marks.load(8)
        marks.select(8, MarkIntent.Favorite(true))
        marks.select(8, MarkIntent.Favorite(true))
        assertEquals(1, calls)
        val saved = updates.last()
        assertEquals(ClientTitleMarkPhase.Committed, saved.phase)
        assertEquals(initial.copy(isFavorite = true), saved.confirmed.readyDataOrNull())
        assertIs<CommittedMutationRefreshException>(saved.failure)
        assertNull(saved.retry)
        assertTrue(deferred.isEmpty())
    }

    @Test
    fun lateReadCannotReplaceAnExternalConfirmationAndOldRetryCannotCrossLogins() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<MarkIntent>()
        val marks = controller(read = { withContext(NonCancellable) { release.await() }; UserAnimeMark() }) { _, intent ->
            writes += intent
            throw IOException()
        }
        val reading = launch(start = CoroutineStart.UNDISPATCHED) { marks.load(8) }
        marks.acceptExternalMark(1, 8, initial)
        release.complete(Unit)
        reading.join()
        assertEquals(initial, updates.last().confirmed.readyDataOrNull())
        marks.select(8, MarkIntent.ListMark(null))
        val retry = assertNotNull(updates.last().retry)
        assertEquals(initial, updates.last().projected.readyDataOrNull())
        marks.acceptExternalMark(1, 8, UserAnimeMark())
        retry()
        marks.clear()
        marks.acceptExternalMark(1, 8, initial)
        retry()
        assertEquals(listOf<MarkIntent>(MarkIntent.ListMark(null), MarkIntent.ListMark(null)), writes)
        assertEquals(initial, updates.last().confirmed.readyDataOrNull())
    }

    @Test
    fun viewerChangeDropsLateFailureAndAnOfflineOrGuestRequestCannotReachTheSite() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var writes = 0
        val marks = controller(read = { error("Unexpected read") }, queueOffline = true) { _, _ ->
            writes++
            release.await()
            throw IOException()
        }
        val saving = launch(start = CoroutineStart.UNDISPATCHED) { marks.toggleFavorite(8) }
        viewer = 2L
        release.complete(Unit)
        saving.join()
        assertTrue(deferred.isEmpty())
        assertEquals(listOf(ClientTitleMarkPhase.Pending), updates.map { it.phase })
        online = false
        assertFalse(marks.load(8))
        marks.toggleFavorite(8)
        online = true
        viewer = null
        assertFalse(marks.load(8))
        marks.toggleFavorite(8)
        assertEquals(1, writes)
    }
}
