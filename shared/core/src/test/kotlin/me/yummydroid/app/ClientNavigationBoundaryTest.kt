package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.ProfileNotificationDeletion
import me.yummydroid.app.data.ProfileNotificationUpdate
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.ui.APP_LAYER_STACK_LIMIT
import me.yummydroid.app.ui.AppScreenKey
import me.yummydroid.app.ui.CatalogEntry
import me.yummydroid.app.ui.CatalogOrigin
import me.yummydroid.app.ui.CatalogTarget
import me.yummydroid.app.ui.SiteMenuAction
import me.yummydroid.app.ui.currentPage
import me.yummydroid.app.ui.openClientPage
import me.yummydroid.app.ui.query
import me.yummydroid.app.ui.siteMenuTitles
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ClientNavigationBoundaryTest {
    @Test
    fun deviceFailuresKeepConfirmedInboxChangesWithoutOfferingToRepeatThem() = runBlocking {
        val device = IllegalStateException("badge unavailable")
        val failures = mutableListOf<NotificationInboxCommand>()
        val counts = mutableListOf<Int>()
        var state = NotificationInboxSnapshot(rows, unread = 9, paging = PagingUiState(nextOffset = 80))
        val controller = NotificationInboxController(
            coordinator = inbox(device),
            activeViewer = { 42L }, current = { state }, publish = { state = it },
            loadError = { _, _ -> error("Unexpected load") }, onUnread = counts::add,
            onFailure = { command, failure, retry ->
                assertSame(device, failure)
                assertNull(retry)
                failures += command
            },
        )
        val read = NotificationInboxCommand.Read(1)
        val delete = NotificationInboxCommand.Delete(setOf(2L))
        coroutineScope {
            controller.submit(this, read)
            controller.submit(this, delete)
        }
        assertEquals(listOf(read, delete), failures)
        assertEquals(listOf(8, 7), counts)
        assertEquals(listOf(rows.first().copy(viewed = true)), state.rows)
        assertEquals(79, state.paging.nextOffset)
    }

    @Test
    fun partialDeletionPreservesTheServerErrorWhenTheDeviceAlsoFails() = runBlocking {
        val server = IllegalStateException("challenge")
        val coordinator = inbox(IllegalStateException("badge unavailable")) {
            ProfileNotificationDeletion(setOf(1L, 99L), server)
        }
        val result = coordinator.deleteSelected(42, setOf(1L, 2L), rows)
        assertEquals(setOf(1L), result.deletedIds)
        assertSame(server, result.failure)
    }

    @Test
    fun cancelledDeviceSynchronizationEscapesBothInboxWritePaths() {
        val coordinator = inbox(CancellationException("viewer changed"))
        val read = NotificationInboxSnapshot(rows).read(1)
        runBlocking {
            assertFailsWith<CancellationException> { coordinator.markRead(42, 1, read.rows) }
            assertFailsWith<CancellationException> { coordinator.deleteSelected(42, setOf(2L), rows) }
        }
    }

    @Test
    fun returningToTheSameTitleRestoresOnlyThePageForThatVisit() {
        val title = AppScreenKey.Details(7)
        val home = CatalogEntry(null, CatalogTarget.Feed)
        val first = CatalogEntry(7, CatalogTarget.TitleCollections, id = 7)
        val second = first.copy(ownerVisit = 1)
        val pages = listOf(home, first).openClientPage(second, route = { it })
        assertSame(home, pages.currentPage(AppScreenKey.Home))
        assertSame(first, pages.currentPage(title))
        assertSame(second, pages.currentPage(title, ownerVisit = 1))
        assertNull(pages.currentPage(AppScreenKey.Player))
        val suspended = pages + second.copy(target = CatalogTarget.Collection, id = 8, showingOwner = true)
        assertNull(suspended.currentPage(title, ownerVisit = 1))
        assertSame(first, suspended.currentPage(title))
    }

    @Test
    fun reopeningARetainedPageAfterOverflowPreservesItsOriginalReturnPath() {
        val pages = (1..APP_LAYER_STACK_LIMIT + 1).map {
            CatalogEntry(null, CatalogTarget.Collection, id = it.toLong(), origin = CatalogOrigin.Profile)
        }
        val stack = pages.dropLast(1).openClientPage(pages.last(), route = { it })
        assertEquals(pages.drop(1), stack)
        val reopened = stack.openClientPage(pages[1].copy(origin = CatalogOrigin.Menu), route = { it })
        assertSame(pages[1], reopened.single())
    }

    @Test
    fun guestTopPageTrimsAnOversizedResponseAndStopsAtTheLastRank() = runBlocking {
        val requests = mutableListOf<Request>()
        val api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            val body = """{"response":[{"anime_id":7,"title":"Last"},{"anime_id":8,"title":"Extra"}]}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build())
        val titles = api.siteMenuTitles(SiteMenuAction.Top, token = null, offset = 99)
        assertEquals(listOf(7L), titles.map { it.id })
        assertTrue(api.siteMenuTitles(SiteMenuAction.Top, token = null, offset = 100).isEmpty())
        val request = requests.single()
        assertNull(request.header("Authorization"))
        assertEquals("top", request.url.queryParameter("sort"))
        assertEquals("99", request.url.queryParameter("offset"))
        assertEquals("1", request.url.queryParameter("limit"))
    }

    @Test
    fun communityLinksCannotBeQueriedAsAnUnfilteredAnimeList() {
        assertFailsWith<IllegalStateException> { SiteMenuAction.News.query(offset = 0, limit = 24) }
    }

    @Test
    fun returningFromOfflineDownloadsRestoresTheGuestHistorySearch() {
        val initial = ClientBrowseState(
            section = BrowseSection.History, catalog = BrowseCriteria("  "), history = BrowseCriteria("Forest"),
        )
        val recent = RecentQueries(catalog = listOf("Sea"), history = listOf("Forest"))
        val guest = BrowseLocation(initial, atHome = true, owner = SearchOwner(null, 1))
        val offline = guest.copy(offline = true)
        val downloads = offline.state.select(BrowseSection.History, offline = offline.offline)
        assertEquals(BrowseSection.Downloads, downloads.section)
        val restored = downloads.select(BrowseSection.History, offline = guest.offline)
        val controls = restored.controls(guest.atHome, recent)
        assertTrue(controls.searching)
        assertEquals(initial.history, controls.criteria)
        assertEquals(recent.history, controls.suggestions)
        val details = restored.controls(atHome = false, recent = recent)
        assertFalse(details.searching)
        assertEquals(recent.catalog, details.suggestions)
    }

    private val rows = listOf(1L, 2L).map { SiteNotification(it, "Update", "", "", "", "", 0, it, false) }

    private fun inbox(
        failure: Exception,
        delete: (Set<Long>) -> ProfileNotificationDeletion = { ProfileNotificationDeletion(it) },
    ) = ProfileNotificationCoordinator(
        runtime = object : ProfileNotificationRuntime {
            override suspend fun synchronize(
                profileId: Long, notifications: List<SiteNotification>, update: ProfileNotificationUpdate, unread: Int?,
            ) {
                throw failure
            }
        },
        fetchNotifications = { _, _, _ -> error("Unexpected load") },
        markNotificationRead = { _, _ -> },
        markAllNotificationsRead = { error("Unexpected bulk read") },
        deleteNotifications = { _, ids -> delete(ids) },
    )
}
