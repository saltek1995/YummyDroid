package me.yummydroid.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PLAYBACK_DELAY_SECONDS_RANGE

@Composable
internal fun rememberEpisodeAdvance(
    identity: Any,
    settings: () -> AppSettings,
    available: () -> Boolean,
    showDialog: Boolean = true,
    onAdvance: () -> Unit,
): NextEpisodeCountdown = key(identity) {
    val scope = rememberCoroutineScope()
    val currentSettings by rememberUpdatedState(settings)
    val canAdvance by rememberUpdatedState(available)
    val advance by rememberUpdatedState(onAdvance)
    val countdown = remember {
        NextEpisodeCountdown(scope, { currentSettings() }, { canAdvance() }, { advance() })
    }
    DisposableEffect(countdown) { onDispose { countdown.cancel() } }
    if (showDialog) NextEpisodeCountdownDialog(countdown)
    countdown
}

/** One instance belongs to one playback identity. Completion and progress are reported before start. */
internal class NextEpisodeCountdown(
    private val scope: CoroutineScope,
    private val settings: () -> AppSettings,
    private val available: () -> Boolean,
    private val onAdvance: () -> Unit,
) {
    var remainingSeconds by mutableIntStateOf(0)
        private set
    private var pending: Job? = null

    private fun stillEligible() = settings().autoplayNextEpisode && available()

    fun start() {
        if (pending != null || !stillEligible()) return
        val seconds = settings().nextEpisodeDelaySeconds.coerceIn(PLAYBACK_DELAY_SECONDS_RANGE)
        if (seconds == 0) {
            // Preserve the original synchronous transition in the ENDED callback.
            onAdvance()
            return
        }
        remainingSeconds = seconds
        pending = scope.launch {
            while (remainingSeconds > 0) {
                delay(1_000L)
                if (!stillEligible()) {
                    cancel()
                    return@launch
                }
                if (remainingSeconds == 1) {
                    playNow()
                    return@launch
                }
                remainingSeconds--
            }
        }
    }

    fun playNow() {
        if (remainingSeconds == 0) return
        cancel()
        if (stillEligible()) onAdvance()
    }

    fun cancel() {
        pending?.cancel()
        pending = null
        remainingSeconds = 0
    }
}

@Composable
private fun NextEpisodeCountdownDialog(countdown: NextEpisodeCountdown) {
    val seconds = countdown.remainingSeconds
    if (seconds == 0) return
    ShelfDialog(
        maxPanelWidth = 400.dp,
        onDismissRequest = countdown::cancel,
        paneTitle = uiText(R.string.ui_autoplay_next_episode),
        text = { Text(uiText(R.string.playback_timing_countdown, seconds)) },
        confirmButton = {
            DialogActionButton(
                text = uiText(R.string.playback_timing_start),
                primary = true,
                modifier = Modifier.navigationEntryFocus(true),
                onClick = countdown::playNow,
            )
        },
        dismissButton = { DialogActionButton(uiText(R.string.ui_cancel), onClick = countdown::cancel) },
    )
}
