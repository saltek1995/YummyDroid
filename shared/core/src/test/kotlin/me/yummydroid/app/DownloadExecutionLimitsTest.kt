package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.cancelAndJoin
import me.yummydroid.app.data.DownloadSourceCoolingDown
import me.yummydroid.app.data.DownloadSourceCooldowns
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.AppSettings

class DownloadExecutionLimitsTest {
    @Test
    fun sourceWaitResumesTheSameAttemptAndBackoffAdvancesOnlyWhenAWriterCanStart() = runBlocking {
        val limits = DownloadExecutionLimits(AppSettings(downloadParallelism = 1))
        var now = 0L
        val events = mutableListOf<DownloadExecutionStatus>()
        var calls = 0
        val outcome = limits.execute(
            output = "episode",
            shouldStop = { false },
            onStatus = { events += it },
            nowMs = { now },
            wait = { ms ->
                withTimeout(1_000) { limits.withPermit("episode") { now += ms } }
            },
        ) { attempt ->
            assertEquals(DownloadExecutionStatus.Running(attempt), events.last())
            when (++calls) {
                1 -> throw DownloadSourceCoolingDown(61_000L)
                2 -> throw me.yummydroid.app.data.downloadHttpFailure(503)
                else -> Result.success("saved")
            }
        }
        assertEquals("saved", outcome?.result?.getOrThrow())
        assertEquals(2, outcome?.number)
        assertEquals(
            listOf(
                DownloadExecutionStatus.Running(1),
                DownloadExecutionStatus.WaitingForSource(1, 2),
                DownloadExecutionStatus.WaitingForSource(1, 1),
                DownloadExecutionStatus.Running(1),
                DownloadExecutionStatus.Retrying(1, 503),
                DownloadExecutionStatus.Running(2),
            ),
            events,
        )
    }

    @Test
    fun statusUpdatesKeepPartialProgressAndDoNotTurnSourceWaitIntoNetworkPause() {
        val task = DownloadTaskUi(
            1, 2, 3, "Title", "Episode", progress = 0.25f, downloadedBytes = 25L, totalBytes = 100L,
            state = DownloadTaskState.Running, bytesPerSecond = 19L, waitingForUnmetered = true,
        )
        for (status in listOf(
            DownloadExecutionStatus.WaitingForSource(2, 3),
            DownloadExecutionStatus.Retrying(2, null),
        )) {
            val waiting = task.applyUpdate(status.taskUpdate("waiting"))
            assertEquals(DownloadTaskState.Queued, waiting.state)
            assertTrue(waiting.isActive)
            assertFalse(waiting.waitingForUnmetered)
            assertEquals(0L, waiting.bytesPerSecond)
            assertEquals(2, waiting.attemptCount)
            assertEquals("waiting", waiting.message)
            assertEquals(25L, waiting.downloadedBytes)
            assertEquals(100L, waiting.totalBytes)
            assertEquals(0.25f, waiting.progress)
            val running = waiting.applyUpdate(DownloadExecutionStatus.Running(3).taskUpdate("running"))
            assertEquals(DownloadTaskState.Running, running.state)
            assertEquals("running", running.message)
            assertEquals(3, running.attemptCount)
        }
    }

    @Test
    fun sourceCooldownReleasesTheWriterSlotAndAutomaticallyRetriesAtItsDeadline() = runBlocking {
        val limits = DownloadExecutionLimits(AppSettings(downloadParallelism = 1))
        val waiting = CompletableDeferred<Unit>()
        val releaseWait = CompletableDeferred<Unit>()
        var now = 0L
        var attempts = 0
        val blocked = async {
            limits.execute(
                shouldStop = { false },
                onStatus = { status ->
                    if (status is DownloadExecutionStatus.WaitingForSource) {
                        assertEquals(5L, status.remainingMinutes)
                        waiting.complete(Unit)
                    }
                },
                nowMs = { now },
                wait = { releaseWait.await() },
            ) {
                attempts += 1
                if (attempts == 1) Result.failure(DownloadSourceCoolingDown(300_000L)) else Result.success("resumed")
            }
        }
        waiting.await()
        assertEquals("other source", withTimeout(1_000) { limits.withPermit { "other source" } })
        assertEquals(1, attempts)
        now = 300_000L
        releaseWait.complete(Unit)
        assertEquals("resumed", blocked.await()?.result?.getOrThrow())
        assertEquals(2, attempts)
    }

