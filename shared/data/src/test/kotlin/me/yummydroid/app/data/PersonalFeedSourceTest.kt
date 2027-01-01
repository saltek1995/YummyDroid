package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class PersonalFeedSourceTest {
    private val latest = BrowseFilters(sort = AnimeSort.Id)
    private val library = BrowseFilters(userMarks = userMarkFilterOptions.mapTo(mutableSetOf()) { it.value })
    private val publicTitle = AnimeDto(animeId = 1, title = "Latest").toAnime()
    private val privateTitle = AnimeDto(animeId = 2, title = "Watching").toAnime()

    @Test
    fun cachedFeedSharesLatestTitlesButOnlyReadsTheSignedInViewersLibrary() = runBlocking {
        val stub = AnimeApiStub()
        val reads = mutableListOf<Pair<CatalogPageRequest, Long?>>()
        fun feed(viewer: Long?) = PersonalFeedSource(
            viewer, stub.api { error("Unexpected catalog request") },
            tokenForProfile = { if (it == 7L) "fixture" else null },
            cachedPage = { request, owner ->
                reads += request to owner
                listOf(if (owner == null) publicTitle else privateTitle)
            },
        )
        val guest = feed(null)
        val viewer = feed(7)
        assertEquals(listOf(publicTitle), guest.titles(latest, 6))
        assertFailsWith<IllegalStateException> { guest.titles(library, 4) }
        assertEquals(listOf(publicTitle), viewer.titles(latest, 6))
        assertEquals(listOf(privateTitle), viewer.titles(library, 4))
        val publicPage = CatalogPageRequest(null, latest, 0, 6)
        val personalPage = CatalogPageRequest(null, library, 0, 4)
        assertEquals(listOf(publicPage to null, publicPage to null, personalPage to 7L), reads)
        assertTrue(stub.requests.isEmpty())
    }

    @Test
    fun replacingTheSessionDuringACacheReadDiscardsTheOldLibraryPage() = runBlocking {
        val session = StubSessionToken("previous")
        val source = PersonalFeedSource(
            7, AnimeApiStub().api { error("Unexpected catalog request") }, tokenForProfile = { session() },
            cachedPage = { _, _ ->
                if (session.value == "previous") {
                    session.value = "replacement"
                    listOf(privateTitle)
                } else emptyList()
            },
        )
        assertFailsWith<IllegalStateException> { source.titles(library, 4) }
        assertTrue(source.titles(library, 4).isEmpty())
    }
}
