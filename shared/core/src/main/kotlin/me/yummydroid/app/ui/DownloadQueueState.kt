package me.yummydroid.app.ui

import kotlin.math.roundToInt

enum class DownloadQueueAction { Pause, Resume, Retry }

enum class DownloadQueueState {
    Queued, Running, Paused, Failed, Completed, Closed;

    val isActive get() = this == Queued || this == Running
    val canResume get() = this == Paused || this == Failed
    val isUnfinished get() = isActive || canResume
    val primaryAction: DownloadQueueAction?
        get() = when {
            isActive -> DownloadQueueAction.Pause
            this == Failed -> DownloadQueueAction.Retry
            canResume -> DownloadQueueAction.Resume
            else -> null
        }

    fun percent(downloadedBytes: Long, totalBytes: Long, fraction: Float? = null): Int? {
        if (this == Completed) return 100
        if (this == Closed) return null
        if (totalBytes > 0) return bytePercent(downloadedBytes, totalBytes)
        // Segment and batch counts can provide progress without a known byte size.
        if (fraction == null || !fraction.isFinite()) return null
        if (fraction >= 1f) return 100
        return (fraction * 100f).roundToInt().coerceIn(0, 99)
    }

    private fun bytePercent(downloadedBytes: Long, totalBytes: Long): Int? {
        if (downloadedBytes >= totalBytes) return 100
        if (downloadedBytes <= 0) return if (this == Running) 0 else null
        // Even a Double can round two distinct byte counts to the same value.
        return (downloadedBytes.toDouble() / totalBytes * 100).roundToInt().coerceAtMost(99)
    }
}

data class DownloadTransferStatus(
    val percent: Int?,
    val downloadedBytes: Long?,
    val totalBytes: Long?,
    val bytesPerSecond: Long?,
)

fun DownloadQueueState.transferStatus(
    downloadedBytes: Long,
    totalBytes: Long,
    bytesPerSecond: Long = 0L,
    fraction: Float? = null,
    showZeroBytes: Boolean = false,
): DownloadTransferStatus? {
    if (this == DownloadQueueState.Closed) return null
    val downloaded = downloadedBytes.takeIf { it > 0L || showZeroBytes && it == 0L }
    return DownloadTransferStatus(
        percent = percent(downloadedBytes, totalBytes, fraction),
        downloadedBytes = downloaded,
        totalBytes = totalBytes.takeIf { it > 0L && downloaded != null },
        bytesPerSecond = bytesPerSecond.takeIf { isActive && it > 0L },
    )
}
