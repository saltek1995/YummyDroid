package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopStateTransitionsTest : DesktopRenderFixture() {
    @Test
    fun guestCanCloseThePosterAndChangeVoiceWithoutStartingPlayback() = runBlocking(Dispatchers.Swing) {
        val state = startAtTitle(1, signedIn = false)
        val title = checkNotNull(state.details).info.title
        withScene(state, 1280, 780) {
            settle()
            val poster = scene.semanticsOwners.first().rootSemanticsNode.descendants().single {
                title in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() && it.isEnabledAction()
            }
            scene.click(poster)
            settle()
            assertTrue(scene.semanticsOwners.last().rootSemanticsNode.descendants().any {
                it.config.getOrNull(SemanticsProperties.PaneTitle) == title
            })
            press(Key.Escape)
            assertEquals(1L, state.visibleTitle)
            scene.click(scene.action("Серии"))
            settle()
            scene.click(scene.action("Озвучка · Ветер · 12 серий"))
            settle()
            scene.click(scene.action("Волна"))
            settle()
            scene.action("Озвучка · Волна · 12 серий")
            val selected = state.preferences.playbackSelections.read(null, 1)
            assertEquals(checkNotNull(state.details).videos.first { it.dubbing == "Волна" }.groupKey, selected?.groupKey)
            assertNull(state.preferences.playbackSelections.read(42, 1))
            press(Key.Escape)
            scene.focused("Серии")
            assertNull(state.player.session)
        }
    }

    @Test
    fun cancellingResetPreservesTheResumePointAndConfirmingReturnsFocusToPlay() = runBlocking(Dispatchers.Swing) {
        val state = startWithResumeRow()
        state.open(1)
        state.awaitLoaded()
        withScene(state, 1280, 780) {
            settle()
            scene.click(scene.action("Сбросить просмотр"))
            settle()
            scene.focused("Отмена")
            press(Key.Escape)
            scene.focused("Сбросить просмотр")
            assertEquals(510_000L, state.history.single().positionMs)
            press(Key.Enter)
            scene.visible("Удалить прогресс всех серий этого аниме на этом устройстве?")
            scene.click(scene.action("Сбросить"))
            awaitLabel("Смотреть", clickable = true)
            scene.focused("Смотреть")
            assertTrue(state.episodeHistory(1).isEmpty())
            scene.assertAbsent("Сбросить просмотр")
        }
    }

    @Test
    fun retryLoadsTheStatusAndAFailedFavoriteEditRestoresTheConfirmedMark() = runBlocking(Dispatchers.Swing) {
        val reads = AtomicInteger()
        val writes = AtomicInteger()
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime", "/video/watch-history", "/anime/1/recommendations" -> "[]"
                "/comments/anime/1" -> """{"comments":[]}"""
                "/users/42/lists" -> throw IOException("No cached account index")
                "/anime/1" -> """{"anime_id":1,"title":"First"}"""
                "/anime/1/list" -> {
                    if (reads.incrementAndGet() == 1) throw IOException("List unavailable")
                    """{"list":1}"""
                }
                "/anime/1/list/fav" -> {
                    assertEquals("PUT", request.method)
                    writes.incrementAndGet()
                    throw IOException("Favorite rejected")
                }
                else -> throw AssertionError(path)
            }
        }
        val state = startWithCatalog(DesktopCatalog(api) { true }, profile = UserProfile(42, "Viewer", ""))
        state.open(1)
        state.awaitLoaded()
        withScene(state, 1280, 780) {
            val retry = "Загрузить списки заново"
            val favorite = "Добавить в любимые на сайте"
            awaitLabel(retry, clickable = true)
            scene.click(scene.action(retry))
            awaitLabel(favorite, clickable = true)
            scene.assertAbsent(retry)
            scene.click(scene.action(favorite))
            awaitLabel("Не удалось связаться с сайтом. Попробуйте ещё раз.")
            scene.action(favorite)
            assertEquals(UserAnimeMark(UserAnimeListMark.Planned), state.viewerMarks[1L])
            assertEquals(2, reads.get())
            assertEquals(1, writes.get())
        }
    }

    @Test
    fun backDismissesTheGuestResumePromptAndPlayerFailureKeepsTheLocalPosition() = runBlocking {
        val shelf = DesktopShelf(temporary.newFolder())
        val folder = temporary.newFolder()
        val video = VideoVariant(11, 1, "Player", 2, "Voice", "1", "", 0, 100, 0)
        val file = folder.resolve(desktopMp4FileName(video)).apply { writeText("recording") }
        val key = desktopLocalKey(file, file.length(), file.lastModified())
        val position = DesktopLocalPosition(45_000, 100_000)
        shelf.localResume.save(0, key, position)
        val starts = mutableListOf<Long>()
        val player = object : DesktopVideoPlayer by DesktopPlayback() {
            override suspend fun playRecordings(
                queue: DesktopRecordingQueue, resumeMs: Long,
                onProgress: (DesktopDownloads.Recording, Long, Long) -> Unit,
            ) {
                starts += resumeMs
                throw IOException("Private player error")
            }
        }
        val catalog = DesktopCatalog(offlineCommunityApi { throw AssertionError(it.url) }) { false }
        val state = coroutineScope {
            val downloads = DesktopDownloads(this, folder)
            val window = DesktopState(this, catalog, shelf, player, downloads)
            window.start()
            window.select(BrowseSection.Downloads)
            downloads.savedTitlesFor(0)
            val saved = checkNotNull(downloads.recordings).single()
            window.chooseRecording(saved)
            assertEquals(position, window.localChoice?.position)
            window.back()
            assertFalse(window.hasBlockingDialog)
            assertEquals(BrowseSection.Downloads, window.section)
            assertTrue(starts.isEmpty())
            window.chooseRecording(saved)
            window.confirmLocalResume(resume = true)
            window
        }
        assertEquals(listOf(45_000L), starts)
        assertEquals(desktopText(state.preferences.uiLanguage, R.string.viewer_video_open_failed), state.message)
        assertEquals(position, state.positions[key])
        assertEquals(position, shelf.localResume.positions(0)[key])
        assertNull(state.localChoice)
    }

    @Test
    fun failedGuestHistoryClearKeepsTheRowsUntilStorageIsAvailableAgain() = runBlocking {
        val directory = temporary.newFolder()
        val shelf = DesktopShelf(directory)
        val catalog = fixtures.offlineCatalog()
        val card = catalog.search("", BrowseFilters(), 0, null).value.first()
        shelf.save(0, DesktopProgress(card, 101, "1", "Студия|Ветер", 30_000, 100_000, 1))
        val state = startWithCatalog(catalog, shelf)
        state.select(BrowseSection.History)
        val original = state.items.single()
        val blocked = directory.resolve("local-resume-0.json")
        assertTrue(blocked.mkdir())
        state.clearHistory()
        withTimeout(5_000) { while (state.message == null) yield() }
        assertEquals(desktopText(state.preferences.uiLanguage, R.string.viewer_history_clear_failed), state.message)
        assertEquals(original, state.items.single())
        assertEquals(original.id, shelf.history(0).single().anime.id)
        assertTrue(blocked.delete())
        state.clearHistory()
        withTimeout(5_000) { while (state.history.isNotEmpty()) yield() }
        assertTrue(state.items.isEmpty())
        assertTrue(shelf.history(0).isEmpty())
    }

    @Test
    fun unfinishedHistoryReflectsMarkChangesWithoutLeavingTheFilterOrLosingTheGrid() = runBlocking {
        val viewer = UserProfile(42, "Viewer", "")
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.setHistoryMode(viewer.id, SiteHistoryMode.Disabled)
        val catalog = fixtures.offlineCatalog()
        val first = catalog.search("", BrowseFilters(), 0, null).value.first()
        shelf.save(viewer.id, DesktopProgress(first, 101, "1", "Студия|Ветер", 30_000, 100_000, 1))
        val state = startWithCatalog(catalog, shelf, viewer)
        state.select(BrowseSection.History)
        state.openFilters()
        val filters = checkNotNull(state.accountNavigation)
        state.openSiteList(filters, CatalogTarget.Ongoing)
        assertSame(filters, state.accountNavigation)
        assertEquals(DesktopPanel.Filters, state.panel)
        state.applyFilters(BrowseFilters(unfinishedOnly = true))
        withTimeout(5_000) { while (state.historyFiltering) yield() }
        val grid = state.grid
        assertEquals(listOf(1L), state.items.map { it.id })
        state.markChanged(state.sessionRevision, 1, UserAnimeMark(UserAnimeListMark.Watched))
        assertTrue(state.items.isEmpty())
        state.markChanged(state.sessionRevision, 1, UserAnimeMark())
        assertEquals(listOf(1L), state.items.map { it.id })
        assertSame(grid, state.grid)
        assertTrue(state.historyFilters.unfinishedOnly)
    }
}
