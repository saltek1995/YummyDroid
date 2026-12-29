package me.yummydroid.app.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class WatchActivityDay(val date: LocalDate, val episodes: Long, val seconds: Long) {
    val active: Boolean get() = episodes > 0 || seconds > 0
}

data class UserWatchActivity(val days: List<WatchActivityDay>)

private const val DISPLAY_DAYS = 70

/** Returns the last 70 local calendar days through today, or null if no dated history was supplied. */
fun CommunityUser.watchActivity(
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault(),
): UserWatchActivity? {
    if (watchDays.isEmpty()) return null
    val tomorrow = today.plusDays(1).atStartOfDay(zone).toEpochSecond()
    val byDate = mutableMapOf<LocalDate, WatchActivityDay>()
    for (row in watchDays) {
        if (row.timestamp <= 0 || row.timestamp >= tomorrow) continue
        val date = Instant.ofEpochSecond(row.timestamp).atZone(zone).toLocalDate()
        val previous = byDate[date]
        byDate[date] = WatchActivityDay(
            date,
            (previous?.episodes ?: 0L) + row.episodes,
            (previous?.seconds ?: 0L) + row.seconds,
        )
    }
    if (byDate.isEmpty()) return null
    val days = List(DISPLAY_DAYS) { index ->
        val date = today.minusDays((DISPLAY_DAYS - 1 - index).toLong())
        byDate[date] ?: WatchActivityDay(date, 0, 0)
    }
    return UserWatchActivity(days)
}
