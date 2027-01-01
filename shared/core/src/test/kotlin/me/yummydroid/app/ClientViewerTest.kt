package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.UserProfile

class ClientViewerTest {
    private val viewer = UserProfile(11L, "Viewer", "")
    private val history = GuestHistorySession()

    @Test
    fun newSessionRebindsStorageAndQueueBeforePublishing() {
        val events = mutableListOf<String>()
        val previous = history.refresh()
        activateClientViewer(
            previous = 7L, profile = viewer, activation = ViewerActivation.Interactive,
            history = history, retireSession = { events += "retire" }, changeOwner = { events += "change" },
            bindHistory = { id, cached ->
                assertFalse(cached)
                assertEquals(11L, id)
                events += "history"
            },
            bindDownloads = { id ->
                assertFalse(previous.isCurrent)
                events += "downloads"
                id
            },
        ) { auth, queueOwner ->
            assertEquals(viewer, auth.profile)
            assertFalse(auth.loading)
            assertEquals(queueOwner, auth.profile?.id)
            events += "publish"
        }
        assertEquals(listOf("retire", "change", "history", "downloads", "publish"), events)
    }

    @Test
    fun restoringAnExistingCachedIdentityDoesNotSimulateAViewerChange() {
        activateClientViewer(
            previous = viewer.id, profile = viewer, activation = ViewerActivation.Cached,
            history = history, retireSession = { error("Initial snapshot") },
            changeOwner = { error("Same viewer") },
            bindHistory = { _, cached -> assertTrue(cached) }, bindDownloads = { it },
        ) { auth, id ->
            assertTrue(auth.loading)
            assertEquals(viewer.id, id)
        }
    }

    @Test
    fun restoringWhilePlayingDefersContentLoadingUntilTheViewerReturnsHome() {
        val player = AppRoute.Player(episodeFixture(1, 7, "Player", "Voice"), "Title")
        val sections = mutableListOf<BrowseSection>()
        fun restore(route: AppRoute) = route.restoreVisibleContent(
            BrowseSection.Downloads, contextChanged = true,
            loadSection = { sections += it },
            loadTitle = { error("No details page is visible") },
        )

        restore(player)
        assertTrue(sections.isEmpty())
        restore(player.afterViewerChange())
        assertEquals(listOf(BrowseSection.Downloads), sections)
    }

    @Test
    fun localHistoryModeNeverCollectsGuestDataForUpload() = runBlocking {
        activateClientViewer(
            previous = null, profile = viewer, activation = ViewerActivation.Interactive,
            history = history, readSiteHistory = false, retireSession = {},
            bindHistory = { _, _ -> }, bindDownloads = { it },
        ) { _, _ -> }
        val records = history.refresh().reconcile(emptyList(), { true }, {
            error("Site history disabled")
        }, { error("Unexpected upload") })
        assertTrue(records.isEmpty())
    }
}
