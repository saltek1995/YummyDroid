package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.NotificationLink
import me.yummydroid.app.data.SiteNotification

class ClientNotificationRoutingTest {
    private val notice = SiteNotification(10, "Title", "Text", "", "site", "", 0, 0, false)

    @Test
    fun nativeDestinationsOpenOneObjectAndNeverConsultTheWebsite() = runBlocking {
        val profile = notice.copy(clickUrl = "/users/id19", type = "profile", objectId = 99)
        val cases = listOf(
            profile to NotificationLink.User(19),
            profile.copy(subType = "new_message") to NotificationLink.Message(19),
            notice.copy(clickUrl = "/profile/dialogs/17") to NotificationLink.Message(17),
            notice.copy(clickUrl = "/catalog/item/35", type = "episode", objectId = 99) to NotificationLink.Anime(35),
            notice.copy(type = "episode", objectId = 55) to NotificationLink.Anime(55),
            notice.copy(clickUrl = "/catalog/collection/12") to NotificationLink.Collection(12),
        )
        for ((row, expected) in cases) {
            val host = Host()
            val target = row.destination(42) { error("Unexpected title lookup") }
            assertEquals(expected, target)
            assertTrue(host.openResolved(row, target))
            assertEquals(listOf(expected), host.native)
            assertTrue(host.site.isEmpty())
        }
    }

    @Test
    fun numericHostResolvesTheFullAliasInsteadOfUsingAStaleEpisodeId() = runBlocking {
        val row = notice.copy(clickUrl = "/catalog/item/season-2", type = "episode", objectId = 7)
        val aliasHost = Host()
        assertTrue(aliasHost.open(row))
        assertEquals(NotificationLink.Anime(7, alias = "season-2"), aliasHost.native.single())

        val lookups = mutableListOf<String>()
        val target = row.destination(42) { alias ->
            lookups += alias
            81L
        }
        val numericHost = Host()
        assertTrue(numericHost.openResolved(row, target))
        assertEquals(listOf("season-2"), lookups)
        assertEquals(NotificationLink.Anime(81), numericHost.native.single())
        assertTrue(numericHost.site.isEmpty())
    }

    @Test
    fun failedOrCancelledAliasLookupNeverFallsBackToTheProvisionalId() = runBlocking {
        val row = notice.copy(clickUrl = "/catalog/item/season-2", type = "episode", objectId = 7)
        for (invalidId in listOf(0L, -1L)) {
            assertFailsWith<IllegalStateException> { row.destination(42) { invalidId } }
        }
        val cancelled = assertFailsWith<CancellationException> {
            row.destination(42) { throw CancellationException("Viewer changed") }
        }
        assertEquals("Viewer changed", cancelled.message)
    }

    @Test
    fun discussionsRetainTheirExactAnchorAndTargetWithoutResolvingAnAlias() = runBlocking {
        val cases = listOf(
            "/catalog/item/season-2#comment-9" to NotificationLink.Anime(0, "season-2", 9),
            "/catalog/collection/4?comment=8" to NotificationLink.Collection(4, 8),
            "/posts/11?comment=3#comment-3" to NotificationLink.Post(11, 3),
            "/reviews/12#comment=5" to NotificationLink.Review(12, 5),
            "/catalog/item/13#section" to null,
        )
        for ((path, expected) in cases) {
            val row = notice.copy(clickUrl = "http://ru.yummyani.me$path")
            val host = Host()
            val target = row.destination(42) { error("Discussion links belong to the site") }
            assertEquals(expected, target)
            assertTrue(host.openResolved(row, target))
            assertEquals(listOf("https://ru.yummyani.me$path" to expected), host.site)
            assertTrue(host.native.isEmpty())
        }
    }

    @Test
    fun unavailableCollectionHandlerDefersToTheBrowserAndHonorsItsResult() {
        val row = notice.copy(clickUrl = "/catalog/collection/14")
        for (accepted in listOf(true, false)) {
            val host = Host(collections = false, acceptSite = accepted)
            assertEquals(accepted, host.openResolved(row, NotificationLink.Collection(14)))
            val (url, target) = host.site.single()
            assertEquals("https://ru.yummyani.me/catalog/collection/14", url)
            assertEquals(NotificationLink.Collection(14), target)
            assertTrue(host.native.isEmpty())
        }
    }

    @Test
    fun aMessageCannotOpenForThePeerOrAnUnknownViewer() = runBlocking {
        val row = notice.copy(clickUrl = "/messages/19", type = "message", objectId = 91)
        val host = Host()
        for (viewer in listOf(19L, 0L, -1L)) {
            assertNull(row.destination(viewer) { error("Unexpected title lookup") })
            assertFalse(host.open(row, viewer))
        }
        assertTrue(host.native.isEmpty())
        assertTrue(host.site.isEmpty())
    }

    @Test
    fun unsafeOrAmbiguousLinksLeaveTheTextVisibleDespiteAnEpisodeObjectId() = runBlocking {
        val host = Host()
        for (path in listOf(
            "https://outside.invalid/catalog/item/1",
            "/catalog/item/first%2Fsecond",
            "/catalog/item/1?comment=3#comment-4",
            "/catalog/collection/0",
            "/profile/notifications#comment-1",
        )) {
            val row = notice.copy(clickUrl = path, type = "episode", objectId = 7)
            val target = row.destination(42) { error("Unexpected title lookup") }
            assertNull(target, path)
            assertFalse(host.openResolved(row, target), path)
        }
        assertTrue(host.native.isEmpty())
        assertTrue(host.site.isEmpty())
    }

    private class Host(collections: Boolean = true, private val acceptSite: Boolean = true) {
        val native = mutableListOf<NotificationLink>()
        val site = mutableListOf<Pair<String, NotificationLink?>>()
        private val user: (Long) -> Unit = { native += NotificationLink.User(it) }
        private val message: (Long) -> Unit = { native += NotificationLink.Message(it) }
        private val anime: (NotificationLink.Anime) -> Unit = { native += it }
        private val collection: ((Long) -> Unit)? = if (collections) {
            { native += NotificationLink.Collection(it) }
        } else null

        private fun website(url: String, link: NotificationLink?): Boolean {
            site += url to link
            return acceptSite
        }

        fun open(row: SiteNotification, viewer: Long = 42): Boolean = row.openClientNotification(
            viewerId = viewer, onUser = user, onMessage = message, onAnime = anime,
            onCollection = collection, onSite = ::website,
        )

        fun openResolved(row: SiteNotification, target: NotificationLink?): Boolean =
            row.openClientNotification(42, target, user, message, anime, collection, ::website)
    }
}
