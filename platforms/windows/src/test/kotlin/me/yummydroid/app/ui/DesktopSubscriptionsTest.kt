package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.profileVoiceTitle
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class DesktopSubscriptionsTest {
    private fun inbox(reply: (String) -> String): DesktopSubscriptionInbox {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer session", request.header("Authorization"))
            val payload = reply("${request.method} ${request.url.encodedPath}")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$payload}""".toResponseBody()).build()
        }.build()
        return DesktopSubscriptionInbox(YummyAnimeApi(client), "session", 18)
    }

    @Test
    fun searchCombinesTitleVoiceAndPlayerAndKeepsSubtitlesSeparate() {
        val dub = VideoSubscription(7, "Полёт", "", "Player Kodik", "Dubbing Studio")
        val sub = dub.copy(dubbing = "Субтитры Studio")
        val other = dub.copy(animeId = 8, title = "Ветер")
        val rows = listOf(sub, other, dub)
        val groups = rows.subscriptionGroups("", SubscriptionTrack.All)
        assertEquals(listOf(8L, 7L), groups.map { it.first().animeId })
        assertEquals(listOf(dub, sub), groups.last())
        assertEquals(listOf(dub), rows.subscriptionGroups(" ПОЛЕТ  studio kodik ", SubscriptionTrack.Dub).single())
        assertEquals(listOf(sub), rows.subscriptionGroups("studio", SubscriptionTrack.Subtitles).single())
        assertTrue(rows.subscriptionGroups("Ветер", SubscriptionTrack.Subtitles).isEmpty())
    }

    @Test
    fun serverIdsStayDistinctAndOnlyConfirmedDeletesRemoveTheirRow() = runBlocking {
        var deletes = 0
        val inbox = inbox { path ->
            when (path) {
                "GET /users/18/lists/6" -> """[{"anime_id":7,"title":"Аниме","subs":[
                    {"subscription_id":11,"player":"Kodik","dubbing":"Studio"},
                    {"subscription_id":11,"player":"Kodik","dubbing":"Studio"},
                    {"subscription_id":12,"player":"Kodik","dubbing":"Studio"}]}]"""
                "DELETE /anime/7/subscriptions/11" -> if (++deletes == 1) """{"deleted":0}""" else """{"deleted":1}"""
                else -> error("Unexpected request $path")
            }
        }
        inbox.refresh()
        val rows = assertNotNull(inbox.rows)
        assertEquals(listOf(11L, 12L), rows.map { it.subscriptionId })
        inbox.unsubscribe(rows.first())
        assertEquals(rows, inbox.rows)
        assertTrue(assertNotNull(inbox.feedback).contains("Не удалось"))
        inbox.unsubscribe(rows.first())
        assertEquals(12L, inbox.rows?.single()?.subscriptionId)
        assertTrue(assertNotNull(inbox.feedback).contains("Подписка отменена"))
        inbox.unsubscribe(rows.first())
        assertEquals(2, deletes)
        assertFalse(inbox.busy)
    }

    @Test
    fun playerOnlyEntriesResolveOncePerAnimeAndUseTheSelectedSubscribedVoice() = runBlocking {
        val paths = mutableListOf<String>()
        val inbox = inbox { path ->
            paths += path
            when (path) {
                "GET /users/18/lists/6" -> """[{"anime_id":7,"subs":[{"player_id":3},{"player_id":3}]}]"""
                "GET /anime/7" -> """{"anime_id":7,"videos":[
                    {"video_id":4,"subscribed":true,"data":{"player_id":3,"dubbing":"Studio"}},
                    {"video_id":5,"subscribed":true,"data":{"player_id":3,"dubbing":"AniDub"}},
                    {"video_id":6,"subscribed":false,"data":{"player_id":3,"dubbing":"Other"}},
                    {"video_id":7,"subscribed":true,"data":{"player_id":4,"dubbing":"Wrong player"}}]}"""
                "DELETE /video/5/subscribe" -> """{"subscribed":false}"""
                else -> error("Unexpected request $path")
            }
        }
        inbox.refresh()
        val rows = assertNotNull(inbox.rows)
        assertEquals(listOf(4L, 5L), rows.map { it.videoId })
        inbox.unsubscribe(rows.last())
        assertEquals("Studio", inbox.rows?.single()?.profileVoiceTitle)
        assertEquals(listOf(
            "GET /users/18/lists/6", "GET /anime/7", "DELETE /video/5/subscribe",
            "GET /users/18/lists/6", "GET /anime/7",
        ), paths)
    }

    @Test
    fun failedReadAfterConfirmedDeleteRetainsOtherRowsAndOnlyRetriesTheRead() = runBlocking {
        var loads = 0
        var deletes = 0
        val inbox = inbox { path ->
            when (path) {
                "GET /users/18/lists/6" -> when (++loads) {
                    1 -> """[{"anime_id":7,"subs":[{"subscription_id":11,"player_id":3},{"subscription_id":12,"player_id":3}]}]"""
                    2 -> throw IOException("offline")
                    else -> """[{"anime_id":7,"subs":[{"subscription_id":12,"player_id":3}]}]"""
                }
                "DELETE /anime/7/subscriptions/11" -> {
                    deletes++
                    """{"deleted":1}"""
                }
                else -> error("Unexpected request $path")
            }
        }
        inbox.refresh()
        val row = assertNotNull(inbox.rows).first()
        inbox.unsubscribe(row)
        assertEquals(2, loads)
        assertEquals(listOf(12L), inbox.rows?.map { it.subscriptionId })
        assertTrue(assertNotNull(inbox.feedback).contains("Не удалось загрузить"))
        assertFalse(inbox.busy)
        inbox.unsubscribe(row)
        inbox.refresh()
        assertEquals(3, loads)
        assertEquals(1, deletes)
        assertEquals(null, inbox.feedback)
        assertEquals(listOf(12L), inbox.rows?.map { it.subscriptionId })
    }

    @Test
    fun namedLegacyVoiceUsesEarliestMatchingEpisodeAndChecksServerState() = runBlocking {
        var deletes = 0
        val inbox = inbox { path ->
            when (path) {
                "GET /users/18/lists/6" -> """[{"anime_id":7,"sub":{"player_id":3,"dubbing":"Dubbing Studio"}}]"""
                "GET /anime/7" -> """{"anime_id":7,"videos":[
                    {"video_id":1,"index":1,"data":{"player_id":4,"dubbing":"Studio"}},
                    {"video_id":2,"index":1,"data":{"player_id":3,"dubbing":"Субтитры Studio"}},
                    {"video_id":3,"index":2,"data":{"player_id":3,"dubbing":"Studio"}},
                    {"video_id":4,"index":1,"data":{"player_id":3,"dubbing":"Studio"}}]}"""
                "DELETE /video/4/subscribe" -> """{"subscribed":${++deletes == 1}}"""
                else -> error("Unexpected request $path")
            }
        }
        inbox.refresh()
        val row = assertNotNull(inbox.rows).single()
        inbox.unsubscribe(row)
        assertEquals(row, inbox.rows?.single())
        inbox.unsubscribe(row)
        assertTrue(assertNotNull(inbox.rows).isEmpty())
        assertEquals(2, deletes)
    }

    @Test
    fun incompleteDetailsNeverPickAnArbitraryVoiceAndFailedRefreshKeepsTheList() = runBlocking {
        var loads = 0
        var lookups = 0
        val inbox = inbox { path ->
            when (path) {
                "GET /users/18/lists/6" -> {
                    if (++loads > 1) throw IOException()
                    """[{"anime_id":7,"sub":{"player_id":3}}]"""
                }
                "GET /anime/7" -> {
                    if (++lookups == 1) throw IOException()
                    """{"anime_id":7,"videos":[
                        {"video_id":1,"subscribed":true,"data":{"player_id":3,"dubbing":"Studio"}},
                        {"video_id":2,"subscribed":true,"data":{"player_id":3,"dubbing":"AniDub"}}]}"""
                }
                else -> throw AssertionError("Unexpected mutation $path")
            }
        }
        inbox.refresh()
        val row = assertNotNull(inbox.rows).single()
        inbox.unsubscribe(row)
        assertEquals(2, lookups)
        assertEquals(row, inbox.rows?.single())
        assertTrue(assertNotNull(inbox.feedback).contains("Не удалось отписаться"))
        inbox.refresh()
        assertEquals(row, inbox.rows?.single())
        assertTrue(assertNotNull(inbox.feedback).contains("Не удалось загрузить"))
        assertFalse(inbox.busy)
    }
}