    @Test
    fun manualPauseAndCancellationStopSourceWaitingWithoutAnotherRequest() = runBlocking {
        val limits = DownloadExecutionLimits(AppSettings(downloadParallelism = 1))
        var stop = false
        var attempts = 0
        val paused = limits.execute<String>(
            shouldStop = { stop.also { stop = false } }, nowMs = { 0L }, wait = { stop = true },
        ) {
            attempts += 1
            check(attempts == 1) { "A pause observed during waiting must end this execution" }
            Result.failure(DownloadSourceCoolingDown(300_000L))
        }
        assertNull(paused)
        assertEquals(1, attempts)
        val waiting = CompletableDeferred<Unit>()
        val cancelled = launch {
            limits.execute<String>(
                shouldStop = { false }, nowMs = { 0L },
                wait = { waiting.complete(Unit); awaitCancellation() },
            ) { Result.failure(DownloadSourceCoolingDown(300_000L)) }
        }
        waiting.await()
        cancelled.cancelAndJoin()
        assertEquals("available", limits.withPermit { "available" })
    }

    @Test
    fun storedWaitDoesNotConsumeAnAttemptButRealRefusalsAreBoundedAndVisible() = runBlocking {
        val statuses = mutableListOf<DownloadExecutionStatus.WaitingForSource>()
        val starts = mutableListOf<Pair<Int, Long>>()
        var now = 0L
        val result = DownloadExecutionLimits().execute<String>(
            shouldStop = { false },
            nowMs = { now }, wait = { now += it },
            onStatus = { if (it is DownloadExecutionStatus.WaitingForSource) statuses += it },
        ) { attempt ->
            starts += attempt to now
            check(starts.size <= DOWNLOAD_TASK_MAX_ATTEMPTS + 1)
            val code = when (starts.size) {
                1 -> null
                2 -> 429
                else -> 403
            }
            throw DownloadSourceCoolingDown(now + 2_000L, code)
        }
        assertEquals(listOf(1 to 0L) + (1..DOWNLOAD_TASK_MAX_ATTEMPTS).map { it to it * 2_000L }, starts)
        assertEquals(listOf(null, 429, 403, 403, 403), statuses.map { it.httpStatus })
        assertEquals(DOWNLOAD_TASK_MAX_ATTEMPTS, result?.number)
        assertEquals(403, result?.result?.exceptionOrNull()?.downloadHttpStatus())
    }

    @Test
    fun allohaCanRecoverAfterThirtyMinutesWithoutOccupyingTheOnlyWriter() = runBlocking {
        var clock = 1_000L
        val limits = DownloadExecutionLimits(AppSettings(downloadParallelism = 1))
        val source = VideoVariant(
            id = 4L, animeId = 1L, player = "Alloha", dubbing = "Studio", episode = "1",
            url = "https://player.test/1", index = 1, durationSeconds = null, views = 0,
        )
        val saved = mutableMapOf<String, Long>()
        val cooldown = DownloadSourceCooldowns({ saved[it] ?: 0L }, { key, value -> saved[key] = value }, { clock })
        val starts = mutableListOf<Long>()
        val minutes = mutableListOf<Long>()
        val result = limits.execute(
            output = "episode", shouldStop = { false }, nowMs = { clock },
            onStatus = { if (it is DownloadExecutionStatus.WaitingForSource) minutes += it.remainingMinutes },
            wait = {
                if (clock == 1_000L) withTimeout(1_000) {
                    assertEquals("free", limits.withPermit("other") { "free" })
                }
                clock += it
            },
        ) { attempt ->
            starts += clock
            if (attempt == 1) throw cooldown.restrict(source, 403)
            assertTrue(cooldown.isAvailable(source))
            Result.success("complete")
        }
        assertEquals("complete", result?.result?.getOrThrow())
        assertEquals(listOf(1_000L, 1_801_000L), starts)
        assertEquals((30L downTo 1L).toList(), minutes)
    }

