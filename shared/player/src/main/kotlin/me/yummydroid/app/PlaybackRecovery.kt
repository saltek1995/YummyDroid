package me.yummydroid.app

import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.TimeoutCancellationException
import me.yummydroid.app.data.CvhMediaAccessException
import me.yummydroid.app.data.PlaybackHttpException
import me.yummydroid.app.data.PlaybackSessionExpiredException
import me.yummydroid.app.data.PlaybackSessionRestrictedException
import me.yummydroid.app.data.ProviderVideoUnavailable
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.httpRetryAfterEpochMs
import me.yummydroid.app.data.playbackProvider
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.matchingVoiceKey

enum class PlaybackFailureKind {
    PlayerError,
    BufferingTimeout,
    SourceUnavailable,
    VideoUnavailable,
}

data class PlaybackFailure(
    val kind: PlaybackFailureKind,
    val message: String? = null,
    val httpStatusCode: Int? = null,
    val retryAtEpochMs: Long? = null,
    val playWhenReady: Boolean? = null,
    val sessionRejected: Boolean = false,
    val playbackGeneration: Long? = null,
) {
    val isTransientSourceFailure: Boolean
        get() = kind == PlaybackFailureKind.SourceUnavailable && !sessionRejected &&
            retryAtEpochMs == null && httpStatusCode !in restrictedSourceStatuses

    fun safeMessage(): String? = httpStatusCode?.takeIf { it in 100..599 }?.let { "HTTP $it" }
        ?: message.safePlaybackMessage()

    fun userMessage(playerError: () -> String, timeout: () -> String): String =
        safeMessage() ?: if (kind == PlaybackFailureKind.BufferingTimeout) timeout() else playerError()

    /** Nested HTTP errors and parallel media requests must not hide a stronger restriction. */
    fun withSourceFailure(other: PlaybackFailure): PlaybackFailure {
        if (kind == PlaybackFailureKind.VideoUnavailable) return this
        if (other.kind == PlaybackFailureKind.VideoUnavailable) return other
        val status = when {
            httpStatusCode == 429 || other.httpStatusCode == 429 -> 429
            httpStatusCode == null || (other.retryAtEpochMs ?: Long.MIN_VALUE) >
                (retryAtEpochMs ?: Long.MIN_VALUE) -> other.httpStatusCode
            else -> httpStatusCode
        }
        return copy(httpStatusCode = status,
            retryAtEpochMs = listOfNotNull(retryAtEpochMs, other.retryAtEpochMs).maxOrNull(),
            sessionRejected = sessionRejected || other.sessionRejected)
    }
}

private val restrictedSourceStatuses = setOf(401, 403, 429, 451)

fun playbackHttpFailure(
    status: Int,
    headers: Map<String, List<String>>,
    nowEpochMs: Long = System.currentTimeMillis(),
): PlaybackFailure = PlaybackFailure(
    PlaybackFailureKind.SourceUnavailable, httpStatusCode = status,
    retryAtEpochMs = httpRetryAfterEpochMs(headers, nowEpochMs),
    sessionRejected = status == 403 && headers.any { (name, values) ->
        name.equals("X-VD", true) && values.any { it.trim() == "stream_token_invalid" }
    },
)

private val plainPlayerError = Regex("""[\p{L}\p{N}\p{Zs}.,;()!?'’«»…–—-]{1,256}""")
private val privatePlayerError = Regex(
    """(?i)\b(?:bearer|cookies?|authorizations?|token|password|secret|session[- ]?id|api[- ]?key)\b""",
)

/** Never surface a raw URI, request headers, file path or a multiline exception dump. */
fun String?.safePlaybackMessage(): String? = this?.trim()?.takeIf {
    plainPlayerError.matches(it) && !privatePlayerError.containsMatchIn(it)
}

sealed interface RecoveryStep {
    data class Retry(val waitMs: Long) : RecoveryStep
    data class Stop(val message: String?) : RecoveryStep
}

/** One fresh resolution per failure burst. Healthy advancing playback replenishes the budget. */
class PlaybackRecovery(private val clockMs: () -> Long) {
    private val attempted = mutableSetOf<String>()
    private val retryDeadlines = mutableMapOf<String, Long>()

    private data class Progress(val atMs: Long, val positionMs: Long, val healthyMs: Long)
    private val progress = mutableMapOf<String, Progress>()

    fun resetAttempts() {
        attempted.clear()
        progress.clear()
    }

    fun observeProgress(video: VideoVariant, positionMs: Long) {
        val key = key(video)
        if (key !in attempted) return
        val now = clockMs()
        val previous = progress[key]
        val elapsed = previous?.let { now - it.atMs } ?: 0L
        val advanced = previous?.let { positionMs - it.positionMs } ?: 0L
        // Saves arrive every 15 seconds. Gaps, pauses and seeks do not prove health.
        val advancing = elapsed in 1L..30_000L && advanced > 0L && advanced <= elapsed * 3L + 2_000L
        val healthyMs = if (advancing) previous!!.healthyMs + minOf(elapsed, advanced) else 0L
        if (healthyMs >= 60_000L) {
            attempted.remove(key)
            progress.remove(key)
        } else {
            progress[key] = Progress(now, positionMs, healthyMs)
        }
    }

