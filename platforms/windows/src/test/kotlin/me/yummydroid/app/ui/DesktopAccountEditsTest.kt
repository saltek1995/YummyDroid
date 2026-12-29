package me.yummydroid.app.ui

import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.ClientAuthSession
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import okhttp3.Request
import okio.Buffer
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopAccountEditsTest {
    @get:Rule val folder = TemporaryFolder()
    private val shelfRoot by lazy { folder.newFolder() }
    private val viewer = UserProfile(42, "Viewer", "")
    private val requests = CopyOnWriteArrayList<Request>()
    private val writes = CopyOnWriteArrayList<Request>()
    @Volatile private var online = false

    private val api = offlineCommunityApi { request ->
        requests += request
        val path = request.url.encodedPath
        when {
            request.method != "GET" -> {
                if (!online) throw UnknownHostException("offline")
                writes += request
                "{}"
            }
            path == "/anime/41/list" -> """{"list":0,"is_favorite":true}"""
            path == "/anime/41" -> """{"anime_id":41,"title":"Title","user_rating":9}"""
            path == "/anime/41/rates" -> """[{"rating":9,"count":1}]"""
            else -> "[]" // Catalog, history and the viewer's lists are empty.
        }
    }

    private fun CoroutineScope.desktop() = DesktopState(
        this, DesktopCatalog(api, connected = { true }), DesktopShelf(shelfRoot),
        DesktopPlayback(), DesktopDownloads(this, folder.newFolder()),
    )

    private suspend fun CoroutineScope.observing(state: DesktopState, check: suspend (DesktopAccountEdits) -> Unit) {
        val edits = checkNotNull(state.accountEdits)
        val observer = launch { edits.observe() }
        try {
            withTimeout(5_000) { while (edits.state.loading) delay(5) }
            check(edits)
        } finally {
            observer.cancelAndJoin()
        }
    }

    private fun Request.payload() = Buffer().also { checkNotNull(body).writeTo(it) }.readUtf8()

    @Test
    fun localEditsWaitForSiteRecoveryAndResumeAfterABriefDisconnect() = runBlocking {
        var siteReady = false
        val edits = DesktopAccountEdits(
            this, shelfRoot, api, ClientAuthSession("session", viewer), 1L,
            active = { true }, online = { siteReady }, connected = { online },
            cached = { UserAnimeMark() }, markChanged = { _, _, _ -> }, ratingChanged = { _, _ -> },
            invalidate = {}, saveFailed = { error("Unexpected queue error") },
        )
        val observer = launch { edits.observe() }
        val site = DesktopTitleMarks(api, "session", 41L, 6, 7.5, {}, { _, _ -> }, account = edits)
        try {
            withTimeout(5_000) { while (edits.state.loading) delay(5) }
            site.load()
            site.setFavorite(true)
            site.rate(7)
            assertTrue(site.mark?.isFavorite == true)
            assertEquals(7, site.rating)
            assertTrue(requests.isEmpty())

            // The adapter is up, but the site probe has not succeeded yet.
            online = true
            edits.onNetworkChanged()
            edits.retry()
            site.rate(9)
            assertTrue(requests.isEmpty())
            assertEquals(listOf(OfflineAccountAction.Favorite(41, true), OfflineAccountAction.Rating(41, 9)), edits.pending)

            siteReady = true
            edits.onNetworkChanged()
            withTimeout(5_000) { while (edits.state.syncing || edits.pending.isNotEmpty()) delay(5) }
            assertEquals(listOf("/anime/41/list/fav", "/anime/41/rate"), writes.map { it.url.encodedPath })
            assertEquals("""{"rate":9}""", writes.last().payload())

            // The link drops and recovers before the application changes its offline mode.
            val delivered = requests.size
            online = false
            edits.onNetworkChanged()
            site.rate(8)
            assertEquals(delivered, requests.size)
            assertEquals(listOf<OfflineAccountAction>(OfflineAccountAction.Rating(41, 8)), edits.pending)
            online = true
            edits.onNetworkChanged()
            withTimeout(5_000) { while (edits.state.syncing || edits.pending.isNotEmpty()) delay(5) }
            assertEquals(3, writes.size)
            assertEquals("""{"rate":8}""", writes.last().payload())
            writes.forEach { assertEquals("Bearer session", it.header("Authorization")) }
        } finally {
            site.dispose()
            observer.cancelAndJoin()
        }
    }

    @Test
    fun failedDirectRatingKeepsTheVisibleChoiceUntilRetryConfirmsIt() = runBlocking {
        val state = desktop()
        state.adopt(viewer, "session")
        observing(state) { edits ->
            val site = DesktopTitleMarks(api, "session", 41L, 6, 7.5, {}, { _, _ -> }, account = edits)
            try {
                site.load()
                site.rate(9)
                withTimeout(5_000) { while (!edits.state.failed) delay(5) }
                assertEquals(listOf<OfflineAccountAction>(OfflineAccountAction.Rating(41, 9)), edits.pending)
                assertEquals(9, site.rating)
                assertTrue(writes.isEmpty())

                online = true
                edits.retry()
                withTimeout(5_000) { while (edits.state.syncing || edits.pending.isNotEmpty()) delay(5) }
                assertFalse(edits.state.failed)
                assertEquals(9, site.rating)
                assertEquals("/anime/41/rate", writes.single().url.encodedPath)
                assertEquals("""{"rate":9}""", writes.single().payload())
            } finally {
                site.dispose()
            }
        }
    }

    @Test
    fun offlineChoicesSurviveRestartAndReplayOnlyForTheirOwnerWithTheRenewedSession() = runBlocking {
        val first = desktop()
        first.adopt(viewer, "original")
        observing(first) { edits ->
            val site = DesktopTitleMarks(
                api, "original", 41L, 6, 7.5, {}, { _, _ -> }, account = edits, offline = true,
            )
            try {
                site.load()
                site.toggleFavorite()
                site.selectList(UserAnimeListMark.Planned)
                site.selectList(UserAnimeListMark.Watching)
                site.rate(7)
                site.rate(9)
                edits.awaitWrites()
                assertEquals(UserAnimeMark(UserAnimeListMark.Watching, true), site.mark)
                assertEquals(9, site.rating)
                assertEquals(site.mark, first.viewerMarks[41L])
                assertEquals(
                    listOf(
                        OfflineAccountAction.Favorite(41, true),
                        OfflineAccountAction.ListMark(41, UserAnimeListMark.Watching),
                        OfflineAccountAction.Rating(41, 9),
                    ),
                    edits.pending,
                )
                withTimeout(5_000) { while (!edits.state.failed) delay(5) }
                assertTrue(writes.isEmpty())
            } finally {
                site.dispose()
            }
        }

        online = true
        val reopened = desktop()
        reopened.adopt(null, null)
        assertNull(reopened.accountEdits)
        reopened.adopt(UserProfile(23, "Another viewer", ""), "other")
        observing(reopened) { edits -> assertTrue(edits.pending.isEmpty()) }
        assertTrue(writes.isEmpty())

        reopened.adopt(viewer, "renewed")
        observing(reopened) { edits ->
            withTimeout(5_000) { while (edits.state.syncing || edits.pending.isNotEmpty()) delay(5) }
            assertFalse(edits.state.failed)
            assertEquals(
                listOf("PUT /anime/41/list/fav", "PUT /anime/41/list", "PUT /anime/41/rate"),
                writes.map { it.method + " " + it.url.encodedPath },
            )
            writes.forEach { assertEquals("Bearer renewed", it.header("Authorization")) }
            assertTrue(writes[1].payload().contains("\"list\":0"))
            assertEquals("""{"rate":9}""", writes[2].payload())
        }

        val clean = desktop()
        clean.adopt(viewer, "last")
        observing(clean) { edits -> assertTrue(edits.pending.isEmpty()) }
        assertEquals(3, writes.size)
    }
}
