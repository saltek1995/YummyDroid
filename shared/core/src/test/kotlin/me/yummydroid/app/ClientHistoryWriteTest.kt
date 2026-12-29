package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.PendingPlaybackChange
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.historyReset
import me.yummydroid.app.data.historyWrite

class ClientHistoryWriteTest {
    private val progress = PlaybackProgress(
        animeId = 8, videoId = 21, groupKey = "voice", episode = "3",
        positionMs = 12_000, durationMs = 80_000, updatedAtMs = 23_000,
    )
    private val reset = historyReset(4, 8, listOf(21), emptyList(), nowMs = 30_000)

    @Test
    fun sendUsesThePersistedUnionAndAcknowledgesOnlyTheOriginalReset() = runBlocking {
        val video = VideoVariant(
            id = 20, animeId = 8, player = "source", dubbing = "voice", episode = "3",
            url = "", index = 3, durationSeconds = null, views = 0,
        )
        val ids = resetVideoIds(
            8, listOf(video, video.copy(animeId = 9, id = 90)),
            listOf(progress, progress.copy(animeId = 9, videoId = 91)), listOf(22, -1, 0, 20),
        )
        assertEquals(listOf(20L, 21L, 22L), ids)
        val pending = listOf(historyWrite(4, progress, listOf(23)))
        val queued = historyReset(4, 8, ids, pending, nowMs = 30_000)
        var sent: PendingPlaybackChange? = null
        assertTrue(sendHistoryReset(queued, { true }, { owner, targets ->
            assertEquals(4L, owner)
            assertEquals(listOf(20L, 21L, 22L, 23L), targets)
            true
        }, { sent = it }))
        assertSame(queued, sent)
    }

    @Test
    fun onlyACompleteMirrorWriteAcknowledgesTheExactJournalRecord() = runBlocking {
        val change = historyWrite(4, progress, listOf(22, 23))
        val sent = mutableListOf<PlaybackProgress>()
        var marked: PendingPlaybackChange? = null
        suspend fun deliver(failAt: Long?) = sendPendingPosition(
            change, { it == 4L }, { listOf(change, reset.copy(sent = true)) },
            send = {
                sent += it
                it.videoId != failAt
            },
            markSent = { marked = it; true },
        )
        assertEquals(PositionDelivery.Failed, deliver(23L))
        assertEquals(listOf(22L, 23L), sent.map { it.videoId })
        assertEquals(null, marked)
        sent.clear()
        assertEquals(PositionDelivery.Sent, deliver(null))
        assertEquals(change.videoIds.map { progress.copy(videoId = it) }, sent)
        assertSame(change, marked)
        assertEquals(PositionDelivery.Skipped, sendPendingPosition(
            change, { true }, { listOf(change) }, send = { true }, markSent = { false },
        ))
    }

    @Test
    fun aResetOrReplacementBetweenMirrorsOrBeforeAcknowledgementStopsDelivery() = runBlocking {
        val change = historyWrite(4, progress, listOf(21, 22))
        val newer = historyWrite(4, progress.copy(updatedAtMs = 24_000, positionMs = 1_000), change.videoIds)
        for (replacement in listOf(
            emptyList(), listOf(newer), listOf(change.copy(videoIds = listOf(21))),
            listOf(change.copy(sent = true)), listOf(change, reset),
            listOf(change, reset.copy(targetedVideoIds = listOf(22))),
        )) {
            for (stopAfter in 1..2) {
                var journal = listOf(change)
                var calls = 0
                val result = sendPendingPosition(
                    change, { true }, { journal },
                    send = {
                        if (++calls == stopAfter) journal = replacement
                        true
                    },
                    markSent = { error("Stale acknowledgement") },
                )
                assertEquals(PositionDelivery.Skipped, result)
                assertEquals(stopAfter, calls)
            }
        }
    }

    @Test
    fun viewerMayChangeWhileReadingTheJournalAndCancellationAfterUploadCannotAcknowledge() = runBlocking {
        val change = historyWrite(4, progress, emptyList())
        var viewer = 4L
        assertEquals(PositionDelivery.Skipped, sendPendingPosition(
            change, { it == viewer }, { viewer = 5L; listOf(change) },
            send = { error("Retired viewer") }, markSent = { error("Retired viewer") },
        ))
        var marked = false
        val upload = launch {
            sendPendingPosition(
                change, { true }, { listOf(change) },
                send = {
                    currentCoroutineContext().cancel()
                    true
                },
                markSent = { marked = true; true },
            )
        }
        upload.join()
        assertTrue(upload.isCancelled)
        assertFalse(marked)
    }

    @Test
    fun staleFailedAndCancelledRequestsCannotConsumeTheReset() = runBlocking {
        var active = true
        var marked = false
        suspend fun send(delete: suspend () -> Boolean) =
            sendHistoryReset(reset, { active }, { _, _ -> delete() }, { marked = true })
        assertFalse(send { false })
        val failure = IllegalStateException("retry")
        assertSame(failure, assertFailsWith<IllegalStateException> { send { throw failure } })
        assertFalse(send { active = false; true })
        assertFalse(send { error("Stale request") })
        active = true
        launch {
            send {
                currentCoroutineContext().cancel()
                true
            }
        }.join()
        assertFalse(marked)
    }

    @Test
    fun incompleteOrUnrelatedChangesDoNotTriggerTitleDeletion() = runBlocking {
        for (change in listOf(
            reset.copy(sent = true), reset.copy(videoIds = listOf(0, -1)),
            reset.copy(profileId = 0), reset.copy(animeId = 0),
            reset.copy(targetedVideoIds = listOf(21)), historyWrite(4, progress, emptyList()),
        )) {
            assertFalse(sendHistoryReset(change, { true }, { _, _ -> error("Unexpected delete") }, { error("Sent") }))
        }
    }
}
