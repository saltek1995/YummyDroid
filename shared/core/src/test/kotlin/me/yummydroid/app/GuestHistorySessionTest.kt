package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.PlaybackProgress

class GuestHistorySessionTest {
    private val guest = PlaybackProgress(
        animeId = 1, videoId = 17, groupKey = "voice", episode = "1",
        positionMs = 30_000, durationMs = 600_000, updatedAtMs = 80_000,
    )

    @Test
    fun onlyInteractiveGuestSignInReadsGuestProgress() = runBlocking {
        val session = GuestHistorySession()
        var reads = 0
        suspend fun load(previous: Long?, origin: ViewerActivation) {
            session.commit(previous, 1L, origin)
            session.refresh().reconcile(emptyList(), { true }, {
                reads++
                emptyList()
            }, { error("No consent") })
        }
        load(null, ViewerActivation.Cached)
        load(null, ViewerActivation.Restored)
        load(2L, ViewerActivation.Interactive)
        load(1L, ViewerActivation.Interactive)
        assertEquals(0, reads)
        load(null, ViewerActivation.Interactive)
        assertEquals(1, reads)
    }

    private suspend fun GuestHistorySession.offer(): LocalWatchHistoryMergePrompt {
        commit(null, 1, ViewerActivation.Interactive)
        val fetch = refresh()
        fetch.reconcile(emptyList(), { true }, { listOf(guest) }, { error("Waiting for confirmation") })
        return assertNotNull(fetch.prompt)
    }

    @Test
    fun rejectedGuestWriteIsNotMergedAndDoesNotGrantAnotherAttempt() = runBlocking {
        val session = GuestHistorySession()
        val accepted = assertNotNull(session.answer(session.offer(), accept = true, canSend = true))
        val account = listOf(guest.copy(animeId = 2L, videoId = 21L))
        var sent = 0
        repeat(2) {
            assertEquals(account, accepted.reconcile(account, { true }, { listOf(guest) }, { sent++; false }))
        }
        assertEquals(1, sent)
        assertNull(session.refresh().prompt)
    }

    @Test
    fun lowerGuestPositionOnAnotherVoiceDoesNotTriggerAnOffer() = runBlocking {
        val session = GuestHistorySession()
        session.commit(null, 1, ViewerActivation.Interactive)
        val fetch = session.refresh()
        val account = listOf(guest.copy(positionMs = 60_000, updatedAtMs = 10_000))
        val local = guest.copy(videoId = 19L)
        val entries = fetch.reconcile(account, { true }, { listOf(local) }, { error("No consent") })
        assertEquals(account, entries)
        assertNull(fetch.prompt)
    }

    @Test
    fun replacingCredentialsForTheSameViewerCancelsConsent() = runBlocking {
        val session = GuestHistorySession()
        val offer = session.offer()
        val accepted = assertNotNull(session.answer(offer, accept = true, canSend = true))
        session.commit(1, 1, ViewerActivation.Interactive)
        assertFalse(accepted.isCurrent)
        assertNull(session.answer(offer, accept = true, canSend = true))
        val kept = accepted.reconcile(emptyList(), { true }, { error("Stale read") }, { error("Stale upload") })
        assertEquals(emptyList(), kept)
    }

    @Test
    fun staleDialogCannotApproveAnIdenticalNewOffer() = runBlocking {
        val session = GuestHistorySession()
        val old = session.offer()
        val current = session.offer()
        assertEquals(old, current)
        assertNull(session.answer(old, accept = true, canSend = true))
        val accepted = assertNotNull(session.answer(current, accept = true, canSend = true))
        var sent = 0
        repeat(2) {
            accepted.reconcile(emptyList(), { true }, { listOf(guest) }, {
                sent++
                true
            })
        }
        assertEquals(1, sent)
    }

    @Test
    fun newerAccountProgressDuringConfirmationWinsOverGuestPosition() = runBlocking {
        val session = GuestHistorySession()
        val accepted = assertNotNull(session.answer(session.offer(), accept = true, canSend = true))
        val pending = guest.copy(positionMs = 100_000, updatedAtMs = guest.updatedAtMs + 1_000)
        val rows = accepted.reconcile(listOf(pending), { true }, { listOf(guest) },
            save = { error("New account progress must win") },
        )
        assertEquals(listOf(pending), rows)
    }

    @Test
    fun changingAccountDuringGuestReadPreventsUpload() = runBlocking {
        val session = GuestHistorySession()
        val accepted = assertNotNull(session.answer(session.offer(), accept = true, canSend = true))
        val rows = accepted.reconcile(emptyList(), { true }, {
            session.commit(1, 2, ViewerActivation.Interactive)
            listOf(guest)
        }, { error("Guest data must stay local") })
        assertEquals(emptyList(), rows)
    }
}
