package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class OpenSubtitlesClientTest {
    private val keys = object : OpenSubtitleKeyStore {
        var stored: String? = null
        var unavailable = false
        override fun contains(): Boolean = stored != null
        override fun read(): String? = if (unavailable) throw IOException() else stored
        override fun write(value: String) { stored = value }
        override fun clear() { stored = null }
    }
    private val requests = mutableListOf<Request>()
    private val responses = ArrayDeque<Response.Builder>()
    private val http = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
        // This interceptor never delegates to the network.
        requests += chain.request()
        responses.removeFirst().request(chain.request()).build()
    }.build()
    private val service = OpenSubtitlesClient(keys, "1.2", http)
    private val movie = OpenSubtitleQuery("Film & Movie", "en")
    private val downloadUrl = "https://www.opensubtitles.com/download/token/subfile/episode.srt"
    private val srt = "1\n00:00:00,000 --> 00:00:01,000\nПривіт\n\n"

    private fun enqueue(body: String, status: Int = 200, header: Pair<String, String>? = null) {
        responses += Response.Builder().protocol(Protocol.HTTP_1_1).code(status).message("fixture")
            .body(body.toResponseBody()).apply { header?.let { header(it.first, it.second) } }
    }

    @Test
    fun storingAndForgettingAKeyNeverMakesARequestAndStorageFailureDoesNotEraseIt() = runBlocking {
        assertFalse(service.hasKey())
        assertFailsWith<OpenSubtitleException> { service.saveKey("bad\nheader") }
        assertFailsWith<OpenSubtitleException> { service.search(movie, 1) }
        service.saveKey("user-secret")
        val saved = keys.stored
        keys.unavailable = true
        assertEquals(OpenSubtitleFailure.Storage, assertFailsWith<OpenSubtitleException> {
            service.search(movie, 1)
        }.failure)
        assertEquals(saved, keys.stored)
        keys.unavailable = false
        service.forgetKey()
        assertFalse(service.hasKey())
        assertFailsWith<OpenSubtitleException> { service.download(1) }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun damagedOrUnrelatedCredentialsAreNeverSent() = runBlocking {
        for (invalid in listOf("another-service-token", "opensubtitles:v1:", "opensubtitles:v1:bad\nheader")) {
            keys.stored = invalid
            assertEquals(OpenSubtitleFailure.Storage, assertFailsWith<OpenSubtitleException> {
                service.search(movie, 1)
            }.failure)
            assertEquals(invalid, keys.stored)
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun episodeSearchSendsOnlyUserFieldsAndListsDistinctMatchingFiles() = runBlocking {
        service.saveKey("test-key")
        enqueue(
            """{"total_pages":3,"data":[
                {"attributes":{"language":"uk","download_count":101,"feature_details":{"title":"Episode 5",
                "season_number":2,"episode_number":5},"files":[{"file_id":12,"file_name":"A.srt"},
                {"file_id":15,"file_name":"B.srt"},{"file_id":12},{"file_id":0}]}},
                {"attributes":{"language":"en","files":[{"file_id":22}]}},
                {"attributes":{"language":"uk","feature_details":{"episode_number":2},"files":[{"file_id":23}]}},
                {"attributes":{"language":"uk","files":[]}},null]}""",
        )
        val page = service.search(OpenSubtitleQuery(" Шоу + & ", "uk", 2, 5), 2)
        val request = requests.single()
        assertSearchRequest(request)
        assertEpisodeParameters(request)
        assertTrue(page.hasNext)
        assertEquals(listOf(12, 15), page.matches.map { it.fileId })
        assertEquals("B.srt", page.matches.last().name)
        assertEquals(101, page.matches.last().downloads)
    }

    private fun assertSearchRequest(request: Request) {
        assertEquals("api.opensubtitles.com", request.url.host)
        assertEquals("/api/v1/subtitles", request.url.encodedPath)
        assertEquals("GET", request.method)
        assertEquals("test-key", request.header("Api-Key"))
        assertEquals("YummyDroid v1.2", request.header("User-Agent"))
        assertNull(request.header("Cookie"))
        assertNull(request.header("Authorization"))
    }

    private fun assertEpisodeParameters(request: Request) {
        assertEquals(
            listOf("episode_number", "languages", "page", "query", "season_number", "type"),
            request.url.queryParameterNames.toList(),
        )
        assertEquals("шоу + &", request.url.queryParameter("query"))
        assertEquals("uk", request.url.queryParameter("languages"))
        assertEquals("5", request.url.queryParameter("episode_number"))
        assertEquals("2", request.url.queryParameter("season_number"))
        assertEquals("episode", request.url.queryParameter("type"))
        assertEquals("2", request.url.queryParameter("page"))
    }

    @Test
    fun movieSearchFollowsOnlySameEndpointCanonicalRedirects() = runBlocking {
        service.saveKey("test-key")
        enqueue("", 301, "Location" to "/api/v1/subtitles?languages=en&query=film+%26+movie&type=movie")
        enqueue("""{"data":[]}""")
        assertEquals(OpenSubtitlePage(emptyList(), false), service.search(movie, 1))
        assertEquals(listOf("languages", "query", "type"), requests.first().url.queryParameterNames.toList())
        assertEquals("movie", requests.first().url.queryParameter("type"))
        assertEquals("test-key", requests.last().header("Api-Key"))
        enqueue("", 302, "Location" to "https://www.opensubtitles.com/download/evil")
        assertFailsWith<OpenSubtitleException> { service.search(movie, 1) }
        assertEquals(3, requests.size)
        assertTrue(requests.all { it.url.host == "api.opensubtitles.com" })
    }

    @Test
    fun srtDownloadHasOneTicketAndNeverSendsKeyToFileHost() = runBlocking {
        service.saveKey("test-key")
        enqueue("""{"link":"$downloadUrl","remaining":0}""")
        enqueue(srt)
        val file = service.download(12)
        assertEquals(0, file.remaining)
        assertContentEquals(srt.encodeToByteArray(), file.bytes)
        assertEquals(2, requests.size)
        val ticket = requests.first()
        assertEquals("POST", ticket.method)
        assertEquals("/api/v1/download", ticket.url.encodedPath)
        assertEquals("test-key", ticket.header("Api-Key"))
        assertEquals("""{"file_id":12,"sub_format":"srt"}""", Buffer().apply { ticket.body!!.writeTo(this) }.readUtf8())
        val download = requests.last()
        assertEquals(downloadUrl, download.url.toString())
        assertEquals("GET", download.method)
        assertNull(download.header("Api-Key"))
        assertNull(download.header("Authorization"))
    }

    @Test
    fun unsafeDownloadTargetsAndRedirectsNeverReceiveRequests() = runBlocking {
        service.saveKey("test-key")
        val unsafe = listOf(
            "http://www.opensubtitles.com/download/1", "https://opensubtitles.com.invalid/download/1",
            "https://127.0.0.1/download/1", "https://user@example.opensubtitles.com/download/1",
            "https://www.opensubtitles.com:8443/download/1", "https://www.opensubtitles.com/unexpected",
        )
        unsafe.forEach { link ->
            enqueue("""{"link":"$link"}""")
            assertFailsWith<OpenSubtitleException> { service.download(1) }
        }
        enqueue("""{"link":"$downloadUrl"}""")
        enqueue("", 307, "Location" to "https://example.invalid/elsewhere")
        assertFailsWith<OpenSubtitleException> { service.download(1) }
        assertEquals(unsafe.size + 2, requests.size)
        assertEquals(downloadUrl, requests.last().url.toString())
    }

    @Test
    fun rejectsMalformedEmptyOrOversizedResponsesAndFilesWithoutVisibleCues() = runBlocking {
        service.saveKey("test-key")
        for (invalid in listOf("", "not JSON", "{}", " ".repeat(1024 * 1024 + 1))) {
            enqueue(invalid)
            assertEquals(OpenSubtitleFailure.Response, assertFailsWith<OpenSubtitleException> {
                service.search(movie, 1)
            }.failure)
        }
        for (invalid in listOf("", "<html>$srt", srt.replace("Привіт", "<i></i>"), srt + " ".repeat(2 * 1024 * 1024))) {
            enqueue("""{"link":"$downloadUrl"}""")
            enqueue(invalid)
            assertEquals(OpenSubtitleFailure.File, assertFailsWith<OpenSubtitleException> {
                service.download(1)
            }.failure)
        }
    }

    @Test
    fun deniedQuotaAndRateFailuresAreDistinctWithoutAutomaticRetries() = runBlocking {
        service.saveKey("test-key")
        enqueue("denied", 403)
        assertEquals(OpenSubtitleFailure.Key, assertFailsWith<OpenSubtitleException> { service.search(movie, 1) }.failure)
        enqueue("quota", 406)
        assertEquals(OpenSubtitleFailure.Quota, assertFailsWith<OpenSubtitleException> { service.download(1) }.failure)
        enqueue("", 429, "Retry-After" to "15")
        val limited = assertFailsWith<OpenSubtitleException> { service.download(1) }
        assertEquals(OpenSubtitleFailure.Rate, limited.failure)
        assertEquals(15, limited.retrySeconds)
        assertEquals(3, requests.size)
    }
}
