package me.yummydroid.app.ui

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import me.yummydroid.app.PROFILE_NOTIFICATION_FETCH_LIMIT
import me.yummydroid.app.ProfileNotificationCoordinator
import me.yummydroid.app.data.NotificationCategory
import me.yummydroid.app.data.NotificationLink
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.notificationCategory
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class DesktopNotificationsTest {
    private fun inbox(counts: MutableList<Int>, respond: (Request) -> String) =
        DesktopNotificationInbox(api(respond), "local-token", 42) { counts.add(it) }

    private fun api(respond: (Request) -> String): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer local-token", request.header("Authorization"))
            val body = respond(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$body}""".toResponseBody()).build()
        }.build()
        return YummyAnimeApi(client)
    }

    @Test
    fun openingIsIndependentOfAFailedReadAndAQueuedDeleteStillRuns() = runBlocking {
        val requests = mutableListOf<String>()
        val counts = mutableListOf<Int>()
        val inbox = inbox(counts) { request ->
            when (val path = request.url.encodedPath) {
                "/profile" -> """{"id":42,"notifications":{"count":12}}"""
                "/profile/notifications" -> """[{"id":7,"click_uri":"/users/id11"},{"id":8}]"""
                "/profile/notifications/7/read" -> {
                    requests += path
                    throw IOException("offline")
                }
                "/profile/notifications/8" -> "true".also { requests += path }
                else -> throw AssertionError("Unexpected call")
            }
        }
        inbox.load()
        var target: NotificationLink? = null
        val mutex = ProfileNotificationCoordinator.operationMutex
        mutex.lock()
        val read = launch(start = CoroutineStart.UNDISPATCHED) {
            inbox.read(inbox.rows.first()) { target = it }
        }
        val delete = launch(start = CoroutineStart.UNDISPATCHED) { inbox.delete(setOf(8)) }
        try {
            yield()
            assertEquals(NotificationLink.User(11), target)
            assertTrue(requests.isEmpty())
        } finally {
            mutex.unlock()
        }
        read.join()
        delete.join()
        assertEquals(listOf("/profile/notifications/7/read", "/profile/notifications/8"), requests)
        assertFalse(inbox.rows.single().viewed)
        assertEquals(listOf(12, 11), counts)
        assertNull(inbox.error)
    }

    @Test
    fun sameViewerInANewSessionInvalidatesPendingCommandsAndSelectionCallbacks() = runBlocking {
        val api = api { request ->
            when (request.url.encodedPath) {
                "/profile" -> """{"id":42,"notifications":{"count":1}}"""
                "/profile/notifications" -> """[{"id":8}]"""
                else -> throw AssertionError("A released inbox must not submit changes")
            }
        }
        val navigation = DesktopAccountNavigation()
        val old = navigation.notifications(api, "local-token", 42, revision = 1) {}
        old.load()
        val mutex = ProfileNotificationCoordinator.operationMutex
        mutex.lock()
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            old.delete(setOf(8)) { error("Stale selection callback") }
        }
        try {
            yield()
            val fresh = navigation.notifications(api, "local-token", 42, revision = 2) {}
            assertNotSame(old, fresh)
            assertFalse(old.available)
            assertTrue(fresh.rows.isEmpty())
        } finally {
            mutex.unlock()
        }
        pending.join()
        old.readAll()
        assertFalse(old.rows.single().viewed)
    }

    @Test
    fun pageOffsetIncludesMalformedAndRepeatedRowsAndMovesBackAfterConfirmedDeletes() = runBlocking {
        val counts = mutableListOf<Int>()
        val requested = mutableListOf<String>()
        val inbox = inbox(counts) { request ->
            val route = "${request.method} ${request.url.encodedPath}"
            requested += route
            when (route) {
                "GET /profile" -> """{"id":42,"notifications":{"count":12}}"""
                "GET /profile/notifications" -> when (request.url.queryParameter("offset")) {
                    "0" -> (1..PROFILE_NOTIFICATION_FETCH_LIMIT).joinToString(prefix = "[", postfix = "]") {
                        when (it) {
                            1 -> """{"id":1,"type":"news"}"""
                            2 -> """{"id":2,"viewed":true}"""
                            3 -> """{"id":3}"""
                            4 -> """{"id":3}"""
                            else -> """{"id":0}"""
                        }
                    }
                    (PROFILE_NOTIFICATION_FETCH_LIMIT - 1).toString() -> """[{"id":3},{"id":4}]"""
                    else -> throw AssertionError("Wrong offset")
                }
                "DELETE /profile/notifications/1" -> "true"
                "DELETE /profile/notifications/3" -> "false"
                else -> throw AssertionError("Unexpected call $route")
            }
        }
        inbox.load()
        assertEquals(PROFILE_NOTIFICATION_FETCH_LIMIT, inbox.nextOffset)
        assertEquals(listOf(1L, 2L, 3L), inbox.rows.map { it.id })
        inbox.delete(setOf(1, 3, 1234))
        assertNotNull(inbox.error)
        assertEquals(PROFILE_NOTIFICATION_FETCH_LIMIT - 1, inbox.nextOffset)
        assertEquals(listOf(2L, 3L), inbox.rows.map { it.id })
        inbox.load(more = true)
        assertNull(inbox.nextOffset)
        assertNull(inbox.error)
        assertEquals(listOf(2L, 3L, 4L), inbox.rows.map { it.id })
        assertEquals(11, counts.last())
        assertEquals(listOf("DELETE /profile/notifications/1", "DELETE /profile/notifications/3"),
            requested.filter { it.startsWith("DELETE") })
    }

    @Test
    fun repeatedPageStopsAndFailedCountNeverReportsAnIncompletePageAsTheTotal() = runBlocking {
        val counts = mutableListOf<Int>()
        val inbox = inbox(counts) { request ->
            when (request.url.encodedPath) {
                "/profile" -> throw IOException("offline")
                "/profile/notifications" -> (1..PROFILE_NOTIFICATION_FETCH_LIMIT).joinToString(prefix = "[", postfix = "]") {
                    """{"id":$it,"date":$it}"""
                }
                else -> throw AssertionError("Unexpected call")
            }
        }
        inbox.load()
        assertTrue(counts.isEmpty())
        assertEquals(PROFILE_NOTIFICATION_FETCH_LIMIT.toLong(), inbox.rows.first().id)
        inbox.load(more = true)
        assertEquals(PROFILE_NOTIFICATION_FETCH_LIMIT, inbox.rows.size)
        assertNull(inbox.nextOffset)
        assertTrue(counts.isEmpty())
    }

    @Test
    fun readsOnlyOnceResolvesFullAliasAndTracksAccountWideUnreadCount() = runBlocking {
        val counts = mutableListOf<Int>()
        // The read receipt and the alias lookup run on separate OkHttp threads.
        val requests = CopyOnWriteArrayList<String>()
        val inbox = inbox(counts) { request ->
            val route = "${request.method} ${request.url.encodedPath}"
            requests += route
            when (route) {
                "GET /profile" -> """{"id":42,"notifications":{"count":7}}"""
                "GET /profile/notifications" ->
                    """[{"id":8,"type":"anime_episode","object_id":59,"click_uri":"/catalog/item/season-2"},{"id":7}]"""
                "GET /anime/season-2" -> """{"anime_id":35,"title":"Аниме"}"""
                "POST /profile/notifications/8/read", "POST /profile/notifications/read" -> "true"
                else -> throw AssertionError("Unexpected call $route")
            }
        }
        inbox.load()
        val first = inbox.rows.first()
        var destination: NotificationLink? = null
        inbox.read(first) { destination = it }
        assertEquals(NotificationLink.Anime(35), destination)
        inbox.read(first)
        assertEquals(1, requests.count { it == "POST /profile/notifications/8/read" })
        assertEquals(1, requests.count { it == "GET /anime/season-2" })
        assertTrue(inbox.rows.first().viewed)
        assertFalse(inbox.rows.last().viewed)
        inbox.readAll()
        assertTrue(inbox.rows.all { it.viewed })
        assertEquals(listOf(7, 6, 0), counts)
    }

    @Test
    fun failedMutationsAndRefreshLeaveExistingRowsAndCountsIntact() = runBlocking {
        val counts = mutableListOf<Int>()
        var first = true
        val inbox = inbox(counts) { request ->
            when (request.url.encodedPath) {
                "/profile" -> """{"id":100,"notifications":{"count":93}}"""
                "/profile/notifications" -> {
                    if (!first) throw IOException("offline")
                    first = false
                    """[{"id":7}]"""
                }
                else -> throw IOException("offline")
            }
        }
        inbox.load()
        assertEquals(listOf(1), counts)
        inbox.read(inbox.rows.single())
        assertNotNull(inbox.error)
        inbox.delete(setOf(7L))
        assertNotNull(inbox.error)
        inbox.load()
        assertNotNull(inbox.error)
        assertFalse(inbox.busy)
        assertFalse(inbox.rows.single().viewed)
        assertEquals(listOf(1), counts)
    }

    @Test
    fun categoriesAndTargetsDistinguishPeersFromMessageCommentAndNewsIds() = runBlocking {
        val notice = SiteNotification(1, "", "", "", "profile", "new_message", 123, 0, false)
        val message = notice.copy(clickUrl = "https://ru.yummyani.me/users/id19")
        assertEquals(NotificationCategory.Messages, message.notificationCategory())
        assertEquals(NotificationLink.Message(19), message.destination(42) { error("Unexpected alias") })
        assertNull(message.destination(19) { error("Unexpected alias") })
        assertNull(notice.destination(42) { error("Unexpected alias") })
        val profile = message.copy(type = "user", subType = "")
        assertEquals(NotificationLink.User(19), profile.destination(42) { error("Unexpected alias") })
        val comment = notice.copy(type = " NEWS_COMMENT ", clickUrl = "/catalog/item/31?comment=7")
        assertEquals(NotificationCategory.Comments, comment.notificationCategory())
        assertEquals(NotificationLink.Anime(31, commentId = 7), comment.destination(42) { error("Unexpected alias") })
        val news = notice.copy(type = "news", clickUrl = "https://unrelated.invalid/users/id2")
        assertEquals(NotificationCategory.News, news.notificationCategory())
        assertNull(news.destination(42) { error("Unexpected alias") })
        assertNull(news.copy(clickUrl = "/catalog/item/hello%2Fworld").destination(42) { error("Unexpected alias") })
        assertNull(news.copy(clickUrl = "/catalog/item/%2e%2e").destination(42) { error("Unexpected alias") })
        assertEquals(NotificationLink.Anime(7), news.copy(clickUrl = "/catalog/item/серия-2").destination(42) {
            assertEquals("серия-2", it)
            7
        })
        val episode = notice.copy(type = "episode")
        assertEquals(NotificationCategory.Episodes, episode.notificationCategory())
        assertEquals(NotificationLink.Anime(123), episode.destination(42) { error("Unexpected alias") })
        assertEquals(NotificationCategory.Other, notice.copy(type = "unknown").notificationCategory())
    }

    @Test
    fun nativeLinksSelectExactObjectsAndWebsiteFallbackPreservesCommentAndUnknownAnchors() = runBlocking {
        val opened = mutableListOf<String>()
        val notice = SiteNotification(1, "", "", "", "site", "", 0, 0, true)
        suspend fun open(path: String): Boolean {
            val row = notice.copy(clickUrl = path)
            val target = row.destination(42) { error("A linked discussion does not need an anime lookup") }
            return row.openLinkedObject(
                target, 42,
                onUser = { opened += "person/$it" }, onMessage = { opened += "peer/$it" },
                onAnime = { opened += "anime/$it" }, onCollection = { opened += "collection/$it" },
                openBrowser = { opened += it },
            )
        }
        for (path in listOf("/users/id3", "/dialogs/id4", "/catalog/item/5", "/catalog/collection/6")) {
            assertTrue(open(path), path)
        }
        assertEquals(listOf("person/3", "peer/4", "anime/5", "collection/6"), opened)
        opened.clear()
        val linked = listOf(
            "/posts/7", "/reviews/8", "/posts/7?comment=22", "/reviews/8#comment-11",
            "/catalog/collection/6?comment=13", "/catalog/item/season-2#comment=99", "/catalog/item/5#section",
        )
        for (path in linked) assertTrue(open(path), path)
        assertEquals(linked.map { "https://ru.yummyani.me$it" }, opened)
        opened.clear()
        for (path in listOf(
            "", "/posts", "/help", "/profile/notifications", "/messages/42#section",
            "/reviews/9?comment=-2", "//unrelated.invalid/posts/1", "https://ru.yummyani.me@unrelated.invalid/posts/1",
        )) assertFalse(open(path), path)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun openingCollectionKeepsAlertsAndBackSkipsThePublicList() = runBlocking {
        var loads = 0
        val api = api { request ->
            when (request.url.encodedPath) {
                "/profile" -> """{"id":42}"""
                "/profile/notifications" -> {
                    loads++
                    """[{"id":12,"click_uri":"/catalog/collection/3","viewed":true}]"""
                }
                else -> throw AssertionError("Unexpected call")
            }
        }
        val navigation = DesktopAccountNavigation()
        navigation.show(ClientAccountPage.Alerts)
        val first = navigation.notifications(api, "local-token", 42) {}
        first.loadIfNeeded()
        first.read(first.rows.single()) { target ->
            val link = assertIs<NotificationLink.Collection>(target)
            navigation.show(ClientAccountPage.LinkedCollection(link.id))
        }
        val page = assertIs<ClientAccountPage.LinkedCollection>(navigation.mainPage)
        assertEquals(3L, page.selected.id)
        assertEquals(CatalogTarget.Collection, page.catalogEntry()?.target)
        navigation.backFromPage()
        assertSame(ClientAccountPage.Alerts, navigation.pages.single())
        assertEquals(ProfileMenuEntry.Notifications, navigation.preferredProfileEntry)
        val restored = navigation.notifications(api, "local-token", 42) {}
        restored.loadIfNeeded()
        assertSame(first, restored)
        assertEquals(12L, restored.lastOpened)
        assertEquals(1, loads)
        navigation.dismiss(ClientAccountPage.Alerts)
        navigation.show(ClientAccountPage.Alerts)
        val reopened = navigation.notifications(api, "local-token", 42) {}
        assertNotSame(first, reopened)
        val switched = navigation.notifications(api, "local-token", 43) {}
        assertNotSame(reopened, switched)
        assertNotSame(switched, navigation.notifications(api, "new-token", 43) {})
        assertTrue(switched.rows.isEmpty())
    }

    @Test
    fun returningToAnExistingPersonClosesEachCoveredPageAndIgnoresStaleDismissals() {
        val left = mutableListOf<ClientAccountPage>()
        val navigation = DesktopAccountNavigation(leavePage = { _, page -> left.add(page) })
        val person = ClientAccountPage.Person(7)
        val titles = ClientAccountPage.Collections(7)
        val linked = ClientAccountPage.LinkedCollection(5)
        navigation.show(person)
        navigation.show(titles)
        navigation.show(linked)
        navigation.dismiss(ClientAccountPage.LinkedCollection(5))
        assertSame(linked, navigation.mainPage)
        navigation.person(7)
        assertSame(person, navigation.pages.single())
        assertEquals(listOf<ClientAccountPage>(linked, titles), left)
    }

    @Test
    fun editingLinkedCollectionInvalidatesRetainedListsWithoutOpeningThem() {
        val source = DesktopAccountNavigation(DesktopPanel.Shortcuts)
        val publicPage = ClientAccountPage.PublicCollections()
        source.show(publicPage)
        val before = publicPage.browser.collections.revision
        val fromProfile = DesktopAccountNavigation(source = source)
        fromProfile.show(ClientAccountPage.Alerts)
        val linked = ClientAccountPage.LinkedCollection(5)
        fromProfile.show(linked)
        fromProfile.source?.collectionChanged(linked.id)
        assertEquals(before + 1, publicPage.browser.collections.revision)
        assertSame(linked, fromProfile.mainPage)
        fromProfile.backFromPage()
        assertSame(ClientAccountPage.Alerts, fromProfile.pages.single())
        assertSame(publicPage, source.mainPage)
    }

    @Test
    fun unavailableSessionDoesNotRequestNotifications() = runBlocking {
        val api = api { throw AssertionError("Guest requests are not allowed") }
        for ((token, viewer) in listOf("" to 42L, "local-token" to 0L)) {
            val inbox = DesktopNotificationInbox(api, token, viewer) {}
            assertFalse(inbox.available)
            inbox.loadIfNeeded()
            assertTrue(inbox.rows.isEmpty())
            assertNotNull(inbox.error)
        }
    }

    @Test
    fun browserFailureKeepsTheReadReceiptAndRetryUsesTheCurrentRowsLink() = runBlocking {
        val counts = mutableListOf<Int>()
        var marked = 0
        val inbox = inbox(counts) { request ->
            when (request.url.encodedPath) {
                "/profile" -> """{"id":42,"notifications":{"count":1}}"""
                "/profile/notifications" -> """[{"id":8,"click_uri":"/reviews/51#comment-2"}]"""
                "/profile/notifications/8/read" -> { marked++; "true" }
                else -> throw AssertionError("Unexpected call")
            }
        }
        inbox.load()
        val stale = inbox.rows.single().copy(clickUrl = "/reviews/999")
        val noNativeRoute: (Long) -> Unit = { throw AssertionError("Unexpected native route") }
        val attempts = mutableListOf<String>()
        suspend fun open() = inbox.read(stale) { target ->
            openLinkedObject(target, 42, noNativeRoute, noNativeRoute, noNativeRoute, noNativeRoute) { url ->
                attempts += url
                if (attempts.size == 1) throw IOException("Cannot start browser")
            }
        }
        open()
        assertNotNull(inbox.error)
        assertTrue(inbox.rows.single().viewed)
        open()
        assertNull(inbox.error)
        assertEquals(1, marked)
        assertEquals(listOf(1, 0), counts)
        assertEquals(List(2) { "https://ru.yummyani.me/reviews/51#comment-2" }, attempts)
    }
}
