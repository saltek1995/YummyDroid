package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import me.yummydroid.app.R
import me.yummydroid.app.data.CommunityUser
import me.yummydroid.app.data.WatchStatGroup
import me.yummydroid.app.formatNotificationTimestamp

internal data class ProfileStatistics(
    val registered: Long,
    val daysOnline: Int?,
    val watchSeconds: Long?,
    val recentEpisodes: Long?,
)

// Each chart already shows its own total.
internal fun CommunityUser.profileStatistics() = ProfileStatistics(
    registered, daysOnline.takeUnless { hasCalendarHistory() },
    watchSeconds.takeIf { watchByFormat.isEmpty() }, recentEpisodes,
)

@Composable
internal fun ProfileStatistics.Rows(property: @Composable (label: String, value: String) -> Unit) {
    if (registered > 0) property(uiText(R.string.people_registered), formatNotificationTimestamp(registered))
    recentEpisodes?.let { property(uiText(R.string.people_recent_episodes), it.toString()) }
    daysOnline?.let { property(uiText(R.string.activity_online_streak), it.toString()) }
    watchSeconds?.let { property(uiText(R.string.people_watch_time), watchDuration(it)) }
}

@Composable
internal fun CommunityUser.lastOnlineLabel(): String? = lastOnline.takeIf { it > 0 }?.let {
    uiText(R.string.people_last_online, formatNotificationTimestamp(it))
}

internal fun WatchStatGroup.labelResource() = when (this) {
    WatchStatGroup.Genres -> R.string.ui_genres
    WatchStatGroup.Ratings -> R.string.people_stats_ratings
    WatchStatGroup.Formats -> R.string.people_stats_formats
    WatchStatGroup.ListTimes -> R.string.people_stats_lists
}

@Composable
internal fun watchTimeUnits() = WatchTimeUnits(
    uiText(R.string.activity_hours), uiText(R.string.activity_minutes), uiText(R.string.activity_seconds),
)

internal data class WatchTimeUnits(val hours: String, val minutes: String, val seconds: String) {
    fun duration(time: Long, keepUnits: Boolean = false): String {
        val h = time / 3600
        val m = time / 60 % 60
        val space = if (keepUnits) '\u00A0' else ' '
        return when {
            time < 60 -> "$time$space$seconds"
            h == 0L -> "$m$space$minutes"
            m == 0L -> "$h$space$hours"
            else -> "$h$space$hours $m$space$minutes"
        }
    }
}

@Composable
internal fun watchDuration(seconds: Long): String = watchTimeUnits().duration(seconds)
