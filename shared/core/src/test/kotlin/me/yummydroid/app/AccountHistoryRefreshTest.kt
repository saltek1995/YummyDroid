package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.PlaybackProgress

class AccountHistoryRefreshTest {
    private val session = GuestHistorySession()
    private val guest = PlaybackProgress(
        animeId = 1, videoId = 11, groupKey = "voice", episode = "1",
        positionMs = 30_000, durationMs = 600_000, updatedAtMs = 80_000,
    )
    private val other = guest.copy(animeId = 2, videoId = 22, updatedAtMs = 90_000)
    private val events = mutableListOf<String>()
    private var active = true
    private var published: List<PlaybackProgress>? = null
    private var offer: LocalWatchHistoryMergePrompt? = null

    private suspend fun load(
        request: GuestHistorySession.Refresh = session.refresh(),
        fetch: suspend () -> List<PlaybackProgress>? = { emptyList() },
        account: (List<PlaybackProgress>) -> List<PlaybackProgress> = { it },
        save: (PlaybackProgress) -> Boolean = { error("Unexpected upload") },
        persist: () -> Boolean = { true },
    ) = refreshAccountHistory(
        profileId = 5,
        refresh = request,
        active = { active },
        fetch = {
            events += "fetch"
            fetch()
        },
        resolvePending = { rows, _ ->
            events += "account"
            ReconciledHistory(account(rows))
        },
        readGuest = {
            events += "guest"
            listOf(guest, other)
        },
        saveGuest = { row, current ->
            events += "save"
            current() && save(row)
        },
        commit = { _, current ->
            events += "commit"
            current() && persist()
        },
        publish = { rows, prompt, _ ->
            events += "publish"
            published = rows
            offer = prompt
            true
        },
    )

    @Test
    fun incompleteFetchLeavesTheSnapshotAloneAndEmptySuccessClearsIt() = runBlocking {
        published = listOf(other)
        assertFalse(load(fetch = { null }))
        assertEquals(listOf("fetch"), events)
        assertEquals(listOf(other), published)
        assertTrue(load())
        assertEquals(emptyList(), published)
    }

    @Test
    fun rejectedOrObsoleteCommitCannotPublishAnUnstoredSnapshot() = runBlocking {
        published = listOf(other)
        assertFalse(load(fetch = { listOf(guest) }, persist = { false }))
        assertFalse(load(fetch = { listOf(guest) }, persist = { active = false; true }))
        assertTrue("publish" !in events)
        assertEquals(listOf(other), published)
    }

    @Test
    fun consentUsesAnotherCompleteFetchAndNewAccountProgressWins() = runBlocking {
        session.commit(null, 5, ViewerActivation.Interactive)
        assertTrue(load())
        assertEquals(listOf("fetch", "account", "guest", "commit", "publish"), events)
        val approval = assertNotNull(session.answer(assertNotNull(offer), accept = true, canSend = true))
        val updated = guest.copy(positionMs = 90_000, updatedAtMs = 100_000)
        events.clear()
        assertTrue(load(approval, account = { listOf(updated) }, save = {
            assertEquals(other, it)
            true
        }))
        assertEquals(listOf("fetch", "account", "guest", "save", "commit", "publish"), events)
        assertEquals(listOf(updated, other), published)
        assertNull(offer)
    }

    @Test
    fun revisionChangeDuringFetchOrAccountReconciliationStopsTheRefresh() = runBlocking {
        session.commit(null, 5, ViewerActivation.Interactive)
        assertFalse(load(fetch = {
            active = false
            listOf(guest)
        }))
        assertEquals(listOf("fetch"), events)
        active = true
        events.clear()
        assertFalse(load(account = {
            active = false
            it
        }))
        assertEquals(listOf("fetch", "account"), events)
        assertNull(published)
    }

    @Test
    fun replacingCredentialsMidUploadStopsRemainingWritesAndPublication() = runBlocking {
        session.commit(null, 5, ViewerActivation.Interactive)
        assertTrue(load())
        val approval = assertNotNull(session.answer(assertNotNull(offer), accept = true, canSend = true))
        events.clear()
        assertFalse(load(approval, save = {
            session.commit(5, 5, ViewerActivation.Interactive)
            true
        }))
        assertEquals(listOf("fetch", "account", "guest", "save"), events)
    }

    @Test
    fun cancelledFetchReturningRowsStillCannotPublish() = runBlocking {
        val request = launch {
            load(fetch = {
                currentCoroutineContext().cancel()
                listOf(guest)
            })
            error("Cancellation must propagate")
        }
        request.join()
        assertTrue(request.isCancelled)
        assertEquals(listOf("fetch"), events)
        assertNull(published)
    }
}
