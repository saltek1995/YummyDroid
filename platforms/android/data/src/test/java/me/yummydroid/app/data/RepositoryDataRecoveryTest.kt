package me.yummydroid.app.data

import java.io.RandomAccessFile
import java.net.SocketException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class RepositoryDataRecoveryTest {
    @get:Rule val folder = TemporaryFolder()
    private val cache by lazy { AnimeContentCacheStorage(folder.newFolder("cache")) }
    private val downloads by lazy { folder.newFolder("downloads") }
    private val offline by lazy { OfflineAnimeStorage(downloads) }
    private val auth = AuthStorage(InMemoryPlaybackPreferences())
    private val requests = mutableListOf<Request>()
    private val title = """{"response":{"anime_id":100,"title":"Online","videos":[
        {"video_id":5,"number":"1","index":1,"data":{"player":"Player","dubbing":"Voice"},
         "iframe_url":"https://media.example.test/1.mp4"}
    ]}}"""

    @After fun finishCacheWrites() = runBlocking<Unit> { cache.awaitPersistence() }

    @Test
    fun aliasPopulatesTheNumericCacheButAnOnlineLookupStillSurfacesFailure() = runBlocking {
        val repo = repository { request ->
            if (request.url.encodedPath == "/anime/sample") request.fixtureResponse(title)
            else request.fixtureResponse("unavailable", code = 503)
        }
        val (details, videos) = repo.getAnimeWithVideos("sample").value
        assertEquals(100L, details.id)
        assertEquals(5L, videos.single().id)
        assertEquals(details, repo.getAnime(100))
        assertEquals(videos, repo.getVideos(100))
        assertEquals(503, assertFailsWith<ApiHttpException> { repo.getAnimeOnline(100) }.statusCode)
        assertEquals(details, repo.getAnime(100))
        assertEquals(listOf("/anime/sample", "/anime/100"), requests.map { it.url.encodedPath })
    }

    @Test
    fun connectionLossRecoversOnlyTheRegisteredTitleAndRetryUsesTheOnlineDetails() = runBlocking {
        registerEpisode()
        var connected = false
        val repo = repository { request ->
            if (!connected) throw SocketException("disconnected")
            request.fixtureResponse(title)
        }
        assertEquals("Saved", repo.getAnime(100).title)
        assertFailsWith<SocketException> { repo.getAnimeOnline(100) }
        assertFailsWith<SocketException> { repo.getAnime(101) }
        connected = true
        assertEquals("Online", repo.getAnime(100).title)
        assertEquals("Saved", offline.read(100)?.details?.title)
    }

    @Test
    fun cachedEpisodesTrackRemovalWithoutKeepingAStalePlaybackPath() = runBlocking {
        val file = registerEpisode()
        auth.saveSession("viewer", UserProfile(42, "First", ""))
        val repo = repository { it.fixtureResponse(title) }
        val fresh = repo.getVideos(100).single()
        assertEquals(file.playbackUrl, fresh.localPlaybackUrl)
        assertEquals("Bearer viewer", requests.single().header("Authorization"))
        val cached = assertNotNull(cache.readVideos(ContentLanguage.Russian, 42, 100)).single()
        assertFalse(cached.isOfflineAvailable)
        assertEquals(fresh, repo.getVideos(100).single())

        repo.deleteOfflineVideo(100, fresh.id)
        assertNull(offline.read(100))
        assertEquals(cached, repo.getVideos(100).single())
        assertEquals(1, requests.size)
    }

    @Test
    fun anOldViewersLateMarksCannotReplaceTheLastConfirmedSnapshot() = runBlocking {
        val repo = repository { it.fixtureResponse("unavailable", code = 503) }
        val original = mapOf(100L to UserAnimeMark(UserAnimeListMark.Watching, isFavorite = true))
        auth.saveSession("first", UserProfile(42, "First", ""))
        repo.cacheUserAnimeMarks(42, original)
        assertFailsWith<ApiHttpException> { repo.getUserAnimeMarks(42) }
        auth.saveSession("second", UserProfile(71, "Second", ""))
        repo.cacheUserAnimeMarks(42, emptyMap())
        assertNull(repo.getCachedUserAnimeMarks(71))
        auth.clear()
        repo.cacheUserAnimeMarks(42, emptyMap())
        auth.saveSession("returning", UserProfile(42, "First", ""))
        assertEquals(original, repo.getCachedUserAnimeMarks(42))
    }

    @Test
    fun episodeFiltersAndWriteAcknowledgementsStayBoundToTheSignedInViewer() = runBlocking {
        auth.saveSession("first", UserProfile(42, "First", ""))
        val repo = repository { request ->
            when (request.method to request.url.encodedPath) {
                "GET" to "/profile/notifications" -> request.fixtureResponse("""{"response":[{"id":7}]}""")
                "POST" to "/profile/notifications/7/read" -> request.fixtureResponse("""{"response":false}""")
                "POST" to "/profile/notifications/read" -> request.fixtureResponse("", code = 204)
                "DELETE" to "/profile/notifications/7" -> request.fixtureResponse("unavailable", code = 503)
                else -> error("Unexpected notification request")
            }
        }
        assertEquals(7L, repo.getNewEpisodeNotifications().single().id)
        val filtered = requests.single().url
        assertEquals("anime_episode", filtered.queryParameter("type"))
        assertEquals("new_episode", filtered.queryParameter("sub_type"))
        assertEquals("50", filtered.queryParameter("limit"))
        assertEquals(7L, repo.getProfileNotifications(offset = 2, limit = 1).single().id)
        val unfiltered = requests.last().url
        assertNull(unfiltered.queryParameter("type"))
        assertNull(unfiltered.queryParameter("sub_type"))
        assertEquals("2", unfiltered.queryParameter("offset"))
        assertFalse(repo.markProfileNotificationRead(7))
        assertTrue(repo.markProfileNotificationsRead())
        assertFailsWith<ApiHttpException> { repo.deleteProfileNotification(7) }
        auth.clear()
        assertFailsWith<IllegalStateException> { repo.deleteProfileNotification(7) }
        assertEquals(5, requests.size)
        assertTrue(requests.all { it.header("Authorization") == "Bearer first" })
    }

    private fun registerEpisode(): OfflineVideoFile {
        val video = testVideo(5)
        val payload = offline.targetFile(video, "mp4", "720p")
        RandomAccessFile(payload, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES) }
        val file = OfflineVideoFile(
            payload.toURI().toString(), "video/mp4", payload.length(), "720p", video.dubbing, video.player,
        )
        OfflineDownloadRegistry(downloads).upsert(video, file)
        offline.saveAnime(cacheAnimeDetails(100, 1).copy(title = "Saved"), listOf(video))
        return file
    }

    private fun repository(respond: (Request) -> Response): YummyAnimeRepository {
        val client = interceptedTestClient { request ->
            requests += request
            respond(request)
        }
        return YummyAnimeRepository(
            api = YummyAnimeApi(client), authStorage = auth, offlineStorage = offline, contentCache = cache,
        )
    }
}
