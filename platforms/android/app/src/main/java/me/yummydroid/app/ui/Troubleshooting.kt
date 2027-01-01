package me.yummydroid.app.ui

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale
import me.yummydroid.app.AppRoute
import me.yummydroid.app.DownloadQueueSnapshot
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.YummyDroidUiState

// Only these labels and time offsets enter the report. Never retain app state, messages or logcat.
internal enum class TroubleshootingEvent(@get:StringRes val label: Int) {
    Started(R.string.help_started),
    NetworkUnavailable(R.string.help_network_lost),
    NetworkAvailable(R.string.help_network_restored),
    AccountError(R.string.help_account_error),
    CatalogError(R.string.help_catalog_error),
    DetailsError(R.string.help_details_error),
    StreamLoading(R.string.help_stream_loading),
    StreamReady(R.string.help_stream_ready),
    StreamError(R.string.help_stream_error),
    DownloadRunning(R.string.help_download_running),
    DownloadWaiting(R.string.help_download_waiting),
    DownloadFailed(R.string.help_download_failed),
}

internal data class TroubleshootingEntry(val seconds: Long, val event: TroubleshootingEvent) {
    fun line(label: String): String = String.format(Locale.ROOT, "+%02d:%02d  %s", seconds / 60, seconds % 60, label)
}

private const val EVENT_LIMIT = 40

internal class TroubleshootingRecorder(private val clockMs: () -> Long = SystemClock::elapsedRealtime) {
    var enabled by mutableStateOf(false)
        private set
    var entries by mutableStateOf(emptyList<TroubleshootingEntry>())
        private set
    private var previous = emptySet<TroubleshootingEvent>()
    private var startedMs = 0L

    fun record(value: Boolean) {
        if (value == enabled) return
        enabled = value
        previous = emptySet()
        clear()
        if (value) entries = listOf(TroubleshootingEntry(0, TroubleshootingEvent.Started))
    }

    fun clear() {
        entries = emptyList()
        startedMs = clockMs()
    }

    fun observe(state: YummyDroidUiState) {
        if (!enabled) return
        val active = state.troubleshootingEvents()
        if (active == previous) return
        val changes = (active - previous).toMutableList()
        if (TroubleshootingEvent.NetworkUnavailable in previous && !state.networkUnavailable) {
            changes.add(TroubleshootingEvent.NetworkAvailable)
        }
        previous = active
        if (changes.isEmpty()) return
        val seconds = (clockMs() - startedMs).coerceAtLeast(0) / 1000
        entries = (entries + changes.map { TroubleshootingEntry(seconds, it) }).takeLast(EVENT_LIMIT)
    }
}

private fun YummyDroidUiState.troubleshootingEvents(): Set<TroubleshootingEvent> = buildSet {
    if (networkUnavailable) add(TroubleshootingEvent.NetworkUnavailable)
    if (auth.error != null) add(TroubleshootingEvent.AccountError)
    if (featured is LoadState.Error || searchResults is LoadState.Error) add(TroubleshootingEvent.CatalogError)
    routeEvent()?.let { add(it) }
    addDownloadEvents(downloadQueue)
}

private fun YummyDroidUiState.routeEvent(): TroubleshootingEvent? = when (route) {
    is AppRoute.Details -> if (details is LoadState.Error || videos is LoadState.Error) TroubleshootingEvent.DetailsError else null
    is AppRoute.Player -> when (playerStream) {
        LoadState.Loading -> TroubleshootingEvent.StreamLoading
        is LoadState.Ready -> TroubleshootingEvent.StreamReady
        is LoadState.Error -> TroubleshootingEvent.StreamError
    }
    AppRoute.Home -> null
}

private fun MutableSet<TroubleshootingEvent>.addDownloadEvents(queue: DownloadQueueSnapshot) {
    for (task in queue.tasks) {
        when {
            task.state == DownloadTaskState.Failed -> add(TroubleshootingEvent.DownloadFailed)
            task.waitingForUnmetered -> add(TroubleshootingEvent.DownloadWaiting)
            task.state == DownloadTaskState.Running -> add(TroubleshootingEvent.DownloadRunning)
        }
    }
}

internal val troubleshooting = TroubleshootingRecorder()

@Composable
internal fun ObserveTroubleshooting(state: YummyDroidUiState) {
    if (troubleshooting.enabled) SideEffect { troubleshooting.observe(state) }
}
