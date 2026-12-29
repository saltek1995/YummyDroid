package me.yummydroid.app.ui

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.ContentContext
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.BrowseFilters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopConnectivityTest {
    @get:Rule val folder = TemporaryFolder()
    private val saved by lazy { folder.newFolder() }
    private val requests = CopyOnWriteArrayList<String>()
    @Volatile private var connected = true
    private var reachable = true
    private val changes = MutableSharedFlow<Unit>()
    private var probes = 0

    private fun CoroutineScope.client(response: (String) -> String = { "[]" }): DesktopState {
        val api = offlineCommunityApi {
            val path = it.url.encodedPath
            requests.add(path)
            response(path)
        }
        return DesktopState(
            this, DesktopCatalog(api) { connected }, DesktopShelf(folder.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, saved),
        )
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(5_000) {
        while (!predicate()) delay(5)
    }

    private suspend fun CoroutineScope.monitored(state: DesktopState, actions: suspend DesktopState.() -> Unit) {
        val monitor = state.monitorConnectivity(
            this, MutableStateFlow(true), changes,
            checkSite = { probes++; "https://fixture.invalid".takeIf { reachable } },
            confirmLoss = { delay(1) },
        )
        try {
            await { changes.subscriptionCount.value == 1 }
            state.actions()
        } finally {
            monitor.cancelAndJoin()
        }
    }

    private suspend fun DesktopState.setConnected(value: Boolean) {
        connected = value
        changes.emit(Unit)
        await { context.offline != value }
    }

    @Test
    fun offlineStartupAndUnverifiedTransportUseDownloadsUntilManualRetrySucceeds() = runBlocking {
        connected = false
        val state = client()
        state.start()
        monitored(state) {
            val original = preferences.sections
            assertEquals(listOf(BrowseSection.Downloads), sections)
            assertEquals(BrowseSection.Downloads, section)
            assertTrue(shelfPage.offline)
            assertFalse(shelfPage.searchable)
            val navigation = DesktopNavigation()
            assertSame(navigation.settings, navigation.toolbarEntry(this))
            select(BrowseSection.History)
            select(BrowseSection.Catalog, CatalogTarget.Ongoing)
            applySearch("One Piece")
            back()
            assertEquals(BrowseSection.Downloads, section)
            assertNull(currentPage)
            assertTrue(catalog.search("", BrowseFilters(), 0, null).offlineFallback)
            reachable = false
            connected = true
            changes.emit(Unit)
            await { probes > 0 }
            assertTrue(context.offline)
            assertFalse(online)
            assertTrue(requests.isEmpty())
            reachable = true
            reload()
            await { online && !loading && requests.contains("/anime") }
            assertEquals(original, sections)
            assertEquals(BrowseSection.Catalog, section)
            assertTrue(shelfPage.searchable)
        }
    }

    @Test
    fun confirmedLossCancelsPendingCatalogAndRestoresHistoryWithoutChangingItsOrder() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val state = client {
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            """[{"anime_id":1,"title":"Late"}]"""
        }
        state.start()
        try {
            withTimeout(5_000) { started.await() }
            monitored(state) {
                setConnected(false)
                release.countDown()
                assertEquals(BrowseSection.Downloads, section)
                assertFalse(loading)
                assertTrue(items.isEmpty())
                setConnected(true)
                await { items.singleOrNull()?.id == 1L }
                select(BrowseSection.History)
                setConnected(false)
                assertEquals(BrowseSection.Downloads, section)
                setConnected(true)
                assertEquals(BrowseSection.History, section)
                assertEquals(2, requests.count { it == "/anime" })
            }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun interruptedOnlineTitleReloadsInPlaceAndBackWhileOfflineReturnsToDownloads() = runBlocking {
        val state = client { path ->
            if (path == "/anime/7") """{"anime_id":7,"title":"Title"}""" else "[]"
        }
        state.start()
        monitored(state) {
            await { !loading }
            open(7)
            await { details != null }
            val previousScroll = detailsScroll
            setConnected(false)
            assertTrue(checkNotNull(details).offlineMode)
            setConnected(true)
            await { details?.offlineMode == false }
            assertEquals(2, requests.count { it == "/anime/7" })
            assertSame(previousScroll, detailsScroll)
            setConnected(false)
            back()
            assertNull(selected)
            assertEquals(BrowseSection.Downloads, section)
        }
    }

    @Test
    fun explicitlyOpenedDownloadStaysLocalAfterRecoveryAndNeverQueriesTitle() = runBlocking {
        val video = VideoVariant(
            101, 7, "Player", playerId = 2, dubbing = "AniLibria", episode = "1",
            index = 0, url = "", durationSeconds = 100, views = 0,
        )
        saved.resolve(desktopMp4FileName(video)).writeBytes(byteArrayOf(1, 2, 3))
        DesktopDownloadTickets.save(saved, DesktopDownloadTicket(video, "Local", createdAt = 1, complete = true))
        connected = false
        val state = client()
        state.start()
        monitored(state) {
            await { downloads.savedTitles.isNotEmpty() }
            openSavedTitle(downloads.savedTitles.single())
            assertNotNull(details)
            setConnected(true)
            assertTrue(online)
            assertTrue(checkNotNull(details).offlineMode)
            assertEquals(101L, checkNotNull(details).videos.single().id)
            back()
            assertEquals(BrowseSection.Downloads, section)
            assertTrue(requests.isEmpty())
        }
    }

    @Test
    fun libraryAndSubscriptionsRequireViewerAndRemoteCatalogRequiresVerifiedConnection() {
        val viewer = ContentContext(42, offline = true)
        val guest = viewer.copy(profileId = null)
        for (target in CatalogTarget.entries) {
            val entry = CatalogEntry(null, target)
            assertFalse(entry.accessible(guest))
            val saved = target == CatalogTarget.Library || target == CatalogTarget.Subscriptions
            assertEquals(saved, entry.accessible(viewer))
            assertEquals(saved, entry.accessible(viewer.copy(offline = false), repositoryAvailable = false))
        }
        assertFalse(CatalogEntry(null, CatalogTarget.Library, id = 43).accessible(viewer))
        assertTrue(CatalogEntry(null, CatalogTarget.Top).accessible(guest.copy(offline = false)))
    }

    @Test
    fun networkHintUsesInterfaceFallbackForUnavailableOrInconclusiveWindowsProbe() {
        assertFalse(WindowsConnectivity.hasInternet(1) { error("definite loss") })
        assertTrue(WindowsConnectivity.hasInternet(3) { error("confirmed internet") })
        for (hint in listOf(null, 0, 2, 4, 5)) {
            assertFalse(WindowsConnectivity.hasInternet(hint) { false })
            assertTrue(WindowsConnectivity.hasInternet(hint) { true })
        }
    }

    @Test
    fun offlineManualAndAutomaticUpdatesDoNotStartRequests() = runBlocking {
        val checks = DesktopUpdates(this, "1.0", online = { false }) { error("unexpected release request") }
        assertNull(checks.checkOnStartup(true))
        checks.checkManually()
        assertEquals(UpdateCheck.Failure.Offline, checks.state)
    }
}
