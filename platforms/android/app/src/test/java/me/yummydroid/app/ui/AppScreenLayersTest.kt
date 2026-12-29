package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.AppRoute
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.RatingDetails

class AppScreenLayersTest {
    @Test
    fun leavingPlayerNeverRetainsASecondPlaybackComposition() {
        val home = AppScreenLayer(AppScreenKey.Home, state(AppRoute.Home))
        val details = AppScreenLayer(AppScreenKey.Details(100), state(AppRoute.Details(100)))
        val player = AppScreenLayer(AppScreenKey.Player, state(playerRoute(1)))
        val previous = listOf(home, details, player)

        assertEquals(emptyList(), retainedExitingLayers(previous, emptyList(), setOf(home.key, details.key)))
        assertEquals(listOf(details), retainedExitingLayers(previous, listOf(player), setOf(home.key)))
    }

    @Test
    fun rapidNavigationKeepsOnlyDistinctClosedDetailsInExitAnimation() {
        val first = AppScreenLayer(AppScreenKey.Details(10), state(AppRoute.Details(10)))
        val second = AppScreenLayer(AppScreenKey.Details(20), state(AppRoute.Details(20)))
        val player = AppScreenLayer(AppScreenKey.Player, state(playerRoute(1)))

        assertEquals(
            listOf(second),
            retainedExitingLayers(listOf(first, second, player), listOf(second), setOf(AppScreenKey.Home, first.key)),
        )
        assertEquals(emptyList(), retainedExitingLayers(listOf(player), listOf(player), setOf(player.key)))
    }

    @Test
    fun playerSubscriptionStaysHiddenUntilDetailsAreLoaded() {
        assertFalse(shouldShowPlayerSubscription(details = null, isAuthorized = true, forcedOfflineMode = false))
    }

    @Test
    fun playerSubscriptionRequiresAccountOnlineModeAndOngoingAnime() {
        val details = AnimeDetails(
            id = 100, title = "Fixture", otherTitles = emptyList(), description = "", posterUrl = "",
            backdropUrl = null, year = null, rating = null, views = 0, status = "ongoing", type = "", minAge = "",
            genreTags = emptyList(), genres = emptyList(), episodeSummary = "", episodeAired = 1,
            episodeCount = 12, nextEpisodeText = "", durationSeconds = 0, ratingDetails = RatingDetails(),
            studios = emptyList(), creators = emptyList(), original = "", commentsCount = 0, listsCount = 0,
            translations = emptyList(), relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = emptyList(),
        )
        assertTrue(shouldShowPlayerSubscription(details, isAuthorized = true, forcedOfflineMode = false))
        assertFalse(shouldShowPlayerSubscription(details, isAuthorized = false, forcedOfflineMode = false))
        assertFalse(shouldShowPlayerSubscription(details, isAuthorized = true, forcedOfflineMode = true))
        for (status in listOf("released", "announcement", "")) {
            assertFalse(shouldShowPlayerSubscription(details.copy(status = status), true, false))
        }
    }

    private fun state(route: AppRoute, query: String = ""): YummyDroidUiState {
        return YummyDroidUiState(route = route, searchQuery = query)
    }

    private fun playerRoute(videoId: Long): AppRoute.Player {
        return AppRoute.Player(
            video = video(videoId),
            animeTitle = "Anime",
        )
    }

    private fun video(id: Long): VideoVariant {
        return VideoVariant(
            id = id,
            animeId = 100,
            player = "Player",
            dubbing = "Voice",
            episode = id.toString(),
            url = "https://example.test/$id",
            index = id.toInt(),
            durationSeconds = 1_400,
            views = 0,
        )
    }
}