    @Test
    fun liveParallelismGrowsImmediatelyAndShrinksWithoutInterruptingActiveFiles() = runBlocking {
        val settings = AppSettings(downloadParallelism = 1)
        val limits = DownloadExecutionLimits(settings)
        val started = List(3) { CompletableDeferred<Unit>() }
        val finished = List(3) { CompletableDeferred<Unit>() }
        val jobs = (0..2).map { index ->
            launch { limits.withPermit { started[index].complete(Unit); finished[index].await() } }
        }
        started[0].await()
        yield()
        assertFalse(started[1].isCompleted)

        limits.update(settings.copy(downloadParallelism = 2, downloadSpeedLimitMegabytesPerSecond = 3))
        started[1].await()
        assertEquals(2, limits.parallelism)
        assertEquals(3L * 1024L * 1024L, limits.speedBytesPerSecond)
        limits.update(settings.copy(downloadParallelism = 1))
        assertEquals(1, limits.parallelism)
        finished[0].complete(Unit)
        jobs[0].join()
        yield()
        assertTrue(jobs[1].isActive)
        assertFalse(started[2].isCompleted)

        finished[1].complete(Unit)
        started[2].await()
        finished[2].complete(Unit)
        jobs.forEach { it.join() }
    }

    @Test
    fun cancellingAnActiveOrWaitingDownloadCannotLeakALimitSlot() = runBlocking {
        val limits = DownloadExecutionLimits(AppSettings(downloadParallelism = 1))
        val started = CompletableDeferred<Unit>()
        val active = launch { limits.withPermit { started.complete(Unit); awaitCancellation() } }
        started.await()
        val waiting = launch { limits.withPermit { error("Cancelled waiter must not start") } }
        yield()
        waiting.cancel()
        waiting.join()
        active.cancel()
        active.join()

        assertEquals("downloaded", limits.withPermit { "downloaded" })
    }

    @Test
    fun transientFailuresBackOffWithoutBlockingOtherWritersAndRespectTheAttemptLimit() = runBlocking {
        val limits = DownloadExecutionLimits()
        val delays = mutableListOf<Long>()
        val calls = mutableListOf<Int>()
        val retries = mutableListOf<Int>()
        val exhausted = limits.execute<Unit>(
            output = "one",
            shouldStop = { false },
            onStatus = { if (it is DownloadExecutionStatus.Retrying) retries += it.attempt },
            wait = { ms ->
                delays += ms
                withTimeout(1_000) { limits.withPermit("two") { } }
            },
        ) { attempt ->
            calls += attempt
            throw me.yummydroid.app.data.downloadHttpFailure(503)
        }
        assertEquals(listOf(1, 2, 3, 4, 5), calls)
        assertEquals(listOf(1, 2, 3, 4), retries)
        assertEquals(listOf(1500L, 3000L, 4500L, 6000L), delays)
        assertTrue(exhausted!!.result.isFailure)
        val rejected = limits.execute<Unit>(shouldStop = { false }, wait = { error("permanent failure") }) {
            throw me.yummydroid.app.data.downloadHttpFailure(404)
        }
        assertEquals(1, rejected?.number)
    }

    @Test
    fun manualPauseDuringBackoffPreventsAnotherAttemptAndCancellationEscapes() = runBlocking {
        val limits = DownloadExecutionLimits()
        var stop = false
        var calls = 0
        val events = mutableListOf<DownloadExecutionStatus>()
        val paused = limits.execute<Unit>(shouldStop = { stop }, onStatus = { events += it }, wait = { stop = true }) {
            calls++
            Result.failure(java.net.SocketTimeoutException())
        }
        assertNull(paused)
        assertEquals(1, calls)
        assertEquals(listOf(DownloadExecutionStatus.Running(1), DownloadExecutionStatus.Retrying(1, null)), events)
        kotlin.test.assertFailsWith<kotlinx.coroutines.CancellationException> {
            limits.execute<Unit>(shouldStop = { false }, wait = { error("cancelled") }) {
                throw kotlinx.coroutines.CancellationException()
            }
        }
        withTimeout(1_000) { limits.withPermit { } }
    }
}
