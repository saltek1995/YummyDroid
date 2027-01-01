package me.yummydroid.app.data

import java.io.IOException
import java.io.RandomAccessFile
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class AndroidRepositoryEdgesTest {
    @get:Rule val folder = TemporaryFolder()
    private val viewer = UserProfile(42, "First", "")
    private val other = UserProfile(73, "Second", "")
    private val auth = AuthStorage(InMemoryPlaybackPreferences())
    private val requests = mutableListOf<Request>()

    @Test
    fun publicCollectionsKeepTheirPageWindowsAndRequireAPublicDetail() = runBlocking {
        val repo = recordedApiRepository(requests) { request ->
            when (request.url.encodedPath) {
                "/collection" -> """[{"id":7,"title":"Shared"}]"""
                "/anime/100/collections" -> """[{"id":8,"title":"Related"}]"""
                "/collection/8" -> """{"id":8,"public":true,"animes":[{"anime_id":100}]}"""
                "/collection/9" -> """{"id":9,"public":false,"animes":[{"anime_id":101}]}"""
                else -> error("Unexpected collection request")
            }
        }
        assertEquals(7L, repo.getCollections().single().id)
        assertEquals(8L, repo.getAnimeCollections(100).single().id)
        assertEquals(100L, repo.getCollection(8).animes.single().id)
        assertFailsWith<IllegalStateException> { repo.getCollection(9) }
        assertEquals(listOf("36", "24", "100", "100"), requests.map { it.url.queryParameter("limit") })
        assertTrue(requests.all { it.url.queryParameter("offset") == "0" && it.header("Authorization") == null })
    }

    @Test
    fun guestTitleLinksUseNewestCommentsRelatedAnimeAndPublishedReviews() = runBlocking {
        val repo = recordedApiRepository(requests) { request ->
            when (request.url.encodedPath) {
                "/comments/anime/100" -> """{"comments":[{"id":4,"text":"Latest"}]}"""
                "/anime/100/recommendations" -> """[{"anime_id":101,"title":"Related"}]"""
                "/reviews" -> """[
                    {"review_id":5,"anime_id":100},{"review_id":6,"anime_id":100,"type":"waiting"},
                    {"review_id":7,"anime_id":0}
                ]"""
                else -> error("Unexpected guest request")
            }
        }
        assertEquals(4L, repo.getAnimeComments(100).single().id)
        val comments = requests.single().url
        assertEquals("new", comments.queryParameter("sort"))
        assertEquals("0", comments.queryParameter("skip"))
        assertEquals("20", comments.queryParameter("limit"))
        assertEquals(101L, repo.getAnimeRecommendations(100).single().id)
        assertEquals("true", requests.last().url.queryParameter("from_ai"))
        assertEquals(5L, repo.getAllReviews().entries.single().id)
        assertEquals("new", requests.last().url.queryParameter("sort"))
        assertTrue(requests.all { it.header("Authorization") == null })
    }

    @Test
    fun ratingWritesRefreshPublicCountsAndLogoutRevokesPrivateActions() = runBlocking {
        auth.saveSession("viewer", viewer)
        var voted = false
        val repo = recordedApiRepository(requests, auth) { request ->
            when (request.url.encodedPath) {
                "/anime/100/list" -> """{"list":1,"is_favorite":true}"""
                "/anime/100/rates" -> if (voted) """[{"rating":8,"count":1}]""" else "[]"
                "/anime/100/rate" -> {
                    voted = request.method == "PUT"
                    "true"
                }
                else -> error("Unexpected rating request")
            }
        }
        assertEquals(UserAnimeMark(UserAnimeListMark.Planned, true), repo.getAnimeMark(100))
        assertEquals(0L, repo.getAnimeRatingSummary(100).votes)
        assertEquals(8.0, repo.setAnimeRating(100, 8).average)
        assertEquals(0L, repo.deleteAnimeRating(100).votes)
        assertEquals(listOf("GET", "GET", "PUT", "GET", "DELETE", "GET"), requests.map { it.method })
        val body = Buffer().also { assertNotNull(requests[2].body).writeTo(it) }.readUtf8()
        assertEquals("""{"rate":8}""", body)
        assertEquals(listOf("Bearer viewer", null, "Bearer viewer", null, "Bearer viewer", null),
            requests.map { it.header("Authorization") })
        assertEquals(2L, repo.accountContentChanges.value)
        repo.logout()
        assertEquals(3L, repo.accountContentChanges.value)
        assertNull(repo.cachedProfile())
        assertNull(auth.readToken())
        assertNull(repo.getAnimeMark(100))
        assertFailsWith<IllegalStateException> { repo.setAnimeRating(100, 9) }
        assertEquals(6, requests.size)
    }

    @Test
    fun viewerUsesDefaultHistoryAndInboxPagesAndOnlyAcknowledgedChanges() = runBlocking {
        auth.saveSession("viewer", viewer)
        val repo = recordedApiRepository(requests, auth) { request ->
            when (request.method to request.url.encodedPath) {
                "GET" to "/video/watch-history" ->
                    """[{"anime_id":100,"video_id":5,"end_time":91,"duration":600,"date":1234}]"""
                "GET" to "/profile/notifications" -> """[{"id":7}]"""
                "POST" to "/profile/notifications/7/read" -> "true"
                "POST" to "/profile/notifications/read" -> "false"
                "DELETE" to "/profile/notifications/7" -> "true"
                else -> error("Unexpected account request")
            }
        }
        val row = repo.getWatchHistory().single()
        assertEquals(5L, row.videoId)
        assertEquals(91_000L, row.positionMs)
        assertEquals(7L, repo.getProfileNotifications().single().id)
        assertEquals(listOf("100", "50"), requests.map { it.url.queryParameter("limit") })
        assertTrue(requests.all { it.url.queryParameter("offset") == "0" })
        repo.markProfileNotificationReadForViewer(viewer.id, 7)
        assertFailsWith<IllegalStateException> { repo.markAllProfileNotificationsReadForViewer(viewer.id) }
        assertTrue(repo.deleteProfileNotification(7))
        auth.saveSession("second", other)
        assertFailsWith<IOException> { repo.markProfileNotificationReadForViewer(viewer.id, 7) }
        assertEquals(5, requests.size)
        assertTrue(requests.all { it.header("Authorization") == "Bearer viewer" })
    }

    @Test
    fun aLoginDuringTokenRotationWinsWithoutAnExtraProfileRequest() = runBlocking {
        auth.saveSession("viewer", viewer)
        val repo = recordedApiRepository(requests, auth) {
            auth.saveSession("second", other)
            """{"token":"renewed"}"""
        }
        assertEquals(other, repo.restoreProfile { error("New login rejected") })
        assertEquals("second", auth.readToken())
        assertEquals("/profile/token", requests.single().url.encodedPath)
        assertEquals("Bearer viewer", requests.single().header("Authorization"))
    }

    @Test
    fun unavailableProfileForAnUnownedTokenCannotReplaceALaterLogin() = runBlocking {
        auth.saveSession("legacy", viewer.copy(nickname = ""))
        val client = interceptedTestClient { request ->
            requests += request
            when (request.url.encodedPath) {
                "/profile/token" -> request.fixtureResponse("""{"response":{"token":"renewed"}}""")
                "/profile" -> {
                    auth.saveSession("second", other)
                    request.fixtureResponse("Unavailable", code = 403)
                }
                else -> error("Unexpected restore request")
            }
        }
        val repo = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
        assertEquals(other, repo.restoreProfile { error("New login rejected") })
        assertEquals("second", auth.readToken())
        assertEquals(listOf("Bearer legacy", "Bearer renewed"), requests.map { it.header("Authorization") })
    }

    @Test
    fun subscriptionAcknowledgementsStayWithTheViewerWhoLoadedTheEpisodes() = runBlocking {
        auth.saveSession("viewer", viewer)
        val state = AccountVideoSubscriptionStorage(InMemoryPlaybackPreferences())
        val client = interceptedTestClient { request ->
            requests += request
            when (request.url.encodedPath) {
                "/anime/100" -> request.fixtureResponse("""{"response":{"anime_id":100,"videos":[
                    {"video_id":5,"index":1,"data":{"player":"Player","dubbing":"Voice"}},
                    {"video_id":6,"index":2,"data":{"player":"Player","dubbing":"Voice"}}
                ]}}""")
                "/video/5/subscribe" -> request.fixtureResponse("""{"response":{"subscribed":true}}""")
                "/video/6/subscribe" -> {
                    auth.saveSession("second", other)
                    request.fixtureResponse("""{"response":{"subscribed":false}}""")
                }
                else -> error("Unexpected subscription request")
            }
        }
        val repo = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth, subscriptionState = state)
        val videos = repo.getVideos(100)
        assertEquals(setOf(5L, 6L), videos.map { it.id }.toSet())
        assertTrue(videos.none { it.isOfflineAvailable })
        assertTrue(repo.subscribeVideo(5))
        assertTrue(repo.overlayOfflineSubscriptions(videos).all { it.subscribed })
        assertTrue(repo.unsubscribeVideo(6))
        assertTrue(state.overlay(viewer.id, videos).all { it.subscribed })
        assertTrue(repo.overlayOfflineSubscriptions(videos).none { it.subscribed })
        assertEquals(listOf("GET", "PUT", "DELETE"), requests.map { it.method })
        assertTrue(requests.all { it.header("Authorization") == "Bearer viewer" })
    }

    @Test
    fun disconnectedHistorySearchIntersectsSavedFilesWithTheViewersHistory() = runBlocking {
        val offline = OfflineAnimeStorage(folder.root)
        val video = testVideo(5)
        val target = offline.targetFile(video, "mp4", "720p")
        RandomAccessFile(target, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES) }
        val file = OfflineVideoFile(
            target.toURI().toString(), "video/mp4", target.length(), "720p", video.dubbing, video.player,
        )
        OfflineDownloadRegistry(folder.root).upsert(video, file)
        offline.saveAnime(cacheAnimeDetails(100, 1).copy(title = "Saved title"), listOf(video))
        val repo = YummyAnimeRepository(
            api = YummyAnimeApi(interceptedTestClient { error("Unexpected network request") }),
            offlineStorage = offline,
            isNetworkAvailable = { false },
        )
        assertEquals(100L, repo.filterHistory(setOf(100L, 101L), "saved", BrowseFilters()).single().id)
        assertTrue(repo.filterHistory(setOf(101L), "saved", BrowseFilters()).isEmpty())
        assertTrue(repo.filterHistory(setOf(100L), "other", BrowseFilters()).isEmpty())
    }

    @Test
    fun playbackKeepsTheSelectedVoiceAndPlayingUrlAcrossMetadataRefresh() = runBlocking {
        val client = interceptedTestClient { error("Unexpected media request") }
        val site = SiteDomainResolver(client, listOf("https://site.test/"))
        val repo = YummyAnimeRepository(siteDomainResolver = site, videoStreamResolver = VideoStreamResolver(
            siteDomainResolver = site, client = client,
        ))
        val chosen = testVideo(5).copy(url = "https://media.test/episode-720p.mp4?ticket=first")
        val otherVoice = testVideo(6, dubbing = "Other").copy(url = "https://media.test/episode-1080p.mp4")
        val playback = repo.resolveBestPlaybackSource(
            listOf(chosen, otherVoice), PreferredQuality.Auto, emptyList(), waitForRuntimeSubtitles = false,
        )
        assertEquals(chosen, playback.video)
        assertEquals(chosen.url, playback.stream.url)
        assertEquals(720, playback.stream.maxVideoHeight)
        val pending = playback.copy(stream = playback.stream.copy(
            availableQualities = emptyList(), maxVideoHeight = null, playbackGeneration = 4L,
        ))
        val renewed = chosen.copy(url = chosen.url.replace("first", "renewed"))
        val refreshed = repo.resolvePlaybackMetadata(pending, listOf(otherVoice, renewed), PreferredQuality.Auto)
        assertEquals(chosen.url, refreshed.stream.url)
        assertEquals(4L, refreshed.stream.playbackGeneration)
        assertEquals(listOf(720), refreshed.stream.availableQualities.map { it.height })
    }

    @Test
    fun connectivityCheckBypassesTheLastKnownSiteAndRejectsFallbacks() = runBlocking {
        var reachable = false
        val client = interceptedTestClient { request ->
            requests += request
            request.fixtureResponse("", code = if (reachable) 204 else 404)
        }
        val origin = "https://site.test/"
        val domains = SiteDomainResolver(client, listOf(origin))
        domains.markAvailable(origin)
        val repo = YummyAnimeRepository(siteDomainResolver = domains)
        assertNull(repo.checkReachableSiteBaseUrl())
        reachable = true
        assertEquals(origin, repo.checkReachableSiteBaseUrl())
        assertEquals(listOf("HEAD", "HEAD"), requests.map { it.method })
    }

    @Test
    fun missingDownloadStorageFailsBeforeAnyResolutionOrProgress() = runBlocking {
        val video = testVideo(5)
        val repo = YummyAnimeRepository(videoStreamResolver = VideoStreamResolver(
            client = interceptedTestClient { error("Unexpected media request") },
        ))
        val failure = assertFailsWith<IllegalStateException> {
            repo.downloadVideo(cacheAnimeDetails(100, 1), listOf(video), video,
                onProgress = { _, _ -> error("Unexpected download progress") })
        }
        assertEquals("Offline storage is unavailable", failure.message)
    }

    @Test
    fun unreadableSavedCredentialsCannotAuthorizeDeletionOrRefresh() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        var locked = false
        val vault = SavedAccounts(InMemoryPlaybackPreferences(), auth, AuthTokenCipher { create ->
            if (locked && !create) throw KeyStoreException("Temporarily locked")
            key
        })
        auth.saveSession("viewer", viewer)
        assertTrue(vault.rememberCurrent(viewer.id))
        auth.clear()
        locked = true
        vault.forgetRejected(RejectedSession(viewer.id, "viewer"))
        assertEquals(listOf(viewer), vault.profiles())
        locked = false
        auth.saveSession("second", other)
        assertTrue(vault.rememberCurrent(other.id))
        assertTrue(auth.refreshToken("second", "rotated"))
        val switch = assertNotNull(vault.beginSwitch(viewer.id))
        locked = true
        assertTrue(vault.completeSwitch(switch, viewer))
        assertEquals(viewer, auth.readProfile())
        locked = false
        assertEquals("second", vault.beginSwitch(other.id)?.token)
    }

    @Test
    fun anUnreadableInboxIsIgnoredAndCanBeReplaced() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = AuthTokenCipher { key }
        auth.saveSession("viewer", viewer)
        val cache = ProfileNotificationCache(folder.root, auth, cipher) { 123L }
        cache.save(viewer.id, emptyList())
        val file = folder.root.listFiles()!!.single()
        file.writeText(cipher.encrypt("incomplete"))
        assertNull(cache.read(viewer.id))
        file.writeText("broken")
        assertNull(cache.read(viewer.id))
        cache.save(viewer.id, emptyList())
        assertEquals(CachedProfileNotifications(viewer.id, 123L, emptyList()), cache.read(viewer.id))
        assertFalse(file.readText().contains("profileId"))
    }
}
