package me.yummydroid.app

import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.DOWNLOAD_PARALLELISM_RANGE
import me.yummydroid.app.data.DownloadSourceCoolingDown
import me.yummydroid.app.data.DownloadSourcePolicy
import me.yummydroid.app.data.DownloadSpeedLimiter
import me.yummydroid.app.data.DownloadTransferFailure
import me.yummydroid.app.data.PlaybackHttpException
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.TransientDownloadFailure
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.canMaybeProvideDownloadQuality
import me.yummydroid.app.data.downloadCandidatesFor
import me.yummydroid.app.data.downloadSourceKey

const val DOWNLOAD_TASK_MAX_ATTEMPTS = 5
private const val DOWNLOAD_TASK_RETRY_DELAY_MS = 1_500L

// DownloadSourceSelection
fun List<VideoVariant>.downloadRetryCandidatesFor(
    requested: VideoVariant,
    preferredQuality: PreferredQuality,
    policy: DownloadSourcePolicy,
    requestedSourceKey: String = requested.downloadSourceKey,
): List<VideoVariant> = downloadCandidatesFor(requested, policy, requestedSourceKey)
    .filter { it.canMaybeProvideDownloadQuality(preferredQuality, policy) }

data class DownloadAttemptSources(val selected: VideoVariant, val candidates: List<VideoVariant>)

/** A retry can refresh the selected video's signed URL, but cannot change the site video. */
class DownloadRetrySources(
    videos: List<VideoVariant>,
    private val requested: VideoVariant,
    private val preferredQuality: PreferredQuality,
    private val policy: DownloadSourcePolicy,
    refreshOnStart: Boolean = false,
    private val requestedSourceKey: String = requested.downloadSourceKey,
    private val refresh: suspend () -> List<VideoVariant>,
) {
    private var refreshNext = refreshOnStart
    private val initial = videos.downloadRetryCandidatesFor(requested, preferredQuality, policy, requestedSourceKey)

    suspend fun forAttempt(attempt: Int, isStopped: () -> Boolean): DownloadAttemptSources? {
        currentCoroutineContext().ensureActive()
        if (isStopped()) return null
        // A stored deadline can postpone the same attempt for several minutes.
        val reload = refreshNext || attempt > 1
        refreshNext = true
        val candidates = if (reload) {
            val current = refresh()
            currentCoroutineContext().ensureActive()
            if (isStopped()) return null
            current.downloadRetryCandidatesFor(requested, preferredQuality, policy, requestedSourceKey)
        } else initial
        val selected = candidates.singleOrNull() ?: return null
        return DownloadAttemptSources(selected, candidates)
    }
}

data class DownloadAttempt<T>(val number: Int, val result: Result<T>)

/** A stored source wait re-enters the same attempt. An actual refusal counts as an attempt. */
sealed interface DownloadExecutionStatus {
    val attempt: Int

    data class Running(override val attempt: Int) : DownloadExecutionStatus
    data class WaitingForSource(
        override val attempt: Int, val remainingMinutes: Long, val httpStatus: Int? = null,
    ) : DownloadExecutionStatus
    data class Retrying(override val attempt: Int, val httpStatus: Int?) : DownloadExecutionStatus

    fun taskUpdate(message: String = "") = DownloadTaskUpdate(
        state = if (this is Running) DownloadTaskState.Running else DownloadTaskState.Queued,
        attemptCount = attempt,
        bytesPerSecond = 0L,
        waitingForUnmetered = false,
        message = message,
    )
}

fun Throwable.downloadHttpStatus(): Int? = when (this) {
    is DownloadTransferFailure -> statusCode
    is PlaybackHttpException -> statusCode
    else -> null
}

private fun Throwable.isTransientTransferFailure() =
    this is SocketTimeoutException || this is SocketException || this is UnknownHostException ||
        this is EOFException || this is TransientDownloadFailure

/** One instance per queue owner. Capacity changes never interrupt an acquired writer. */
class DownloadExecutionLimits(initialSettings: AppSettings = AppSettings()) {
    private data class Slots(val limit: Int, val active: Int = 0, val outputs: Set<String> = emptySet())
    private val slots = MutableStateFlow(Slots(initialSettings.downloadParallelism.coerceIn(DOWNLOAD_PARALLELISM_RANGE)))
    private val admission = Mutex()
    var parallelism: Int
        get() = slots.value.limit
        set(value) { slots.update { it.copy(limit = value.coerceIn(DOWNLOAD_PARALLELISM_RANGE)) } }

