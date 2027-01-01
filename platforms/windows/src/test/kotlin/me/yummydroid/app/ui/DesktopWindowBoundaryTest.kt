package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerEventType
import java.awt.Rectangle
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.R
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.DEFAULT_SEEK_SECONDS
import me.yummydroid.app.data.PlaybackProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopWindowBoundaryTest : DesktopRenderFixture() {
    @Test
    fun windowBoundsCanBeSavedAgainWithoutAnotherDragAfterAnIoFailure() = runBlocking {
        val root = temporary.newFile("settings")
        val areas = listOf(Rectangle(0, 0, 1280, 720))
        val store = DesktopWindowPlacementStore(root, areas)
        val bounds = DesktopWindowPlacement(50, 30, 800, 480, maximized = true)
        store.current = bounds
        store.save()
        assertTrue(root.isFile)
        assertTrue(root.delete())
        store.save()
        assertEquals(bounds, DesktopWindowPlacementStore(root, areas).initial)
    }

    @Test
    fun unknownPreferenceTypeFallsBackIndependentlyAndCanBeRepaired() {
        val store = DesktopTestPreferences()
        store.put("client.seek_seconds", "x30")
        store.put("client.show_continue", "bfalse")
        val preferences = DesktopPreferences(store)
        assertEquals(DEFAULT_SEEK_SECONDS, preferences.current.seekSeconds)
        assertFalse(preferences.current.showContinue)
        preferences.save(preferences.current.copy(seekSeconds = 15))
        val reopened = DesktopPreferences(store)
        assertEquals(15, reopened.current.seekSeconds)
        assertFalse(reopened.current.showContinue)
    }

    @Test
    fun returningToGuestSeesAnUndoMadeWhileTheBannerWasClosed() = runBlocking {
        val store = DesktopTestPreferences()
        val banner = DesktopResumeVisibility(store)
        val settings = DesktopResumeVisibility(store)
        val progress = PlaybackProgress(42, 2, "Recent", "", "group", "2", 42_000, 120_000, 10)
        settings.hide(null, progress)
        settings.hide(7, progress.copy(updatedAtMs = 20))
        withTimeout(5_000) {
            assertEquals(mapOf(42L to 10L), banner.observe(null).first())
            settings.undo(null)
            assertEquals(mapOf(42L to 20L), banner.observe(7).first())
            assertTrue(banner.observe(null).first().isEmpty())
        }
    }

    @Test
    fun dismissingSearchLeavesTheScrolledCatalogForTheNextBackAction() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            assertTrue(state.grid.dispatchRawDelta(120f) > 0f)
            settle()
            val offset = state.grid.firstVisibleItemScrollOffset
            assertTrue(offset > 0)
            press(Key.F, ctrl = true)
            assertEquals(DesktopPanel.Search, state.panel)
            val panel = scene.activePanelBounds()
            val backdrop = Offset(panel.left / 2, panel.center.y)
            scene.sendPointerEvent(PointerEventType.Press, backdrop)
            scene.sendPointerEvent(PointerEventType.Release, backdrop)
            settle()
            assertNull(state.panel)
            assertNull(state.selected)
            assertEquals(offset, state.grid.firstVisibleItemScrollOffset)
            press(Key.Escape)
            settle()
            assertFalse(state.grid.canScrollBackward)
            scene.focused("Каталог")
        }
    }

    @Test
    fun filterPanelRetriesTheFailedCatalogOnlyWhenRequested() {
        val requests = AtomicInteger()
        val api = offlineCommunityApi { request ->
            check(request.url.encodedPath == "/anime/catalog")
            if (requests.incrementAndGet() == 1) throw IOException("offline")
            """{"genres":{"genres":[{"title":"Драма","href":"drama"}]}}"""
        }
        var closed = false
        withSettingsWindow({
            DesktopFilters(api, BrowseFilters(), { error("Unexpected submission") }, { closed = true })
        }) {
            assertEquals(0, requests.get())
            activate(R.string.ui_genres)
            withTimeout(5_000) { while (!shows(R.string.ui_retry)) settle() }
            assertTrue(shows(R.string.filter_catalog_failed))
            assertEquals(1, requests.get())
            activate(R.string.ui_retry)
            withTimeout(5_000) { while (!shows("Драма")) settle() }
            assertFalse(shows(R.string.ui_retry))
            assertEquals(2, requests.get())
            press(Key.Escape)
            assertTrue(closed)
        }
    }
}
