package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.offlineDetails

class ReleaseCountdownTest {
    private val scheduled = Anime(
        id = 1, title = "Series", description = "", posterUrl = "", animeUrl = "", year = null,
        rating = null, views = 0, status = "ongoing", type = "TV", genres = emptyList(),
        blockedIn = emptyList(), episodeAired = 2,
    ).offlineDetails().copy(nextEpisodeAtSeconds = 101)

    @Test
    fun knownStatusesUseCatalogLabelsAndUnknownTextIsLeftToTheSite() {
        assertEquals(R.string.ui_ongoing, titleStatusLabel("OnGoing"))
        assertEquals(R.string.ui_ongoing, titleStatusLabel("Онгоїнг"))
        assertEquals(R.string.ui_released, titleStatusLabel("Вышел"))
        assertEquals(R.string.ui_announcements, titleStatusLabel("announcement"))
        assertEquals(R.string.ui_announcements, titleStatusLabel("announce"))
        assertNull(titleStatusLabel("Postponed"))
    }

    @Test
    fun futureScheduleIncludesTheFinalSecondEvenWhenTheTotalIsUnknown() {
        val premiere = scheduled.copy(nextEpisodeAtSeconds = 86_505L, episodeAired = 0, episodeCount = 12)
        assertEquals(86_405L, premiere.releaseSecondsLeft(online = true, now = 100L))
        assertEquals(1L, scheduled.releaseSecondsLeft(online = true, now = 100L))
        assertNull(scheduled.releaseSecondsLeft(online = true, now = 101L))
    }

    @Test
    fun missingExpiredOrInconsistentDatesAreHidden() {
        for (timestamp in listOf(0L, 99L, 1_800_000_123_000L)) {
            assertNull(scheduled.copy(nextEpisodeAtSeconds = timestamp).releaseSecondsLeft(online = true, now = 100L))
        }
    }

    @Test
    fun cachedDatesCannotStartACountdownOfflineOrForCompletedTitles() {
        assertNull(scheduled.releaseSecondsLeft(online = false, now = 100L))
        assertNull(scheduled.copy(episodeCount = 2).releaseSecondsLeft(online = true, now = 100L))
        for (status in listOf("Released", "Вышло", "Вийшов")) {
            assertNull(scheduled.copy(status = status).releaseSecondsLeft(online = true, now = 100L))
        }
    }

    @Test
    fun updatesWaitForTheDisplayedUnitToChangeAndAlignWithTheClock() {
        assertEquals(3_599_750L, releaseUpdateDelayMillis(86_400L + 3_599L, 100_250L))
        assertEquals(750L, releaseUpdateDelayMillis(86_400L, 100_250L))
        assertEquals(59_750L, releaseUpdateDelayMillis(3_659L, 100_250L))
        assertEquals(750L, releaseUpdateDelayMillis(60L, 100_250L))
        assertEquals(750L, releaseUpdateDelayMillis(1L, 100_250L))
    }
}
