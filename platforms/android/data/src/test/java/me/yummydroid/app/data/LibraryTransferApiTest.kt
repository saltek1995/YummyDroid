package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class LibraryTransferApiTest {
    private val storage = AuthStorage(InMemoryPlaybackPreferences()).apply {
        saveSession("session", UserProfile(42, "user", ""))
    }
    private val requests = mutableListOf<Request>()
    private val change = LibraryChange(LibraryEntry(12, 123, "Title", null), UserAnimeListMark.Planned)

    private fun repository(response: (Request) -> String): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":${response(request)}}""".toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = storage)
    }

    @Test
    fun emptyAccountNeverRequestsAnUnfilteredCatalogAndStaleViewerCannotReadANewAccount() = runBlocking {
        val filters = BrowseFilters(userMarks = setOf("1"))
        val repository = repository { "[]" }
        val result = repository.getLibraryPage(42, filters, 0, 36)
        assertEquals(emptyList(), result.value)
        assertEquals(AnimePageCursor(0, false), result.page)
        assertEquals("/users/42/lists/1", requests.single().url.encodedPath)
        storage.saveSession("replacement", UserProfile(77, "other", ""))
        assertFailsWith<IOException> { repository.getLibraryPage(42, filters, 0, 36) }
        assertFailsWith<IllegalArgumentException> { repository.getLibraryPage(77, BrowseFilters(), 0, 36) }
        assertEquals(1, requests.size)
    }

    @Test
    fun catalogIgnoringIdsCannotPutUnrelatedTitlesInThePersonalLibrary() = runBlocking {
        val repository = repository { request ->
            when (request.url.encodedPath) {
                "/users/42/lists/1" -> """[{"anime_id":12}]"""
                "/anime" -> """[{"anime_id":99,"title":"Other"}]"""
                else -> error("Unexpected endpoint")
            }
        }
        assertFailsWith<IOException> {
            repository.getLibraryPage(42, BrowseFilters(userMarks = setOf("1")), 0, 36)
        }
        assertEquals("12", requests.last().url.queryParameter("ids"))
    }

    @Test
    fun switchDuringAnEmptyPageDoesNotLetTheOldDialogSaveAnEmptySnapshot() = runBlocking {
        val repository = repository {
            storage.saveSession("replacement", UserProfile(77, "other", ""))
            "[]"
        }
        assertFailsWith<IOException> {
            repository.getLibraryPage(42, BrowseFilters(userMarks = setOf("4")), 0, 36)
        }
        assertEquals("/users/42/lists", requests.single().url.encodedPath)
    }

    @Test
    fun readsOnlyTheRequestedIdNamespaceAndNeverMatchesByTitle() = runBlocking {
        val repository = repository {
            """[{"anime_id":12,"title":"Title","remote_ids":{"myanimelist_id":123,"shikimori_id":567},
                 "user":{"list":{"list":{"id":5}}}},
                {"anime_id":13,"title":"Title","remote_ids":{"shikimori_id":123}}]"""
        }
        val mal = repository.libraryTransferClient().findLibraryEntries(42, LibraryFormat.MyAnimeList, setOf(123L, 124L))
        val shiki = repository.libraryTransferClient().findLibraryEntries(42, LibraryFormat.Shikimori, setOf(123L))
        assertEquals(listOf("123", "124"), requests[0].url.queryParameterValues("mal_ids"))
        assertEquals("123", requests[1].url.queryParameter("shikimori_ids"))
        assertEquals(12L, mal.single().animeId)
        assertEquals(UserAnimeListMark.Postponed, mal.single().status)
        assertEquals(13L, shiki.single().animeId)
        assertEquals(567L, repository.libraryTransferClient().libraryForExport(42, LibraryFormat.Shikimori).first().externalId)
        assertEquals("/users/42/lists", requests.last().url.encodedPath)
        assertTrue(requests.all { it.method == "GET" && it.header("Authorization") == "Bearer session" })
    }

    @Test
    fun confirmedWritesSkipChangedRowsAndPreserveFavorites() = runBlocking {
        val repository = repository { request ->
            when {
                request.method == "PUT" -> "true"
                requests.size == 1 -> """{"list":null,"is_favorite":true}"""
                else -> """{"list":1,"is_favorite":true}"""
            }
        }
        val stored = mutableMapOf<Long, UserAnimeMark>()
        val another = change.copy(entry = change.entry.copy(animeId = 13), requested = UserAnimeListMark.Watched)
        val stale = repository.libraryTransferClient().applyLibraryChanges(42, listOf(change, another)) { id, mark -> stored[id] = mark }
        assertEquals(1, stale)
        assertEquals(listOf("GET", "PUT", "GET", "GET"), requests.map { it.method })
        val put = requests[1]
        assertEquals("/anime/12/list", put.url.encodedPath)
        val body = Buffer().also { checkNotNull(put.body).writeTo(it) }.readUtf8()
        assertTrue("\"list\":1" in body)
        assertEquals(UserAnimeMark(UserAnimeListMark.Planned, true), stored[12L])
        assertEquals(42L, repository.animeMarksChanges.value.userId)
    }

    @Test
    fun stopAfterPreflightSkipsTheWriteAndStopDuringPutStillConfirmsTheCurrentEntry() = runBlocking {
        var stop = false
        val saved = mutableListOf<Long>()
        val repository = repository { request ->
            when {
                request.method == "PUT" -> {
                    stop = true
                    "true"
                }
                stop -> """{"list":1,"is_favorite":true}"""
                else -> """{"list":null,"is_favorite":true}"""
            }
        }
        repository.libraryTransferClient().applyLibraryChanges(
            42, listOf(change), beforeWrite = { stop = true }, shouldStop = { stop },
        ) { id, _ -> saved += id }
        assertEquals(listOf("GET"), requests.map { it.method })
        assertTrue(saved.isEmpty())
        stop = false
        val another = change.copy(entry = change.entry.copy(animeId = 13))
        repository.libraryTransferClient().applyLibraryChanges(42, listOf(change, another), shouldStop = { stop }) { id, mark ->
            assertEquals(UserAnimeMark(UserAnimeListMark.Planned, true), mark)
            saved += id
        }
        assertEquals(listOf("GET", "GET", "PUT", "GET"), requests.map { it.method })
        assertEquals(listOf(12L), saved)
    }

    @Test
    fun queueGuardHasTheLastWordAfterTheStatusRead() = runBlocking {
        val repository = repository { """{"list":null}""" }
        val failure = assertFailsWith<IllegalStateException> {
            repository.libraryTransferClient().applyLibraryChanges(42, listOf(change), beforeWrite = { error("Queued changes") }) { _, _ ->
                error("Unexpected update")
            }
        }
        assertEquals("Queued changes", failure.message)
        assertEquals(listOf("GET"), requests.map { it.method })
    }

    @Test
    fun accountSwitchBeforeConfirmationOrDuringPreflightCannotWriteToEitherAccount() = runBlocking {
        val repository = repository {
            storage.saveSession("replacement", UserProfile(77, "other", ""))
            """{"list":null}"""
        }
        assertFailsWith<IllegalStateException> {
            repository.libraryTransferClient().applyLibraryChanges(42, listOf(change)) { _, _ -> error("Unexpected update") }
        }
        assertFailsWith<IOException> {
            repository.libraryTransferClient().applyLibraryChanges(42, listOf(change)) { _, _ -> error("Unexpected update") }
        }
        assertEquals(listOf("GET"), requests.map { it.method })
    }
}
