package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class LibraryTransferTest {
    private val server = AnimeApiStub()

    private fun row(id: Int, malId: Int) = """{"anime_id":$id,"remote_ids":{"myanimelist_id":$malId}}"""

    @Test
    fun pagesByRawCountAndRestartsEachBatchWithOnlyItsRequestedIds() = runBlocking {
        val api = server.api { request ->
            when {
                request.url.queryParameter("offset") == "100" -> "[${row(101, 2)}]"
                request.url.queryParameter("mal_ids") == "51" -> "[${row(102, 51)},${row(103, 1)}]"
                else -> (1..100).joinToString(prefix = "[", postfix = "]") { row(it, if (it == 1) 2 else 51) }
            }
        }
        var checks = 0
        val matches = api.findLibraryEntries(LibraryFormat.MyAnimeList, (1L..51L).toSet(), "session") { checks++ }
        assertEquals(listOf(1L, 101L, 102L), matches.map { it.animeId })
        assertEquals(listOf(2L, 2L, 51L), matches.map { it.externalId })
        assertEquals(listOf("0", "100", "0"), server.requests.map { it.url.queryParameter("offset") })
        assertEquals(listOf(50, 50, 1), server.requests.map { it.url.queryParameterValues("mal_ids").size })
        assertTrue(server.requests.all { it.header("Authorization") == "Bearer session" })
        assertEquals(4, checks)
    }

    @Test
    fun exportKeepsTheViewersMarkAndOnlyTheRequestedSitesIdentifier() = runBlocking {
        val api = server.api {
            """[
                {"anime_id":7,"title":"Sky","remote_ids":{"myanimelist_id":123,"shikimori_id":321},
                 "user":{"list":{"list":{"id":2}}}},
                {"anime_id":8,"remote_ids":{"myanimelist_id":-1},"user":{"list":{"list":{"id":99}}}},
                {"anime_id":9,"remote_ids":{}},
                {"anime_id":10}
            ]"""
        }
        val mal = api.libraryForExport(42, LibraryFormat.MyAnimeList, "viewer")
        val shikimori = api.libraryForExport(42, LibraryFormat.Shikimori, "viewer")
        assertEquals(LibraryEntry(7, 123, "Sky", UserAnimeListMark.Watched), mal.first())
        assertEquals(mal.first().copy(externalId = 321), shikimori.first())
        val missing = (8L..10L).map { LibraryEntry(it, null, "", null) }
        assertEquals(missing, mal.drop(1))
        assertEquals(missing, shikimori.drop(1))
        assertEquals(2, server.requests.size)
        assertTrue(server.requests.all {
            it.url.encodedPath == "/users/42/lists" && it.header("Authorization") == "Bearer viewer"
        })
    }

    @Test
    fun repeatedFullPageFailsInsteadOfReturningDuplicateMatches() = runBlocking {
        val full = (1..100).joinToString(prefix = "[", postfix = "]") { row(it, 1) }
        val api = server.api { if (server.requests.size <= 2) full else "[]" }
        assertFailsWith<IllegalStateException> {
            api.findLibraryEntries(LibraryFormat.MyAnimeList, setOf(1L), "session") {}
        }
        assertEquals(2, server.requests.size)
    }

    @Test
    fun viewerChangeAfterTheLastRequestDiscardsTheResults() = runBlocking {
        val api = server.api { "[${row(1, 1)}]" }
        assertFailsWith<IllegalStateException> {
            api.findLibraryEntries(LibraryFormat.MyAnimeList, setOf(1L), "session") { check(server.requests.isEmpty()) }
        }
        assertEquals(1, server.requests.size)
    }
}