    @Volatile
    var speedBytesPerSecond: Long = initialSettings.downloadSpeedLimitBytesPerSecond
        private set

    val bandwidthLimiter = DownloadSpeedLimiter(bytesPerSecondProvider = { speedBytesPerSecond })

    fun update(settings: AppSettings) {
        speedBytesPerSecond = settings.downloadSpeedLimitBytesPerSecond
        parallelism = settings.downloadParallelism
    }

    suspend fun <T> withPermit(output: String? = null, action: suspend () -> T): T {
        // Only the queue head waits for capacity. A cancelled writer keeps its
        // physical target until its cleanup finishes, even if the limit grows.
        admission.withLock {
            while (true) {
                val free = slots.first { it.active < it.limit && (output == null || output !in it.outputs) }
                val occupied = free.copy(
                    active = free.active + 1,
                    outputs = if (output == null) free.outputs else free.outputs + output,
                )
                if (slots.compareAndSet(free, occupied)) break
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            return action()
        } finally {
            slots.update {
                it.copy(active = it.active - 1, outputs = if (output == null) it.outputs else it.outputs - output)
            }
        }
    }

    private suspend fun awaitSource(
        cooldown: DownloadSourceCoolingDown,
        shouldStop: () -> Boolean,
        onWaiting: (Long) -> Unit,
        nowMs: () -> Long,
        wait: suspend (Long) -> Unit,
    ): Boolean {
        var displayedMinutes = -1L
        while (true) {
            currentCoroutineContext().ensureActive()
            if (shouldStop()) return false
            val remaining = cooldown.retryAtMs - nowMs()
            if (remaining <= 0L) return true
            val minutes = 1L + (remaining - 1L) / 60_000L
            if (minutes != displayedMinutes) {
                onWaiting(minutes)
                displayedMinutes = minutes
            }
            wait(minOf(remaining, 1_000L))
        }
    }

    private suspend fun <T> runAttempt(
        output: String?,
        attempt: Int,
        shouldStop: () -> Boolean,
        onStatus: (DownloadExecutionStatus) -> Unit,
        action: suspend (Int) -> Result<T>,
    ): Result<T>? = withPermit(output) {
        if (shouldStop()) return@withPermit null
        onStatus(DownloadExecutionStatus.Running(attempt))
        try {
            action(attempt)
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }

    private fun Throwable.nextAttempt(attempt: Int): Int? {
        // A stored provider deadline did not make a request. Only count actual refusals.
        if (this is DownloadSourceCoolingDown && statusCode == null) return attempt
        if (attempt >= DOWNLOAD_TASK_MAX_ATTEMPTS) return null
        if (this !is DownloadSourceCoolingDown && !isTransientTransferFailure()) return null
        return attempt + 1
    }

    /** Waiting for the source or a retry never holds a writer permit. */
    suspend fun <T> execute(
        output: String? = null,
        shouldStop: () -> Boolean,
        onStatus: (DownloadExecutionStatus) -> Unit = {},
        nowMs: () -> Long = System::currentTimeMillis,
        wait: suspend (Long) -> Unit = { delay(it) },
        action: suspend (Int) -> Result<T>,
    ): DownloadAttempt<T>? {
        var attempt = 1
        while (true) {
            if (shouldStop()) return null
            val result = runAttempt(output, attempt, shouldStop, onStatus, action) ?: return null
            currentCoroutineContext().ensureActive()
            val failure = result.exceptionOrNull() ?: return DownloadAttempt(attempt, result)
            if (failure is CancellationException || failure is Error) throw failure
            if (shouldStop()) return null
            val next = failure.nextAttempt(attempt) ?: return DownloadAttempt(attempt, result)
            if (failure is DownloadSourceCoolingDown) {
                val ready = awaitSource(failure, shouldStop, { minutes ->
                    onStatus(DownloadExecutionStatus.WaitingForSource(attempt, minutes, failure.statusCode))
                }, nowMs, wait)
                if (!ready) return null
            } else {
                onStatus(DownloadExecutionStatus.Retrying(attempt, failure.downloadHttpStatus()))
                wait(DOWNLOAD_TASK_RETRY_DELAY_MS * attempt)
            }
            attempt = next
        }
    }
}
