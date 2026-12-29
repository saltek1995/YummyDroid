package me.yummydroid.app.ui

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.FallbackOptions
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.FallbackSelection
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.playbackHttpFailure
import me.yummydroid.app.playbackSourceFailure

internal data class PlaybackHttpDetails(val statusCode: Int, val retryAtEpochMs: Long?)

@OptIn(UnstableApi::class)
internal fun Throwable.isPlaybackHttpRestricted(nowEpochMs: Long = System.currentTimeMillis()): Boolean = playbackHttpDetails(nowEpochMs)?.let {
    it.statusCode == 429 || (it.retryAtEpochMs != null && it.retryAtEpochMs > nowEpochMs)
} == true

@OptIn(UnstableApi::class)
internal fun Throwable.media3SourceFailure(nowEpochMs: Long = System.currentTimeMillis()): PlaybackFailure? =
    playbackSourceFailure { error ->
        (error as? HttpDataSource.InvalidResponseCodeException)?.let {
            playbackHttpFailure(it.responseCode, it.headerFields, nowEpochMs)
        }
    }

internal fun Throwable.playbackHttpDetails(nowEpochMs: Long = System.currentTimeMillis()): PlaybackHttpDetails? {
    val failure = media3SourceFailure(nowEpochMs) ?: return null
    return PlaybackHttpDetails(failure.httpStatusCode ?: return null, failure.retryAtEpochMs)
}

internal fun Throwable.isTerminalPlaybackSessionFailure(): Boolean =
    media3SourceFailure()?.sessionRejected == true


/** Keep buffered loads recoverable with spaced retries; never retry an explicit rate limit. */
@OptIn(UnstableApi::class)
internal class PlaybackLoadErrorHandlingPolicy(
    private val provider: PlaybackProvider = PlaybackProvider.Unknown,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : DefaultLoadErrorHandlingPolicy() {
    private data class ForbiddenRun(val lastErrorCount: Int, val precedingErrorCount: Int, val forbidden: Boolean)
    private val forbiddenRuns = mutableMapOf<Long, ForbiddenRun>()

    @Synchronized
    private fun forbiddenErrorCount(info: LoadErrorInfo, forbidden: Boolean): Int {
        // Media3 counts all I/O failures, including the EOF that caused an MP4 resume.
        // Only a known non-403 observation can discount that prefix. Missing history
        // remains conservative; repeated policy evaluation must not spend another retry.
        val taskId = info.loadEventInfo.loadTaskId
        val previous = forbiddenRuns[taskId]?.takeIf {
            info.errorCount > it.lastErrorCount ||
                (info.errorCount == it.lastErrorCount && forbidden == it.forbidden)
        }
        val preceding = if (forbidden) previous?.precedingErrorCount ?: 0 else info.errorCount
        forbiddenRuns[taskId] = ForbiddenRun(info.errorCount, preceding, forbidden)
        return info.errorCount - preceding
    }

    @Synchronized
    override fun onLoadTaskConcluded(loadTaskId: Long) {
        forbiddenRuns.remove(loadTaskId)
        super.onLoadTaskConcluded(loadTaskId)
    }

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
        if (loadErrorInfo.exception.isTerminalPlaybackSessionFailure()) return C.TIME_UNSET
        val now = clockMs()
        val details = loadErrorInfo.exception.playbackHttpDetails(now)
        val forbiddenCount = if (provider == PlaybackProvider.Alloha) {
            forbiddenErrorCount(loadErrorInfo, details?.statusCode == 403)
        } else loadErrorInfo.errorCount
        if (details?.statusCode == 429) return C.TIME_UNSET
        val deadline = details?.retryAtEpochMs
        if (deadline != null && deadline > now) {
            // Compare before subtracting: untrusted absolute deadlines may span the Long range.
            if (loadErrorInfo.errorCount !in 1..2 ||
                (now <= Long.MAX_VALUE - 30_000L && deadline > now + 30_000L)) return C.TIME_UNSET
            return maxOf(deadline - now, super.getRetryDelayMsFor(loadErrorInfo))
        }
        if (details?.statusCode == 403 && provider != PlaybackProvider.Unknown) {
            // Queued samples can hide a rejected load while Media3 keeps retrying for
            // minutes. Alloha's own HLS player bounds each fragment's retries to four.
            if (provider == PlaybackProvider.Alloha && forbiddenCount > 4) return C.TIME_UNSET
            // TIME_UNSET permanently stops the loader even while playable samples remain.
            // Let Media3 propagate persistent failures when those samples run out instead.
            // Preserve its non-retryable errors and avoid immediate repeated CDN requests.
            val delay = super.getRetryDelayMsFor(loadErrorInfo)
            return if (delay == C.TIME_UNSET) C.TIME_UNSET else maxOf(2_000L, delay)
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }

    override fun getFallbackSelectionFor(
        fallbackOptions: FallbackOptions,
        loadErrorInfo: LoadErrorInfo,
    ): FallbackSelection? {
        val now = clockMs()
        val details = loadErrorInfo.exception.playbackHttpDetails(now)
        if (loadErrorInfo.exception.isTerminalPlaybackSessionFailure() || details?.statusCode == 429 ||
            (details?.retryAtEpochMs != null && details.retryAtEpochMs > now) ||
            (details?.statusCode == 403 && provider != PlaybackProvider.Unknown)) return null
        return super.getFallbackSelectionFor(fallbackOptions, loadErrorInfo)
    }
}
