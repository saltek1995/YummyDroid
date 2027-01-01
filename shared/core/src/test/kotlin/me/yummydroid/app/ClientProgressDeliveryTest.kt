package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.SiteHistoryMode

class ClientProgressDeliveryTest {
    private val first = PlaybackProgress(
        12, 100, groupKey = "player|Voice", episode = "1", positionMs = 1_000,
        durationMs = 30_000, updatedAtMs = 1,
    )

    @Test fun onlyTheSameAuthorizedAndOutstandingSampleCanBeDelivered() = runBlocking {
        val local = SiteHistoryMode.Receive.position(7, first, listOf(first.videoId))
        val shared = SiteHistoryMode.Synchronize.position(7, first, listOf(first.videoId))
        for (change in listOf(
            local, shared.copy(sent = true), shared.copy(profileId = 0), shared.copy(profileId = 8),
            shared.copy(progress = first.copy(durationMs = 0)), shared.copy(progress = first.copy(videoId = 0)),
            shared.copy(animeId = 99), shared.copy(targetedVideoIds = shared.videoIds),
            shared.copy(videoIds = listOf(-1L)), shared.copy(progress = null),
        )) {
            assertEquals(PositionDelivery.Skipped, sendPendingPosition(
                change, { it == 7L }, { listOf(change) },
                send = { error("Unauthorized upload") }, markSent = { error("Unauthorized acknowledgement") },
            ))
        }
    }

    @Test fun retryIsTrackedByRefreshAndCannotReplaceANewerSampleOrInterruptAReset() = runBlocking {
        val delivery = ClientProgressDelivery()
        val sent = mutableListOf<String>()
        delivery.record(first.copy(positionMs = 5_000), this) { sent += "newer" }
        delivery.retry(first, this) { error("Stale CAPTCHA replaced newer sample") }
        delivery.retry(first.copy(episode = "2"), this) { sent += "retry" }
        delivery.awaitRecorded()
        assertEquals(listOf("newer", "retry"), sent)

        delivery.retry(first, this) { sent += "standalone" }
        delivery.awaitRecorded()
        assertEquals(listOf("newer", "retry", "standalone"), sent)
        val reset = CompletableDeferred<Unit>()
        delivery.launchLatest(first.animeId, this) { reset.complete(Unit) }
        delivery.retry(first, this) { error("Retry cancelled the reset") }
        withTimeout(5_000) { reset.await() }
    }

    @Test fun coalescesMirrorsAndKeepsOtherVoicesAndEpisodesInOrder() = runBlocking {
        val delivery = ClientProgressDelivery()
        val sent = mutableListOf<Long>()
        val samples = listOf(
            first, first.copy(videoId = 101, episode = "2"),
            first.copy(videoId = 102, groupKey = "other|Voice", positionMs = 2_000),
            first.copy(videoId = 103, groupKey = "other|Dub"),
        )
        for (sample in samples) delivery.record(sample, this) { sent += sample.videoId }
        delivery.awaitRecorded()
        assertEquals(listOf(102L, 101L, 103L), sent)
    }

    @Test fun aWaitingSlotKeepsItsTurnWhenReplacedDuringAnUpload() = runBlocking {
        val delivery = ClientProgressDelivery()
        val second = first.copy(videoId = 101, episode = "2")
        val third = first.copy(videoId = 102, episode = "3")
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        delivery.record(first, this) {
            started.complete(Unit)
            finish.await()
            sent += "first"
        }
        delivery.record(second, this) { error("Superseded sample was sent") }
        withTimeout(5_000) { started.await() }

        delivery.retry(first, this) { sent += "retry" }
        delivery.record(third, this) { sent += "third" }
        delivery.record(second.copy(positionMs = 5_000), this) { sent += "replacement" }
        delivery.retry(second, this) { error("Retry replaced a waiting sample") }
        finish.complete(Unit)
        withTimeout(5_000) { delivery.awaitRecorded() }
        assertEquals(listOf("first", "replacement", "retry", "third"), sent)
    }

    @Test fun slowWriteCompletesBeforeLatestReplacementAndRefresh() = runBlocking {
        val delivery = ClientProgressDelivery()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        delivery.record(first, this) {
            started.complete(Unit)
            finish.await()
            assertTrue(it.isCurrent)
            sent += "first"
        }
        withTimeout(5_000) { started.await() }
        delivery.record(first, this) { error("superseded") }
        delivery.record(first, this) { sent += "last" }
        finish.complete(Unit)
        delivery.awaitRecorded()
        assertEquals(listOf("first", "last"), sent)
    }

    @Test fun aResetInvalidatesItsTitleAndLogoutDiscardsOtherPendingSamples() = runBlocking {
        val delivery = ClientProgressDelivery()
        val started = CompletableDeferred<StateOperationLease>()
        delivery.record(first, this) {
            started.complete(it)
            awaitCancellation()
        }
        val lease = withTimeout(5_000) { started.await() }
        delivery.record(first, this) { error("reset title") }
        delivery.launchLatest(first.animeId, this) { assertTrue(it.isCurrent) }
        assertFalse(lease.isCurrent)
        delivery.record(first.copy(animeId = 16L), this) { error("retired viewer") }
        delivery.cancelAll()
        delivery.awaitRecorded()
    }
}
