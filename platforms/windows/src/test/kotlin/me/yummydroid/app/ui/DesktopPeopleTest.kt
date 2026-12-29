package me.yummydroid.app.ui

import me.yummydroid.app.data.PublicTitleLists

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class DesktopPeopleTest {
    private fun api(reply: (Request) -> Pair<Int, String>): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, payload) = reply(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("offline")
                .body("""{"response":$payload}""".toResponseBody()).build()
        }.build()
        return YummyAnimeApi(client)
    }

    @Test
    fun backRestoresTheSelectedDirectoryButDirectProfilesDismissToTheirCaller() {
        var dismissals = 0
        val directory = DesktopPeopleNavigation(viewer = 2, initialUserId = null)
        val requests = directory.page as PeopleRoute.Friends
        requests.list = FriendList.Requests
        directory.open(PeopleRoute.Profile(7))
        directory.open(PeopleRoute.Stats(7))
        directory.back { dismissals++ }
        assertEquals(7L, (directory.page as PeopleRoute.Profile).id)
        directory.back { dismissals++ }
        assertEquals(FriendList.Requests, (directory.page as PeopleRoute.Friends).list)
        assertEquals(0, dismissals)
        directory.back { dismissals++ }
        assertEquals(1, dismissals)
        val direct = DesktopPeopleNavigation(viewer = 2, initialUserId = 8)
        assertEquals(8L, (direct.page as PeopleRoute.Profile).id)
        direct.back { dismissals++ }
        assertEquals(2, dismissals)
        assertTrue(DesktopPeopleNavigation(null, null).page is PeopleRoute.Search)
    }

    @Test
    fun onlyFriendsArePublicAndPrivateTabsRequireOwnerAndSession() = runBlocking {
        val paths = mutableListOf<String>()
        val api = api { request ->
            assertEquals(if (paths.isEmpty()) null else "Bearer active", request.header("Authorization"))
            paths += request.url.encodedPath
            200 to """[{"id":7,"nickname":"Аня"},{"id":7},{"id":0}]"""
        }
        assertEquals("Аня", api.getFriends(8, null, FriendList.Friends, null).single().nickname)
        FriendList.entries.forEach { api.getFriends(2, 2, it, "active") }
        assertFailsWith<IllegalArgumentException> { api.getFriends(8, 2, FriendList.Requests, "active") }
        assertFailsWith<IllegalArgumentException> { api.getFriends(2, 2, FriendList.Following, " ") }
        assertFailsWith<IllegalArgumentException> { api.getFriends(2, null, FriendList.SentRequests, null) }
        assertEquals(
            listOf("/users/8/friends/friends", "/users/2/friends/friends", "/users/2/friends/requests",
                "/users/2/friends/sent-requests", "/users/2/friends/followers", "/users/2/friends/following"),
            paths,
        )
    }

    @Test
    fun relationshipReadsAndWritesNeverAssumeSuccessAfterDenialOrUnknownStatus() = runBlocking {
        val methods = mutableListOf<String>()
        var response = 200 to """{"status":"requests"}"""
        val api = api { request ->
            assertEquals("/users/2/friends/7", request.url.encodedPath)
            assertEquals("Bearer active", request.header("Authorization"))
            methods += request.method
            response
        }
        val incoming = friendActions(api.friendship(2, 7, "active"), banned = false)
        assertEquals("Принять заявку", russianText(checkNotNull(incoming.add)))
        assertEquals("Отклонить заявку", russianText(checkNotNull(incoming.remove)))
        response = 200 to "true"
        api.updateFriendship(2, 7, true, "active")
        response = 200 to "false"
        assertFailsWith<IllegalStateException> { api.updateFriendship(2, 7, false, "active") }
        response = 200 to """{"status":"unknown"}"""
        assertFailsWith<IllegalStateException> { api.friendship(2, 7, "active") }
        response = 403 to "null"
        assertFailsWith<ApiHttpException> { api.friendship(2, 7, "active") }
        response = 404 to "null"
        assertNull(api.friendship(2, 7, "active"))
        assertFailsWith<IllegalArgumentException> { api.updateFriendship(2, 2, true, "active") }
        assertFailsWith<IllegalArgumentException> { api.updateFriendship(2, 7, true, "") }
        assertEquals(listOf("GET", "PUT", "DELETE", "GET", "GET", "GET"), methods)
    }

    @Test
    fun blockedUsersCannotReceiveRequestsButCanBeRemoved() {
        for (relation in FriendList.entries + listOf(null)) {
            assertNull(friendActions(relation, banned = true).add)
        }
        assertEquals("Удалить из друзей", russianText(checkNotNull(friendActions(FriendList.Friends, true).remove)))
        assertEquals("Отписаться", russianText(checkNotNull(friendActions(FriendList.Following, false).remove)))
        assertEquals("Отменить заявку", russianText(checkNotNull(friendActions(FriendList.SentRequests, false).remove)))
        assertEquals("Добавить в друзья", russianText(checkNotNull(friendActions(FriendList.Followers, false).add)))
        assertNull(friendActions(null, false).remove)
    }

    @Test
    fun watchStatsDistinguishPrivateFromEmptyAndUseTheViewersTokenWhenAvailable() = runBlocking {
        val api = api { request ->
            when (request.url.encodedPath) {
                "/users/8/stats/genres" -> {
                    assertNull(request.header("Authorization"))
                    403 to "null"
                }
                "/users/8/stats/types-v2" -> 200 to "[]"
                "/users/8/stats/lists" -> {
                    assertEquals("Bearer active", request.header("Authorization"))
                    200 to """[{"list":{"title":"Смотрю"},"count":3,"seconds":3800}]"""
                }
                else -> throw AssertionError("Unexpected endpoint")
            }
        }
        assertNull(api.getUserWatchStats(8, WatchStatGroup.Genres, null))
        assertEquals(emptyList(), api.getUserWatchStats(8, WatchStatGroup.Formats, null))
        assertEquals(listOf(UserWatchStat("Смотрю", 3800)), api.getUserWatchStats(8, WatchStatGroup.ListTimes, "active"))
    }

    @Test
    fun publicListsRetainServerOrderAndPageOnlyTheRequestedTitles() = runBlocking {
        val ids = (1L..25L).toList()
        val batches = mutableListOf<List<Long>>()
        val api = api { request ->
            assertNull(request.header("Authorization"))
            when (request.url.encodedPath) {
                "/users/8/lists" -> 200 to ids.joinToString(prefix = "[", postfix = "]") {
                    """{"anime_id":$it,"user":{"list":{"list":{"id":0}}}}"""
                }
                "/anime" -> {
                    val batch = request.url.queryParameterValues("ids").map { requireNotNull(it).toLong() }
                    batches += batch
                    200 to batch.reversed().joinToString(prefix = "[", postfix = "]") {
                        """{"anime_id":$it,"title":"Аниме $it"}"""
                    }
                }
                else -> throw AssertionError("Unexpected endpoint")
            }
        }
        val list = api.getUserAnimeMarks(8, "").filterValues { it.list == UserAnimeListMark.Watching }.keys.toList()
        val feed = PublicTitleLists(api, null).peopleTitles(list)
        feed.load()
        assertEquals(24, feed.nextOffset)
        feed.load()
        assertFalse(feed.failed)
        assertEquals(ids, feed.rows.map { it.id })
        assertNull(feed.nextOffset)
        PublicTitleLists(api, null).peopleTitles(emptyList()).load()
        assertEquals(listOf(ids.take(24), ids.takeLast(1)), batches)
        val invalid = this@DesktopPeopleTest.api { 200 to """[{"anime_id":89,"title":"Чужой тайтл"}]""" }
            .let { PublicTitleLists(it, null).peopleTitles(ids) }
        invalid.load()
        assertTrue(invalid.failed)
        assertTrue(invalid.rows.isEmpty())
    }
}
