package me.yummydroid.app.data

import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class CommunityPeopleTest {
    @Test
    fun guestApiUsesTheSelectedLanguageAndRejectsMismatchedProfiles() = runBlocking {
        val person = """{"id":42,"nickname":"Ira"}"""
        val api = api { request ->
            assertNull(request.header("Authorization"))
            when (request.url.encodedPath) {
                "/users" -> {
                    assertEquals("en", request.header("Lang"))
                    assertEquals("0", request.url.queryParameter("offset"))
                    200 to """{"response":{"items":[$person]}}"""
                }
                "/users/id42", "/users/id43" -> {
                    assertEquals("uk", request.header("Lang"))
                    200 to """{"response":$person}"""
                }
                else -> error("Unexpected URL ${request.url}")
            }
        }
        api.updateContentLanguage(ContentLanguage.English)
        val user = api.searchPeople("Ira").users.single()
        api.updateContentLanguage(ContentLanguage.Ukrainian)
        assertEquals(user, api.getPublicProfile(42))
        assertNull(user.watchSeconds)
        assertNull(user.recentEpisodes)
        assertNull(user.watchActivity())
        assertEquals(emptyList(), user.watchByFormat)
        assertFailsWith<IllegalStateException> { api.getPublicProfile(43) }
        assertFailsWith<IllegalArgumentException> { api.getPublicProfile(0) }
        Unit
    }

    @Test
    fun nicknameQueryIsEncodedAndOffsetsCountRawRows() = runBlocking {
        val offsets = mutableListOf<Int>()
        val repository = repository { request ->
            assertNull(request.header("Authorization"))
            assertEquals("/users", request.url.encodedPath)
            assertEquals("Ира+&", request.url.queryParameter("nickname"))
            assertEquals("a_z", request.url.queryParameter("order_by"))
            assertEquals("24", request.url.queryParameter("limit"))
            val offset = request.url.queryParameter("offset")!!.toInt()
            offsets += offset
            val ids = if (offset == 0) (0..22).toList() + 22 else listOf(23)
            val rows = ids.joinToString(",") { """{"id":$it,"nickname":"Ира $it"}""" }
            200 to """{"response":{"items":[$rows]}}"""
        }
        assertEquals(emptyList(), repository.searchPeople(" ").users)
        val first = repository.searchPeople("  Ира+& ")
        assertEquals((1L..22L).toList(), first.users.map { it.id })
        assertEquals(24, first.nextOffset)
        val last = repository.searchPeople("Ира+&", requireNotNull(first.nextOffset))
        assertEquals(23L, last.users.single().id)
        assertNull(last.nextOffset)
        assertEquals(listOf(0, 24), offsets)
    }

    @Test
    fun publicProfileUsesIdRouteAndMapsWatchStatsWithoutAuthentication() = runBlocking {
        val repository = repository { request ->
            assertEquals("/users/id42", request.url.encodedPath)
            assertNull(request.header("Authorization"))
            200 to """{"response":{"id":42,"nickname":"A","avatars":{"big":null,"full":"//img.example.test/a.webp"},
                "last_online":1200,"register_date":500,"about":"<b>Hi</b><br />A &amp; B","days_online":12,
                "watches":{"sum":[{"spent_time":125},{"spent_time":3600}],"history":[{"ep_count":2},{"ep_count":4}]}}}"""
        }
        val user = repository.getPublicProfile(42)
        assertEquals("A", user.nickname)
        assertEquals("https://img.example.test/a.webp", user.avatarUrl)
        assertEquals("Hi\nA & B", user.about)
        assertEquals(1200L, user.lastOnline)
        assertEquals(500L, user.registered)
        assertEquals(12, user.daysOnline)
        assertEquals(3725L, user.watchSeconds)
        assertEquals(6L, user.recentEpisodes)
        assertEquals(emptyList(), user.watchByFormat)
        assertNull(user.watchActivity())
    }

    @Test
    fun profileKeepsWatchTimeByFormatAndDatedActivitySeparateFromAggregates() = runBlocking {
        val repository = repository {
            200 to """{"response":{"id":42,"watches":{
                "sum":[{"shortname":"OVA","spent_time":135},{"name":"<b>Movie</b>","spent_time":3600},
                    {"name":"Movie","spent_time":7200},{"name":"TV","spent_time":-3},{"spent_time":10}],
                "history":[{"when":1704067200,"ep_count":2,"duration":2700},
                    {"when":1704153600,"ep_count":-5,"duration":-10},{"ep_count":4}]}}}"""
        }
        val user = repository.getPublicProfile(42)
        assertEquals(10945L, user.watchSeconds)
        assertEquals(listOf(UserWatchStat("Movie", 10800), UserWatchStat("OVA", 135)), user.watchByFormat)
        assertEquals(6L, user.recentEpisodes)
        assertEquals(listOf(UserWatchDay(1704067200, 2, 2700), UserWatchDay(1704153600, 0, 0)), user.watchDays)
    }

    @Test
    fun activityUsesLocalCalendarDaysAndCombinesRowsWithoutChangingTheOnlineStreak() = runBlocking {
        val today = LocalDate.of(2026, 3, 10)
        val zone = ZoneId.of("America/New_York")
        fun day(ago: Long) = today.minusDays(ago).atStartOfDay(zone).toEpochSecond()
        val user = repository {
            200 to """{"response":{"id":42,"days_online":95,"watches":{"history":[
                {"when":${day(1)},"ep_count":1,"duration":25},
                {"when":${day(2)},"duration":40},
                {"when":${day(1) + 3600},"ep_count":3,"duration":75},
                {"when":${day(4)},"ep_count":2},
                {"when":${day(-1)},"ep_count":10},
                {"when":${day(70)},"ep_count":5}
            ]}}}"""
        }.getPublicProfile(42)
        val activity = requireNotNull(user.watchActivity(today, zone))
        assertEquals(70, activity.days.size)
        assertEquals(today.minusDays(69), activity.days.first().date)
        assertEquals(WatchActivityDay(today, 0, 0), activity.days.last())
        assertEquals(WatchActivityDay(today.minusDays(1), 4, 100), activity.days[68])
        assertEquals(6L, activity.days.sumOf { it.episodes })
        assertEquals(WatchActivityDay(today.minusDays(2), 0, 40), activity.days[67])
        assertEquals(95, user.daysOnline)
    }

    @Test
    fun activityLimitsTheDisplayToSeventyDaysAndPreservesTheFullHistoryTotal() = runBlocking {
        val today = LocalDate.of(2026, 12, 26)
        val zone = ZoneId.of("UTC")
        val rows = (0L..72L).joinToString(",") { ago ->
            """{"when":${today.minusDays(ago).atStartOfDay(zone).toEpochSecond()},"ep_count":1}"""
        }
        val user = repository {
            200 to """{"response":{"id":42,"watches":{"history":[$rows]}}}"""
        }.getPublicProfile(42)
        val activity = requireNotNull(user.watchActivity(today, zone))
        assertEquals(73L, user.recentEpisodes)
        assertNull(user.daysOnline)
        assertEquals(70L, activity.days.sumOf { it.episodes })
    }

    @Test
    fun watchStatisticsUseOnlyTheSelectedBreakdownAndKeepCountsSeparateFromTime() = runBlocking {
        val requests = mutableListOf<String>()
        val repository = repository { request ->
            assertNull(request.header("Authorization"))
            requests += request.url.encodedPath
            val rows = when (request.url.encodedPath) {
                "/users/7/stats/genres" -> """[{"title":"Comedy","count":4},{"title":"<b>Drama</b>","count":12},
                    {"title":"","count":20},{"title":"Mystery","count":-3}]"""
                "/users/7/stats/ratings" -> """[{"rating":8,"count":23},{"rating":10,"count":9},
                    {"rating":0,"count":20},{"rating":5,"count":0}]"""
                "/users/7/stats/types-v2" -> """[{"type":{"name":"Movie"},"count":333260},
                    {"type":{"shortname":"TV"},"count":8203297},{"type":{"shortname":"ONA"},"count":4294967305}]"""
                "/users/7/stats/lists" -> """[{"list":{"title":"Completed"},"seconds":7265}]"""
                else -> error("Unexpected endpoint")
            }
            200 to """{"response":$rows}"""
        }
        assertEquals(
            listOf(UserWatchStat("Drama", 12), UserWatchStat("Comedy", 4)),
            repository.getUserWatchStats(7, null, WatchStatGroup.Genres),
        )
        assertEquals(listOf("/users/7/stats/genres"), requests)
        assertEquals(
            listOf(UserWatchStat("10/10", 9), UserWatchStat("8/10", 23)),
            repository.getUserWatchStats(7, null, WatchStatGroup.Ratings),
        )
        assertEquals(
            listOf(UserWatchStat("ONA", 4_294_967_305), UserWatchStat("TV", 8_203_297), UserWatchStat("Movie", 333_260)),
            repository.getUserWatchStats(7, null, WatchStatGroup.Formats),
        )
        assertEquals(
            listOf(UserWatchStat("Completed", 7265)),
            repository.getUserWatchStats(7, null, WatchStatGroup.ListTimes),
        )
    }

    @Test
    fun statisticsRespectPrivacyAndRejectResultsFromAChangedSession() = runBlocking {
        val auth = session()
        var status = 403
        val repository = repository(auth) { request ->
            assertEquals("Bearer token", request.header("Authorization"))
            if (status == 200) auth.saveSession("other", UserProfile(2, "B", ""))
            status to """{"response":[{"rating":8,"count":5}]}"""
        }
        assertNull(repository.getUserWatchStats(7, 1, WatchStatGroup.Ratings))
        status = 503
        assertFailsWith<ApiHttpException> { repository.getUserWatchStats(7, 1, WatchStatGroup.Ratings) }
        status = 200
        assertFailsWith<IllegalStateException> { repository.getUserWatchStats(7, 1, WatchStatGroup.Ratings) }
        Unit
    }

    @Test
    fun onlyFriendsArePublicAndPrivateListsAreBoundToTheViewer() = runBlocking {
        val paths = mutableListOf<String>()
        val repository = repository(session()) { request ->
            paths += request.url.encodedPath
            val expected = if (paths.size == 1) null else "Bearer token"
            assertEquals(expected, request.header("Authorization"))
            200 to """{"response":[{"id":7,"nickname":"F","friend_status":"friends"}]}"""
        }
        assertEquals(7L, repository.getFriends(4, null).single().id)
        for (list in FriendList.entries) repository.getFriends(1, 1, list)
        assertFailsWith<IllegalArgumentException> { repository.getFriends(4, 1, FriendList.Requests) }
        assertFailsWith<IllegalStateException> { repository.getFriends(4, 4, FriendList.Requests) }
        assertEquals(
            listOf("/users/4/friends/friends", "/users/1/friends/friends", "/users/1/friends/requests",
                "/users/1/friends/sent-requests", "/users/1/friends/followers", "/users/1/friends/following"),
            paths,
        )
    }

    @Test
    fun friendshipActionsRequirePositiveAcknowledgementAndTheRightAccount() = runBlocking {
        val methods = mutableListOf<String>()
        val auth = session()
        val repository = repository(auth) { request ->
            methods += request.method
            assertEquals("/users/1/friends/7", request.url.encodedPath)
            assertEquals("Bearer token", request.header("Authorization"))
            when (methods.size) {
                1 -> 200 to """{"response":{"status":"requests"}}"""
                2 -> 200 to """{"response":true}"""
                3 -> 200 to """{"response":{"status":"friends"}}"""
                4 -> 200 to """{"response":false}"""
                else -> 200 to """{"response":true}"""
            }
        }
        assertEquals(FriendList.Requests, repository.friendship(1, 7))
        repository.updateFriendship(1, 7, add = true)
        assertEquals(FriendList.Friends, repository.friendship(1, 7))
        assertFailsWith<IllegalStateException> { repository.updateFriendship(1, 7, add = false) }
        repository.updateFriendship(1, 7, add = false)
        assertFailsWith<IllegalArgumentException> { repository.updateFriendship(1, 1, add = true) }
        auth.saveSession("other", UserProfile(2, "B", ""))
        assertFailsWith<IllegalStateException> { repository.updateFriendship(1, 7, add = true) }
        assertEquals(listOf("GET", "PUT", "GET", "DELETE", "DELETE"), methods)
    }

    @Test
    fun failedStatusChecksDoNotEnableFriendRequestsAndOldSessionsCannotPublishLists() = runBlocking {
        val auth = session()
        var response = 404 to "{}"
        val repository = repository(auth) { response }
        assertNull(repository.friendship(1, 7))
        response = 200 to """{"response":{"status":null}}"""
        assertNull(repository.friendship(1, 7))
        response = 200 to """{"response":{"status":"unknown"}}"""
        assertFailsWith<IllegalStateException> { repository.friendship(1, 7) }
        response = 403 to "{}"
        assertEquals(403, assertFailsWith<ApiHttpException> { repository.friendship(1, 7) }.statusCode)
        val switching = repository(auth) {
            auth.saveSession("other", UserProfile(2, "B", ""))
            200 to """{"response":[{"id":7}]}"""
        }
        assertFailsWith<IllegalStateException> { switching.getFriends(1, 1, FriendList.Requests) }
        Unit
    }

    private fun session() = AuthStorage(InMemoryPlaybackPreferences()).apply {
        saveSession("token", UserProfile(1, "A", ""))
    }

    private fun repository(auth: AuthStorage? = null, respond: (Request) -> Pair<Int, String>) =
        YummyAnimeRepository(api = api(respond), authStorage = auth)

    private fun api(respond: (Request) -> Pair<Int, String>): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val (code, body) = respond(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .body(body.toResponseBody()).build()
        }.build()
        return YummyAnimeApi(client)
    }
}
