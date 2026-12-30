package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.Request

class AllohaDownloadPacerTest {
    private val source = ResolvedVideoStream(
        "https://cdn.test/main.m3u8", "application/x-mpegURL", emptyMap(), provider = PlaybackProvider.Alloha,
    )
    private val part = source.downloadRequest("https://cdn.test/segment.m4s")

    @Test
    fun parallelTasksShareOneIntervalWithoutDelayingUnrelatedRequestsOrSlowReads() = runBlocking {
        var clock = 0L
        val starts = mutableListOf<Long>()
        val pacer = AllohaDownloadPacer({ clock }) { millis ->
            yield()
            clock += millis * 1_000_000L
        }
        val jobs = List(4) { index ->
            async {
                pacer.beforeRequest(source.downloadRequest("https://cdn.test/$index.m4s"))
                starts += clock
            }
        }
        jobs.forEach { it.await() }
        assertEquals(listOf(0L, 1_250_000_000L, 2_500_000_000L, 3_750_000_000L), starts)
        pacer.beforeRequest(source.copy(provider = PlaybackProvider.Kodik).downloadRequest(part.url.toString()))
        pacer.beforeRequest(Request.Builder().url(part.url).build())
        assertEquals(3_750_000_000L, clock)
        clock += 1_500_000_000L
        pacer.beforeRequest(part)
        assertEquals(5_250_000_000L, clock)
        clock += 1_249_999_999L
        pacer.beforeRequest(part)
        assertEquals(6_500_999_999L, clock)
    }

    @Test
    fun cancellationsDoNotReserveSlotsOrBlockOtherProviders() = runBlocking {
        var clock = 0L
        val sleeping = CompletableDeferred<Unit>()
        val pacer = AllohaDownloadPacer({ clock }) {
            sleeping.complete(Unit)
            awaitCancellation()
        }
        pacer.beforeRequest(part)
        val interrupted = launch { pacer.beforeRequest(part) }
        sleeping.await()
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) { pacer.beforeRequest(part) }
        pacer.beforeRequest(source.copy(provider = PlaybackProvider.Cvh).downloadRequest(source.url))
        waiting.cancelAndJoin()
        interrupted.cancelAndJoin()
        clock = 1_250_000_000L
        pacer.beforeRequest(part)
    }
}
