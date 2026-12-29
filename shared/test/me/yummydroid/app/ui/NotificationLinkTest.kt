package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.KNOWN_YUMMY_SITE_DOMAINS
import me.yummydroid.app.data.NotificationCategory
import me.yummydroid.app.data.NotificationLink
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.notificationCategory
import me.yummydroid.app.data.notificationLink
import me.yummydroid.app.data.safeSiteLink
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class NotificationLinkTest {
    private val notice = SiteNotification(1, "", "", "", "profile", "", 123, 0, false)

    @Test
    fun explicitTypeTakesPriorityAndOnlyKnownGenericTypesUseTheSubtype() {
        val message = notice.copy(subType = " NEW_MESSAGE ")
        assertEquals(NotificationCategory.Messages, message.notificationCategory())
        assertEquals(NotificationCategory.Episodes, message.copy(type = " EPISODE ").notificationCategory())
        assertEquals(NotificationCategory.Comments, message.copy(type = " News_comment ").notificationCategory())
        assertEquals(NotificationCategory.News, message.copy(type = "announcement").notificationCategory())
        assertEquals(NotificationCategory.Other, message.copy(type = "unknown").notificationCategory())
        assertEquals(NotificationCategory.Comments, notice.copy(type = "", subType = "reply_to_comment").notificationCategory())
    }

    @Test
    fun aliasesKeepTheFullSeasonSuffixAndOnlyAnimeEventsHaveAProvisionalId() {
        val episode = notice.copy(type = "anime_episode", subType = "new_episode", clickUrl = "/catalog/item/season-2")
        assertEquals(NotificationLink.Anime(123, "season-2"), episode.notificationLink(null))
        assertEquals(NotificationLink.Anime(0, "season-2"), episode.copy(objectId = 0).notificationLink(null))
        assertEquals(NotificationLink.Anime(31), episode.copy(clickUrl = "/catalog/item/31/").notificationLink(null))
        assertEquals(NotificationLink.Anime(123), episode.copy(clickUrl = "/profile/notifications").notificationLink(null))
        assertEquals(NotificationLink.Anime(123), episode.copy(clickUrl = "").notificationLink(null))
        val reply = episode.copy(type = "anime_comment", clickUrl = "/catalog/item/серия-2?comment=7")
        assertEquals(NotificationLink.Anime(0, "серия-2", 7), reply.notificationLink(42))
        for (type in listOf("message", "anime_comment", "news", "collection_comment", "unknown")) {
            assertNull(notice.copy(type = type).notificationLink(42), type)
        }
        assertNull(notice.copy(type = "anime", subType = "new_comment").notificationLink(42))
        assertNull(notice.copy(type = "episode", objectId = -1).notificationLink(42))
    }

    @Test
    fun messageNeedsAnExplicitPeerAndASignedInDifferentViewer() {
        val message = notice.copy(subType = "new_message")
        assertNull(message.notificationLink(42))
        for (path in listOf("/users/id19", "/profile/dialogs/19", "/messages/id19/", "/profile/messages/19", "/dialogs/id19")) {
            val row = message.copy(clickUrl = path)
            assertEquals(NotificationLink.Message(19), row.notificationLink(42), path)
            assertNull(row.notificationLink(19), path)
            assertNull(row.notificationLink(null), path)
            assertNull(row.notificationLink(0), path)
            assertEquals(DEFAULT_SITE_BASE_URL + path.drop(1), row.safeSiteLink(42), path)
            assertNull(row.safeSiteLink(19), path)
            assertNull(row.safeSiteLink(), path)
        }
        assertNull(message.copy(clickUrl = "/users/id19#anchor").safeSiteLink(19))
        assertNull(message.copy(clickUrl = "/profile/notifications/").safeSiteLink(42))
        assertEquals(NotificationLink.User(19), notice.copy(clickUrl = "/users/id19").notificationLink(null))
        assertEquals(NotificationLink.User(123), notice.notificationLink(42))
    }

    @Test
    fun materialAndCommentIdsComeFromIndependentPartsOfTheUrl() {
        val reply = notice.copy(type = "comment_reply")
        val links = mapOf(
            "/catalog/item/18?comment=7" to NotificationLink.Anime(18, commentId = 7),
            "/posts/18/?from=inbox&comment=8" to NotificationLink.Post(18, 8),
            "/reviews/18#comment=9" to NotificationLink.Review(18, 9),
            "/catalog/collection/18#comment-10" to NotificationLink.Collection(18, 10),
            "/reviews/18" to NotificationLink.Review(18),
            "/catalog/collection/18" to NotificationLink.Collection(18),
        )
        for ((path, target) in links) {
            val row = reply.copy(clickUrl = path)
            assertEquals(target, row.notificationLink(42), path)
            assertEquals(DEFAULT_SITE_BASE_URL + path.drop(1), row.safeSiteLink(), path)
        }
        val unknownAnchor = notice.copy(clickUrl = "/posts/18#chapter-2")
        assertNull(unknownAnchor.notificationLink(42))
        assertEquals(DEFAULT_SITE_BASE_URL + "posts/18#chapter-2", unknownAnchor.safeSiteLink())
        for (path in listOf("/posts", "/help", "/catalog/item/18/extra", "/prefix/catalog/item/18", "/users/id19/friends")) {
            val row = reply.copy(clickUrl = path)
            assertNull(row.notificationLink(42), path)
            assertNull(row.safeSiteLink(42), path)
        }
    }

    @Test
    fun acceptsKnownMirrorsAndUpgradesLegacyHttpForTheBrowser() {
        for (base in KNOWN_YUMMY_SITE_DOMAINS) {
            val row = notice.copy(clickUrl = base + "posts/12")
            assertEquals(NotificationLink.Post(12), row.notificationLink(null))
            assertEquals(row.clickUrl, row.safeSiteLink())
        }
        val legacy = notice.copy(clickUrl = "HTTP://OLD.YUMMYANI.ME:80/reviews/6?comment=4")
        assertEquals(NotificationLink.Review(6, 4), legacy.notificationLink(null))
        assertEquals("https://old.yummyani.me/reviews/6?comment=4", legacy.safeSiteLink())
        assertNull(notice.safeSiteLink())
    }

    @Test
    fun malformedAndUntrustedLinksCannotUseAnEpisodeFallbackOrReachTheBrowser() {
        for (url in listOf(
            "https://ru.yummyani.me.invalid/catalog/item/42",
            "https://unrelated.invalid/catalog/item/42",
            "https://name:password@ru.yummyani.me/catalog/item/42",
            "https://ru.yummyani.me:8080/catalog/item/42",
            "https://ru.yummyani.me:/catalog/item/42",
            "file://ru.yummyani.me/catalog/item/42", "//ru.yummyani.me/catalog/item/42",
            "///catalog/item/42", "catalog/item/42", "/catalog/item/a%2Fb", "/catalog/item/a%5cb",
            "/catalog/item/a%252fb", "/catalog/item/%2e%2e", "/x/../catalog/item/42",
            "/catalog/item/0", "/catalog/item/-1", "/catalog/item/9223372036854775808",
            "/reviews/0", "/posts/-5", "/users/id0", "/dialogs/0", "/catalog/collection/9223372036854775808",
            "/posts/12?comment=0", "/posts/12?comment", "/posts/12?comment=5&comment=6",
            "/reviews/12#comment=-2", "/reviews/12?comment=5#comment=7",
        )) {
            val row = notice.copy(type = "anime_episode", clickUrl = url)
            assertNull(row.notificationLink(42), url)
            assertNull(row.safeSiteLink(), url)
        }
    }

    @Test
    fun apiRowsUseSharedRoutesWithoutFetchingDestinations() = runBlocking {
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.encodedPath
            val response = """{"response":[
                {"id":1,"type":"profile","sub_type":"new_message","object_id":80,"click_uri":"/users/id17"},
                {"id":2,"type":"review_comment","object_id":90,"click_uri":"/reviews/8?comment=99"},
                {"id":3,"type":"episode","object_id":12,"click_uri":"/catalog/item/season-3"},
                {"id":4,"type":"episode","object_id":12,"click_uri":"//unrelated.invalid/catalog/item/4"}
            ]}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response.toResponseBody()).build()
        }.build()
        val rows = YummyAnimeApi(client).getProfileNotifications("test-token")
        assertEquals(
            listOf(NotificationLink.Message(17), NotificationLink.Review(8, 99), NotificationLink.Anime(12, "season-3"), null),
            rows.map { it.notificationLink(42) },
        )
        assertEquals(NotificationCategory.Comments, rows[1].notificationCategory())
        assertNull(rows.last().safeSiteLink())
        assertEquals(listOf("/profile/notifications"), requests)
    }
}
