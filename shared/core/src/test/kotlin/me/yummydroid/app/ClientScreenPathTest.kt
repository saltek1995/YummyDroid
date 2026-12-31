package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.APP_LAYER_STACK_LIMIT
import me.yummydroid.app.ui.AppScreenKey

class ClientScreenPathTest {
    @Test
    fun returningToAnEarlierTitleKeepsParentsForLaterReveals() {
        val home = entry(AppRoute.Home, query = "catalog search")
        val a = ClientScreenPath(home).openTitle(10)
        val b = a.openTitle(20)
        val returnedToA = b.openTitle(10)

        assertEquals(listOf(AppScreenKey.Home, AppScreenKey.Details(20), AppScreenKey.Details(10)), returnedToA.keys)
        assertEquals(listOf(home, a.current, b.current), returnedToA.parents)
        assertEquals(listOf(0, 1), returnedToA.titleVisits[10L])

        val revealedB = ClientScreenPath(returnedToA.parents.last(), returnedToA.parents.dropLast(1))
        val revealedA = ClientScreenPath(revealedB.parents.last(), revealedB.parents.dropLast(1))

        assertEquals(AppRoute.Details(20), revealedB.current.route)
        assertEquals(AppRoute.Details(10), revealedA.current.route)
        assertEquals(listOf(0), revealedB.titleVisits[10L])
        assertEquals(a.titleVisits, revealedA.titleVisits)
    }

    @Test
    fun trimmingOldVisitsNeverRenumbersRetainedTitlePositions() {
        val root = ClientScreenPath(entry(AppRoute.Home))
        val path = (0..APP_LAYER_STACK_LIMIT + 10).fold(root) { previous, index ->
            previous.openTitle(10L + (index % 2))
        }
        val retained = path.titleVisits.getValue(10L)
        assertTrue(retained.first() > 0)
        assertEquals(retained.distinct(), retained)
        assertEquals(retained, path.openTitle(10).titleVisits.getValue(10L))
    }

    @Test
    fun reopeningOrRefreshingTheCurrentTitleDoesNotAddAStop() {
        val opened = ClientScreenPath(entry(AppRoute.Home)).openTitle(10)

        assertEquals(opened.parents, opened.openTitle(10).parents)
        assertEquals(opened.parents, opened.openTitle(10, remember = false).parents)
    }

    @Test
    fun unresolvedTitleAliasIsNotRememberedAsAParent() {
        val path = ClientScreenPath(entry(AppRoute.Details(0))).openTitle(10)

        assertEquals(emptyList(), path.parents)
        assertEquals(AppRoute.Details(10), path.current.route)
    }

    @Test
    fun directPlayerHasNoArtificialHomeAndReplacingItDoesNotStackPlayers() {
        val first = ClientScreenPath(entry(player(1)))
        val replacement = first.play(player(2))

        assertEquals(listOf(AppScreenKey.Player), first.keys)
        assertEquals(listOf(AppScreenKey.Player), replacement.keys)
        assertEquals(emptyList(), replacement.parents)
        assertEquals(player(2), replacement.current.route)
    }

    @Test
    fun longTitleChainKeepsOriginalHomeAndMostRecentTitlesWithinTheLimit() {
        val home = entry(AppRoute.Home, query = "preserve me")
        val titleCount = APP_LAYER_STACK_LIMIT + 3
        val path = (1..titleCount).fold(ClientScreenPath(home)) { current, id ->
            current.openTitle(id.toLong())
        }

        assertEquals(APP_LAYER_STACK_LIMIT, path.parents.size + 1)
        assertEquals(home, path.parents.first())
        assertEquals(
            (titleCount - APP_LAYER_STACK_LIMIT + 2 until titleCount).map { AppRoute.Details(it.toLong()) },
            path.parents.drop(1).map(NavigationEntry::route),
        )
        assertEquals(AppRoute.Details(titleCount.toLong()), path.current.route)
    }

    private fun entry(route: AppRoute, query: String = "") = NavigationEntry(
        route = route,
        homeSection = BrowseSection.Catalog,
        filters = BrowseFilters(),
        searchQuery = query,
        selectedVideoGroup = null,
    )

    private fun player(id: Long) = AppRoute.Player(
        video = VideoVariant(
            id = id,
            animeId = 100,
            player = "Player",
            dubbing = "Voice",
            episode = id.toString(),
            url = "https://example.test/$id",
            index = id.toInt(),
            durationSeconds = 1_400,
            views = 0,
        ),
        animeTitle = "Fixture",
    )
}
