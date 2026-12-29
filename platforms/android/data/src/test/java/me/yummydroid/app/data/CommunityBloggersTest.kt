package me.yummydroid.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommunityBloggersTest {
    @Test
    fun guestCatalogAdvancesByServerRowsAndDeduplicatesAuthors() = runBlocking {
        val requests = mutableListOf<Request>()
        val repository = repository(session()) { request ->
            requests += request
            val rows = (1..20).joinToString { """{"id":${it / 2},"nickname":"<b>Author</b>"}""" }
            """{"response":{"bloggers":[$rows],"categories":[]}}"""
        }
        val page = repository.getBloggers(profileId = null, offset = 40)

        val request = requests.single()
        assertEquals("/bloggers", request.url.encodedPath)
        assertEquals("40", request.url.queryParameter("offset"))
        assertEquals("20", request.url.queryParameter("limit"))
        assertNull(request.header("Authorization"))
        assertEquals((1L..10L).toList(), page.entries.map { it.id })
        assertEquals("Author", page.entries.first().name)
        assertEquals(60, page.nextOffset)
    }

    @Test
    fun catalogUsesTheActiveProfileAndReturnsServerSubscriptionCounts() = runBlocking {
        val requests = mutableListOf<Request>()
        val repository = repository(session()) { request ->
            requests += request
            when (request.method) {
                "GET" -> """{"response":{"bloggers":[{"id":7,"nickname":"Name","about":"a<br>b",
                    "avatars":{"big":"//img.example/avatar.webp"},"subscriptions":31,"videos_count":3,
                    "is_subscribed":true}]}}"""
                "DELETE" -> """{"response":{"subscriptions":29}}"""
                else -> """{"response":{"subscriptions":32}}"""
            }
        }
        val page = repository.getBloggers(profileId = 42)
        assertNull(page.nextOffset)
        assertEquals(
            Blogger(7, "Name", "a\nb", "https://img.example/avatar.webp", 3, 31, true),
            page.entries.single(),
        )
        assertEquals(29L, repository.setBloggerSubscription(42, 7, subscribe = false))
        assertEquals(32L, repository.setBloggerSubscription(42, 7, subscribe = true))
        assertEquals(listOf("GET", "DELETE", "PUT"), requests.map { it.method })
        assertTrue(requests.drop(1).all { it.url.encodedPath == "/bloggers/7/subscribe" })
        assertTrue(requests.all { it.header("Authorization") == "Bearer account-token" })
    }

    @Test
    fun videoPageMapsDescriptionsAndOnlyExposesSupportedPublicWatchLinks() = runBlocking {
        val requests = mutableListOf<Request>()
        val repository = repository { request ->
            requests += request
            """{"response":[
                {"id":5,"title":"Video &amp; more","has_spoiler":true,"views":512,
                 "publish_date":12345,"category":{"title":"AMV"},
                 "descriptions":{"big":"<b>Details</b>","small":"Preview"},
                 "previews":{"small":"//img.example/preview.webp"},
                 "iframe_url":"//www.youtube.com/embed/abcdefghijk?autoplay=1"},
                {"id":6,"iframe_url":"intent://watch","descriptions":{"small":"Short"}},
                {"id":7,"iframe_url":"https://www.youtube.com.example/embed/abcdefghijk"}
            ]}"""
        }
        val page = repository.getBloggerVideos(74, offset = 20)
        val request = requests.single()
        assertEquals("/bloggers/videos", request.url.encodedPath)
        assertEquals("74", request.url.queryParameter("blogger_id"))
        assertEquals("20", request.url.queryParameter("offset"))
        assertNull(page.nextOffset)
        assertEquals(
            BloggerVideo(
                5, "Video & more", "AMV", "Details", "https://img.example/preview.webp",
                "YouTube", "https://www.youtube.com/watch?v=abcdefghijk", true, 12345, 512,
            ),
            page.entries.first(),
        )
        assertEquals("Short", page.entries[1].description)
        assertTrue(page.entries.drop(1).all { it.watchUrl == null })
    }

    @Test
    fun titleVideosArePagedAndUseOnlyTheSelectedViewerForPersonalReactions() = runBlocking {
        val requests = mutableListOf<Request>()
        val repository = repository(session()) { request ->
            requests += request
            val entries = (1..20).joinToString { id ->
                """{"id":$id,"creator":{"nickname":"<b>Creator</b>"},"likes":{"likes":15,"dislikes":2,"vote":-1}}"""
            }
            """{"response":[$entries]}"""
        }
        val page = repository.getAnimeBloggerVideos(19, offset = 20, profileId = 42)
        val request = requests.single()
        assertEquals("GET", request.method)
        assertEquals("/anime/19/bloggervideos", request.url.encodedPath)
        assertEquals("20", request.url.queryParameter("limit"))
        assertEquals("20", request.url.queryParameter("offset"))
        assertNull(request.url.queryParameter("blogger_id"))
        assertEquals("Bearer account-token", request.header("Authorization"))
        assertEquals(40, page.nextOffset)
        assertEquals("Creator", page.entries.first().creator)
        assertEquals(ReadingVotes(15, 2, -1), page.entries.first().votes)
        repository.getBloggerVideos(5, profileId = 42)
        assertEquals("Bearer account-token", requests.last().header("Authorization"))
        repository.getAnimeBloggerVideos(19)
        assertNull(requests.last().header("Authorization"))
    }

    @Test
    fun likesAndDislikesSendStringActionsAndRemovalUsesDeleteWithNoAdditionalFetch() = runBlocking {
        val requests = mutableListOf<Request>()
        val repository = repository(session()) { request ->
            requests += request
            when (requests.size) {
                1 -> """{"response":{"likes":50,"dislikes":7,"vote":1}}"""
                2 -> """{"response":{"likes":49,"dislikes":8,"vote":-1}}"""
                else -> """{"response":{"likes":49,"dislikes":7,"vote":0}}"""
            }
        }
        assertEquals(ReadingVotes(50, 7, 1), repository.voteBloggerVideo(42, 37, 1))
        assertEquals(ReadingVotes(49, 8, -1), repository.voteBloggerVideo(42, 37, -1))
        assertEquals(ReadingVotes(49, 7), repository.voteBloggerVideo(42, 37, 0))
        assertEquals(listOf("PUT", "PUT", "DELETE"), requests.map { it.method })
        assertTrue(requests.all { it.url.encodedPath == "/bloggers/videos/37/vote" })
        assertTrue(requests.all { it.header("Authorization") == "Bearer account-token" })
        assertEquals(
            listOf("""{"action":"1"}""", """{"action":"-1"}""", ""),
            requests.map { request -> Buffer().also { request.body?.writeTo(it) }.readUtf8() },
        )
    }

    @Test
    fun votesRejectBadActionsAndDiscardResultsAfterAnAccountSwitch() = runBlocking {
        val auth = session()
        var calls = 0
        val repository = repository(auth) {
            calls++
            auth.saveSession("other-token", UserProfile(99, "Other", ""))
            """{"response":{"likes":1,"dislikes":0,"vote":1}}"""
        }
        assertFailsWith<IllegalArgumentException> { repository.voteBloggerVideo(42, 37, 2) }
        assertFailsWith<IllegalArgumentException> { repository.voteBloggerVideo(42, 0, 1) }
        assertFailsWith<IllegalArgumentException> { repository.getAnimeBloggerVideos(0) }
        assertFailsWith<IllegalStateException> { repository.voteBloggerVideo(99, 37, 1) }
        assertFailsWith<IllegalStateException> { repository.getAnimeBloggerVideos(19, profileId = 99) }
        assertEquals(0, calls)
        assertFailsWith<IllegalStateException> { repository.voteBloggerVideo(42, 37, 1) }
        assertEquals(1, calls)
    }

    @Test
    fun wrongProfileCannotReadPersonalizedDataOrChangeSubscriptions() = runBlocking {
        val auth = session()
        var requests = 0
        val repository = repository(auth) {
            requests++
            auth.saveSession("other-token", UserProfile(99, "Other", ""))
            """{"response":{"subscriptions":123}}"""
        }
        assertFailsWith<IllegalStateException> { repository.getBloggers(profileId = 99) }
        assertFailsWith<IllegalStateException> { repository.setBloggerSubscription(99, 7, true) }
        assertFailsWith<IllegalArgumentException> { repository.getBloggerVideos(0) }
        assertFailsWith<IllegalArgumentException> { repository.getBloggers(profileId = null, offset = -1) }
        assertEquals(0, requests)
        assertFailsWith<IllegalStateException> { repository.setBloggerSubscription(42, 7, true) }
        assertEquals(1, requests)
    }

    private fun session() = AuthStorage(InMemoryPlaybackPreferences()).apply {
        saveSession("account-token", UserProfile(42, "Guest", ""))
    }

    private fun repository(auth: AuthStorage? = null, response: (Request) -> String): YummyAnimeRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response(chain.request()).toResponseBody()).build()
        }.build()
        return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth)
    }
}
