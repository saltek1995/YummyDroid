package me.yummydroid.app.ui

import java.io.IOException
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.BloggerVideo
import me.yummydroid.app.data.ReadingVotes
import me.yummydroid.app.data.getAnimeBloggerVideos
import me.yummydroid.app.data.getBloggerVideos
import me.yummydroid.app.data.getBloggers
import me.yummydroid.app.data.publicWatchUrl
import me.yummydroid.app.data.setBloggerSubscription
import me.yummydroid.app.data.voteBloggerVideo
import okio.Buffer

class DesktopBloggersTest {
    @Test
    fun guestCanPageRetryAndReturnToTheSameListWithoutWriting() = runBlocking {
        val offsets = mutableListOf<String?>()
        val api = offlineCommunityApi { request ->
            assertNull(request.header("Authorization"))
            assertEquals("GET", request.method)
            assertEquals("20", request.url.queryParameter("limit"))
            when (request.url.encodedPath) {
                "/bloggers" -> {
                    offsets += request.url.queryParameter("offset")
                    when (offsets.size) {
                        1 -> (1..20).joinToString(prefix = """{"bloggers":[""", postfix = "]}") { """{"id":7}""" }
                        2 -> throw IOException()
                        else -> """{"bloggers":[{"id":7},{"id":11,"nickname":"<b>Автор</b>"}]}"""
                    }
                }
                "/bloggers/videos" -> {
                    assertEquals("11", request.url.queryParameter("blogger_id"))
                    """[{"id":1,"iframe_url":"intent://watch"},{"id":2,"iframe_url":"//youtu.be/abcdefghijk"}]"""
                }
                else -> throw AssertionError(request.url)
            }
        }
        val session = DesktopBloggerSession(api, "stale-token", viewerId = null)
        val state = session.state
        assertFalse(state.signedIn)
        state.catalog.load()
        assertEquals(20, state.catalog.nextOffset)
        state.catalog.load()
        assertTrue(state.catalog.failed)
        assertEquals(7L, state.catalog.rows.single().id)
        state.catalog.load()
        assertFalse(state.catalog.failed)
        assertNull(state.catalog.nextOffset)
        assertEquals(listOf<String?>("0", "20", "20"), offsets.toList())
        state.selectAuthor(11)
        assertEquals("Автор", state.author?.name)
        state.toggleSubscription()
        val videos = assertNotNull(state.videos)
        videos.load()
        state.selectVideo(1)
        val launched = mutableListOf<URI>()
        state.watch { launched += it }
        assertTrue(launched.isEmpty())
        state.back { error("Should return to the author") }
        assertEquals(videos, state.videos)
        state.selectVideo(2)
        assertNull(session.voting(assertNotNull(state.video)))
        state.watch { launched += it }
        assertEquals("https://www.youtube.com/watch?v=abcdefghijk", launched.single().toString())
        state.back { error("Should return to the author") }
        state.back { error("Should return to the catalog") }
        assertNull(state.videos)
        assertEquals(listOf(7L, 11L), state.catalog.rows.map { it.id })
    }

