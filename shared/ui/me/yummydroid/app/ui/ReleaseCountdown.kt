package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.offlineStatusKey

internal fun AnimeDetails.releaseSecondsLeft(online: Boolean, now: Long): Long? {
    // The API uses epoch seconds. A timestamp in milliseconds must not start a decades-long countdown.
    if (!online || nextEpisodeAtSeconds !in 1L..253_402_300_799L || nextEpisodeAtSeconds <= now) return null
    if ((episodeCount > 0 && episodeAired >= episodeCount) || status.offlineStatusKey() == "released") return null
    return nextEpisodeAtSeconds - now
}

// Wake at the next displayed unit change, including the final seconds.
internal fun releaseUpdateDelayMillis(remaining: Long, nowMillis: Long): Long {
    val unit = when {
        remaining >= 86_400L -> 3_600L
        remaining >= 60L -> 60L
        else -> 1L
    }
    return (remaining % unit + 1) * 1000L - nowMillis % 1000L
}

@Composable
internal fun ReleaseCountdown(
    details: AnimeDetails,
    online: Boolean,
    interactive: Boolean,
    whileStarted: suspend (suspend () -> Unit) -> Unit,
) {
    val target = details.nextEpisodeAtSeconds
    var now by remember(target, online, interactive) { mutableLongStateOf(System.currentTimeMillis() / 1000L) }
    val left = details.releaseSecondsLeft(online, now) ?: return
    if (interactive) {
        LaunchedEffect(whileStarted, target) {
            whileStarted {
                while (true) {
                    val millis = System.currentTimeMillis()
                    now = millis / 1000L
                    val remaining = target - now
                    if (remaining <= 0L) break
                    delay(releaseUpdateDelayMillis(remaining, millis))
                }
            }
        }
    }
    val time = when {
        left >= 86_400L -> uiText(R.string.release_days, left / 86_400L, left / 3_600L % 24)
        left >= 3_600L -> uiText(R.string.release_hours, left / 3_600L, left / 60L % 60)
        left >= 60L -> uiText(R.string.release_minutes, left / 60L)
        else -> uiText(R.string.release_seconds, left)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(Icons.Default.Schedule, null, Modifier.size(16.dp), MaterialTheme.colorScheme.primary)
        Text(uiText(R.string.release_countdown, time), style = MaterialTheme.typography.bodyMedium)
    }
}
