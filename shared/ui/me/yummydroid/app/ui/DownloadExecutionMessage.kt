package me.yummydroid.app.ui

import me.yummydroid.app.DOWNLOAD_TASK_MAX_ATTEMPTS
import me.yummydroid.app.DownloadExecutionStatus
import me.yummydroid.app.R

internal fun DownloadExecutionStatus.executionMessage(text: (Int, Array<out Any>) -> String): String {
    fun retry(number: Int, status: Int? = null) = text(
        R.string.ui_download_retry_message,
        arrayOf<Any>(number, DOWNLOAD_TASK_MAX_ATTEMPTS, status?.let { "HTTP $it" }.orEmpty()),
    ).trimEnd(':', ' ')
    return when (this) {
        is DownloadExecutionStatus.Running -> if (attempt == 1) text(R.string.ui_loading, emptyArray()) else retry(attempt)
        is DownloadExecutionStatus.WaitingForSource ->
            httpStatus?.let { "HTTP $it · " }.orEmpty() + text(R.string.ui_download_source_cooldown, arrayOf(remainingMinutes))
        is DownloadExecutionStatus.Retrying -> retry(attempt + 1, httpStatus)
    }
}
