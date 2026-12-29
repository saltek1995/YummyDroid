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
import me.yummydroid.app.data.maxKnownSourceQualityHeight
import me.yummydroid.app.data.sourceProviderRank
import me.yummydroid.app.data.sourceResolveIdentity

const val DOWNLOAD_TASK_MAX_ATTEMPTS = 5
private const val DOWNLOAD_TASK_RETRY_DELAY_MS = 1_500L

// DownloadSourceSelection
fun List<VideoVariant>.downloadRetryCandidatesFor(
    requested: VideoVariant,
    preferredQuality: PreferredQuality,
    policy: DownloadSourcePolicy,
): List<VideoVariant> {
    return downloadCandidatesFor(requested, policy)
        .asSequence()
        .filter { candidate -> candidate.canMaybeProvideDownloadQuality(preferredQuality, policy) }
        .distinctBy { candidate -> candidate.sourceResolveIdentity() }
        .sortedWith(downloadRetryCandidateComparator(requested, preferredQuality))
        .toList()
}

fun List<VideoVariant>.downloadRetryCandidateForAttempt(attempt: Int): VideoVariant? {
    if (isEmpty()) return null
    val index = (attempt - 1).coerceAtLeast(0) % size
    return this[index]
}

data class DownloadAttemptSources(val selected: VideoVariant, val candidates: List<VideoVariant>)

/** One instance per task. The original variant identifies the episode, never a fallback URL. */
class DownloadRetrySources(
    videos: List<VideoVariant>,
    private val requested: VideoVariant,
    private val preferredQuality: PreferredQuality,
    private val policy: DownloadSourcePolicy,
    refreshOnStart: Boolean = false,
    private val refresh: suspend () -> List<VideoVariant>,
) {
    private var refreshNext = refreshOnStart
    private var candidates = videos.downloadRetryCandidatesFor(requested, preferredQuality, policy)
    val hasAlternative: Boolean get() = candidates.size > 1

    suspend fun forAttempt(attempt: Int, isStopped: () -> Boolean): DownloadAttemptSources? {
        currentCoroutineContext().ensureActive()
        if (isStopped()) return null
        // A cooldown re-enters the same numbered attempt, possibly minutes later.
        val reload = refreshNext || attempt > 1
        refreshNext = true
        if (reload) {
            candidates = emptyList()
            val current = refresh()
            currentCoroutineContext().ensureActive()
            if (isStopped()) return null
            candidates = current.downloadRetryCandidatesFor(requested, preferredQuality, policy)
        }
        val selected = candidates.downloadRetryCandidateForAttempt(attempt) ?: return null
        return DownloadAttemptSources(selected, candidates)
    }
}

private fun downloadRetryCandidateComparator(
    requested: VideoVariant,
    preferredQuality: PreferredQuality,
): Comparator<VideoVariant> {
    return compareByDescending<VideoVariant> { candidate -> candidate.id == requested.id }
        .thenBy { candidate -> candidate.downloadQualityAvailabilityRank(preferredQuality) }
        .thenBy { candidate -> sourceProviderRank(candidate.player) }
        .thenByDescending { candidate -> candidate.maxKnownSourceQualityHeight() }
        .thenBy { candidate -> candidate.index }
        .thenBy { candidate -> candidate.id }
}

private fun VideoVariant.downloadQualityAvailabilityRank(preferredQuality: PreferredQuality): Int {
    val preferredHeight = preferredQuality.height ?: return 0
    if (sourceQualities.any { it.height == preferredHeight }) return 0
    return 1
}

data class DownloadAttempt<T>(val number: Int, val result: Result<T>)

/** A source wait re-enters the current attempt. Only retry backoff advances its number. */
sealed interface DownloadExecutionStatus {
    val attempt: Int

    data class Running(override val attempt: Int) : DownloadExecutionStatus
    data class WaitingForSource(override val attempt: Int, val remainingMinutes: Long) : DownloadExecutionStatus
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

    suspend fun <T> withSourceCooldown(
        shouldStop: () -> Boolean,
        onWaiting: (Long) -> Unit,
        nowMs: () -> Long = System::currentTimeMillis,
        wait: suspend (Long) -> Unit = { delay(it) },
        output: String? = null,
        action: suspend () -> Result<T>,
    ): Result<T>? {
        while (true) {
            if (shouldStop()) return null
            val result = withPermit(output) {
                if (shouldStop()) null else action()
            } ?: return null
            val cooldown = result.exceptionOrNull() as? DownloadSourceCoolingDown ?: return result
            var displayedMinutes = -1L
            while (true) {
                currentCoroutineContext().ensureActive()
                if (shouldStop()) return null
                val remaining = cooldown.retryAtMs - nowMs()
                if (remaining <= 0L) break
                val minutes = (remaining + 59_999L) / 60_000L
                if (minutes != displayedMinutes) {
                    onWaiting(minutes)
                    displayedMinutes = minutes
                }
                wait(minOf(remaining, 1_000L))
            }
        }
    }

    /** Waiting for the source or a retry never holds a writer permit. */
    suspend fun <T> execute(
        output: String? = null,
        hasAlternative: () -> Boolean = { false },
        shouldStop: () -> Boolean,
        onStatus: (DownloadExecutionStatus) -> Unit = {},
        nowMs: () -> Long = System::currentTimeMillis,
        wait: suspend (Long) -> Unit = { delay(it) },
        action: suspend (Int) -> Result<T>,
    ): DownloadAttempt<T>? {
        var attempt = 1
        while (true) {
            val result = withSourceCooldown(
                shouldStop = shouldStop,
                onWaiting = { onStatus(DownloadExecutionStatus.WaitingForSource(attempt, it)) },
                nowMs = nowMs,
                wait = wait,
                output = output,
            ) {
                onStatus(DownloadExecutionStatus.Running(attempt))
                try {
                    action(attempt)
                } catch (failure: Exception) {
                    Result.failure(failure)
                }
            } ?: return null
            currentCoroutineContext().ensureActive()
            val failure = result.exceptionOrNull() ?: return DownloadAttempt(attempt, result)
            if (failure is CancellationException) throw failure
            if (failure is Error) throw failure
            if (shouldStop()) return null
            if (attempt >= DOWNLOAD_TASK_MAX_ATTEMPTS || (!hasAlternative() && !failure.isTransientTransferFailure())) {
                return DownloadAttempt(attempt, result)
            }
            onStatus(DownloadExecutionStatus.Retrying(attempt, failure.downloadHttpStatus()))
            wait(DOWNLOAD_TASK_RETRY_DELAY_MS * attempt)
            attempt++
        }
    }
}