    fun remainingCooldownMs(video: VideoVariant): Long =
        ((retryDeadlines[video.sourceSelectionKey] ?: 0L) - clockMs()).coerceAtLeast(0L)

    fun cooldownMessage(video: VideoVariant): String? =
        remainingCooldownMs(video).takeIf { it > 0L }?.let {
            "Источник временно ограничил запросы. Повторите через ${it / 1_000L + if (it % 1_000L == 0L) 0L else 1L} с."
        }

    fun afterFailure(video: VideoVariant, failure: PlaybackFailure, offline: Boolean): RecoveryStep {
        if (offline || video.isOfflineAvailable) return RecoveryStep.Stop(null)
        if (failure.kind == PlaybackFailureKind.VideoUnavailable) return RecoveryStep.Stop(failure.safeMessage())
        val wait = consumeAttempt(video, failure)
        if (wait != null) return RecoveryStep.Retry(wait)
        // A retry can refresh the selected stream. Only the viewer can switch provider or voice.
        return RecoveryStep.Stop(cooldownMessage(video) ?: failure.safeMessage())
    }

    /** Recheck a deadline that may have moved during a cancellable delay. */
    suspend fun awaitRetry(
        video: VideoVariant,
        step: RecoveryStep.Retry,
        isCurrent: () -> Boolean,
        wait: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    ): Boolean {
        var remaining = step.waitMs
        while (remaining > 0) {
            if (!isCurrent()) return false
            wait(remaining)
            remaining = remainingCooldownMs(video)
        }
        return isCurrent()
    }

    fun recordRestriction(video: VideoVariant, failure: PlaybackFailure) {
        if (video.isOfflineAvailable) return
        val deadline = failure.retryAtEpochMs ?: if (failure.httpStatusCode == 429) {
            clockMs().coerceAtMost(Long.MAX_VALUE - 30_000L) + 30_000L
        } else return
        val key = video.sourceSelectionKey
        retryDeadlines[key] = maxOf(retryDeadlines[key] ?: 0L, deadline)
    }

    fun consumeAttempt(video: VideoVariant, failure: PlaybackFailure): Long? {
        if (video.isOfflineAvailable) return null
        val key = key(video)
        progress.remove(key)
        recordRestriction(video, failure)
        if (failure.httpStatusCode == 429) return null
        if (video.playbackProvider() == PlaybackProvider.Unknown) return null
        if (failure.kind != PlaybackFailureKind.SourceUnavailable &&
            failure.kind != PlaybackFailureKind.BufferingTimeout) return null
        val waitMs = maxOf(2_000L, remainingCooldownMs(video))
        if (waitMs > 30_000L || !attempted.add(key)) return null
        return waitMs
    }

    private fun key(video: VideoVariant): String =
        listOf(video.animeId, video.matchingEpisodeKey, video.matchingVoiceKey, video.sourceSelectionKey).joinToString("|")

}

fun Throwable.playbackSourceFailure(
    transportFailure: (Throwable) -> PlaybackFailure? = { null },
): PlaybackFailure? {
    var found: PlaybackFailure? = null
    for (cause in generateSequence(this) { it.cause }.take(16)) {
        val kind = PlaybackFailureKind.SourceUnavailable
        val next = when (cause) {
            is ProviderVideoUnavailable -> return PlaybackFailure(PlaybackFailureKind.VideoUnavailable, cause.message)
            is PlaybackHttpException -> PlaybackFailure(kind, httpStatusCode = cause.statusCode,
                retryAtEpochMs = cause.retryAtEpochMs, sessionRejected = cause is CvhMediaAccessException)
            is PlaybackSessionRestrictedException -> PlaybackFailure(kind, httpStatusCode = cause.statusCode,
                retryAtEpochMs = cause.retryAtEpochMs, sessionRejected = true)
            is PlaybackSessionExpiredException -> PlaybackFailure(kind, sessionRejected = true)
            is SocketTimeoutException, is SocketException, is UnknownHostException, is TimeoutCancellationException ->
                PlaybackFailure(kind)
            else -> transportFailure(cause) ?: continue
        }
        found = found?.withSourceFailure(next) ?: next
    }
    return found
}

/** A rejected media lease may be renewed. Repeating an already rejected resolver request cannot renew it. */
fun Throwable.playbackResolutionFailure(): PlaybackFailure {
    val failure = playbackSourceFailure() ?: return PlaybackFailure(PlaybackFailureKind.PlayerError, message.safePlaybackMessage())
    val status = failure.httpStatusCode
    if (status != null && status != 408 && status != 429 && status !in 500..599) {
        return failure.copy(kind = PlaybackFailureKind.PlayerError)
    }
    return failure
}
