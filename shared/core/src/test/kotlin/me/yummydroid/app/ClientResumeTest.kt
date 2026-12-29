package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.WatchedPolicy

class ClientResumeTest {
    private val title = Anime(
        id = 1, title = "Finale", description = "", posterUrl = "", animeUrl = "", year = null,
        rating = null, views = 0, status = "released", type = "", genres = emptyList(),
        blockedIn = emptyList(), episodeCount = 12, episodeAired = 12,
    )
    private val finale = PlaybackProgress(
        1, 0, groupKey = "", episode = "12", positionMs = 80_000, durationMs = 100_000, updatedAtMs = 30,
    )
    private val watched = UserAnimeMark(UserAnimeListMark.Watched)

    @Test
    fun latestProgressIsChosenBeforeTestingTheFinaleAndTheAvailabilityOfEachTitle() {
        val prior = finale.copy(episode = "10", updatedAtMs = 20)
        val other = finale.copy(animeId = 2, episode = "1", updatedAtMs = 10)
        val rows = listOf(prior, other, finale)
        val summary = { id: Long -> title.copy(id = id) }
        val strict = WatchedPolicy.Percent(95)
        assertEquals(finale, rows.latestResumeCandidate(emptyMap(), strict, summary))
        assertEquals(other, rows.latestResumeCandidate(emptyMap(), WatchedPolicy.Percent(75), summary))
        assertEquals(other, rows.latestResumeCandidate(mapOf(1L to watched), strict, summary))
        assertNull(rows.latestResumeCandidate(emptyMap(), strict, summary) { it.episode == "10" })
    }

    @Test
    fun recheckRejectsAChangedEpisodeOrPolicyButKeepsNewProgressOnTheSameEpisode() {
        val policy = WatchedPolicy.Percent(95)
        val latest = finale.copy(episode = "12.0", positionMs = 81_000)
        assertEquals(latest, latest.currentResume(finale, title, policy, null))
        assertNull(latest.copy(episode = "11").currentResume(finale, title, policy, null))
        assertNull(latest.currentResume(finale, title.copy(id = 3), policy, null))
        assertNull(latest.currentResume(finale, title, policy, watched))
        assertNull(latest.currentResume(finale, title, WatchedPolicy.Percent(75), null))
        assertNull(null.currentResume(finale, title, policy, null))
    }
}