    @Test
    fun subscriptionsAndVotesUseOnlyConfirmedTotalsAndCanBeRemoved() = runBlocking {
        val writes = mutableListOf<String>()
        val api = offlineCommunityApi { request ->
            assertEquals("Bearer session", request.header("Authorization"))
            if (request.method != "GET") writes += request.method
            when (request.url.encodedPath) {
                "/bloggers" -> """{"bloggers":[{"id":3,"subscriptions":7}]}"""
                "/bloggers/3/subscribe" -> when (writes.size) {
                    1 -> """{"subscriptions":-1}"""
                    2 -> """{"subscriptions":19}"""
                    else -> """{"subscriptions":17}"""
                }
                "/bloggers/videos" -> """[{"id":8,"likes":{"likes":4,"dislikes":2,"vote":1}}]"""
                "/bloggers/videos/8/vote" -> if (request.method == "DELETE") {
                    """{"likes":5,"dislikes":2,"vote":0}"""
                } else {
                    val json = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
                    assertEquals("""{"action":"-1"}""", json)
                    """{"likes":6,"dislikes":3,"vote":-1}"""
                }
                else -> throw AssertionError(request.url)
            }
        }
        val session = DesktopBloggerSession(api, "session", viewerId = 42)
        val state = session.state
        state.catalog.load()
        state.selectAuthor(3)
        state.toggleSubscription()
        assertNotNull(state.failure)
        assertFalse(state.busy)
        assertEquals(7L, state.author?.subscribers)
        state.toggleSubscription()
        assertNull(state.failure)
        assertTrue(assertNotNull(state.author).subscribed)
        assertEquals(19L, state.author?.subscribers)
        state.toggleSubscription()
        assertFalse(state.catalog.rows.single().subscribed)
        assertEquals(17L, state.catalog.rows.single().subscribers)
        assertNotNull(state.videos).load()
        state.selectVideo(8)
        suspend fun vote(direction: Int) {
            val video = assertNotNull(state.video)
            val voting = assertNotNull(session.voting(video))
            state.confirmVote(video.id, assertNotNull(voting.vote(direction)))
        }
        vote(1)
        assertEquals(ReadingVotes(5, 2, 0), state.video?.votes)
        vote(-1)
        assertEquals(ReadingVotes(6, 3, -1), state.video?.votes)
        assertEquals(listOf("PUT", "PUT", "DELETE", "DELETE", "PUT"), writes)
    }

    @Test
    fun titleVideosRebuildPublicLinksAndNeverLaunchArbitraryUris() = runBlocking {
        val api = offlineCommunityApi { request ->
            assertEquals("/anime/19/bloggervideos", request.url.encodedPath)
            assertNull(request.url.queryParameter("blogger_id"))
            assertEquals("Bearer session", request.header("Authorization"))
            """[
                {"id":5,"iframe_url":"//vk.com/video_ext.php?oid=-123&id=7&hash=private"},
                {"id":6,"iframe_url":"https://rutube.ru/play/embed/0123456789abcdef0123456789abcdef/"},
                {"id":7,"iframe_url":"https://www.youtube.com.example/embed/abcdefghijk"}
            ]"""
        }
        val state = DesktopBloggerSession(api, "session", 42, animeId = 19).state
        val videos = assertNotNull(state.videos)
        videos.load()
        assertEquals("https://rutube.ru/video/0123456789abcdef0123456789abcdef/", videos.rows[1].publicWatchUrl())
        assertNull(videos.rows[2].publicWatchUrl())
        state.selectVideo(5)
        val video = assertNotNull(state.video)
        assertEquals("https://vkvideo.ru/video-123_7", video.publicWatchUrl())
        state.watch { throw IOException() }
        assertNotNull(state.failure)
        assertFalse(state.busy)
        suspend fun assertRejected(tampered: BloggerVideo) {
            videos.upsert(tampered)
            state.watch { throw AssertionError("Unexpected launch of $tampered") }
        }
        assertRejected(video.copy(watchUrl = "file:///C:/Windows/"))
        assertRejected(video.copy(watchUrl = "https://vkvideo.ru@invalid.example/video-123_7"))
        assertRejected(video.copy(watchUrl = "https://vkvideo.ru:8888/video-123_7"))
        assertRejected(video.copy(service = "YouTube"))
        state.back { error("Should return to title videos") }
        var closed = false
        state.back { closed = true }
        assertTrue(closed)
    }

    @Test
    fun invalidRequestsAreRejectedBeforeTransport() = runBlocking {
        val api = offlineCommunityApi { throw AssertionError("Unexpected network request") }
        assertFailsWith<IllegalArgumentException> { api.getBloggers(null, -1) }
        assertFailsWith<IllegalArgumentException> { api.getBloggerVideos(0) }
        assertFailsWith<IllegalArgumentException> { api.getAnimeBloggerVideos(0) }
        assertFailsWith<IllegalArgumentException> { api.setBloggerSubscription("", 7, true) }
        assertFailsWith<IllegalArgumentException> { api.setBloggerSubscription("token", 0, true) }
        assertFailsWith<IllegalArgumentException> { api.voteBloggerVideo(" ", 7, 1) }
        assertFailsWith<IllegalArgumentException> { api.voteBloggerVideo("token", 7, 2) }
        assertFailsWith<IllegalArgumentException> { api.voteBloggerVideo("token", -1, 0) }
        Unit
    }
}
