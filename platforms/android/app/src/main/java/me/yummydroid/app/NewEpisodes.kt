package me.yummydroid.app

import java.time.LocalDate
import java.time.ZoneId
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.ScheduleAnime

internal fun YummyDroidUiState.newEpisodes(
    schedule: List<ScheduleAnime>,
    today: LocalDate,
    zone: ZoneId,
): List<ScheduledEpisode> = viewerWeeklyEpisodes(
    schedule, today, zone, historyProgress, historyStartedThrough, cardAnimeMarks,
    historyIds = historyAnime.readyListOrEmpty().mapTo(hashSetOf(), Anime::id),
    activePlayback = listOfNotNull(shelfResume, playbackProgress.takeIf { detailsContentContext == contentContext() }),
)
