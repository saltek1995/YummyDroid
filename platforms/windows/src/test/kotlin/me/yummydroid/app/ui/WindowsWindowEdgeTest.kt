package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import java.awt.Dimension
import java.awt.Rectangle
import java.awt.geom.AffineTransform
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.FeedSection
import me.yummydroid.app.PersonalFeedPreferences
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class WindowsWindowEdgeTest : DesktopRenderFixture() {
    @Test
    fun fractionalDpiKeepsTheWholeVideoAboveTheTaskbarOnALeftHandMonitor() {
        val minimum = windowsTrackingMinimum(
            minimumWindowSize(Dimension(960, 540)), AffineTransform.getScaleInstance(1.375, 1.375),
        )
        assertEquals(Dimension(495, 358), minimum)
        val work = Rectangle(-1680, -220, 1650, 1000)
        val current = Rectangle(-300, 520, 600, 500)
        val ratio = 16.0 / 9
        val fitted = fitVideoBounds(current, work, minimum, ratio)
        assertEquals(Rectangle(-666, 422, 636, 358), fitted)
        assertTrue(work.contains(fitted))
        assertEquals(fitted, fitVideoBounds(fitted, work, minimum, ratio))
        val short = Rectangle(work.x, work.y, work.width, minimum.height - 1)
        assertEquals(current, fitVideoBounds(current, short, minimum, ratio))
    }

    @Test
    fun minimizingFullscreenOnAMaximizedSecondDisplayKeepsTheLastFloatingSizeOnRestart() = runBlocking {
        val primary = Rectangle(0, 32, 1366, 736)
        val secondary = Rectangle(-1600, 0, 1600, 860)
        val store = DesktopWindowPlacementStore(temporary.root, listOf(primary, secondary))
        val window = WindowState(position = WindowPosition((-1260).dp, 80.dp), width = 900.dp, height = 540.dp)
        val controller = DesktopWindowController(store, window)
        controller.toggleMaximized()
        window.position = WindowPosition((-1600).dp, 0.dp)
        window.size = DpSize(1600.dp, 860.dp)
        controller.setFullscreen(true, true) {
            val previous = window.size
            window.size = DpSize(1600.dp, 900.dp)
            val restore = { window.size = previous }
            restore
        }
        controller.minimize()
        controller.setFullscreen(false, true) { error("Unexpected second expansion") }
        assertTrue(window.isMinimized)
        assertFalse(controller.fullscreen)
        assertEquals(WindowPlacement.Maximized, window.placement)
        assertEquals(DpSize(1600.dp, 860.dp), window.size)
        controller.capturePlacement()
        store.save()
        assertEquals(
            DesktopWindowPlacement(-1260, 80, 900, 540, maximized = true),
            DesktopWindowPlacementStore(temporary.root, listOf(primary, secondary)).initial,
        )
        assertEquals(
            DesktopWindowPlacement(233, 130, 900, 540, maximized = true),
            DesktopWindowPlacementStore(temporary.root, listOf(primary)).initial,
        )
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun guestCanRetryAFailedTitleAndAltLeftRestoresTheOriginalCatalogCard() = runBlocking(Dispatchers.Swing) {
        val attempts = AtomicInteger()
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime" -> """[{"anime_id":1,"title":"First"}]"""
                "/anime/1" -> {
                    if (attempts.incrementAndGet() == 1) throw IOException("Interrupted response")
                    firstTitle
                }
                "/anime/1/recommendations" -> "[]"
                "/comments/anime/1" -> """{"comments":[]}"""
                else -> throw AssertionError(path)
            }
        }
        val state = startWithCatalog(DesktopCatalog(api) { true })
        val originalGrid = state.grid
        withScene(state, 1200, 750, density = 1.25f) {
            settle()
            scene.click(scene.action("First"))
            awaitLabel("Повторить", clickable = true)
            scene.visible(checkNotNull(state.error))
            scene.focused("Повторить")
            assertEquals(1, attempts.get())
            val failedScroll = state.detailsScroll
            press(Key.Enter)
            awaitLabel("Серии", clickable = true)
            assertSame(failedScroll, state.detailsScroll)
            assertEquals(2, attempts.get())
            assertNull(state.error)
            scene.assertAbsent("Повторить")
            scene.sendKeyEvent(KeyEvent(Key.DirectionLeft, KeyEventType.KeyDown, isAltPressed = true))
            settle()
            assertEquals(1L, state.visibleTitle)
            scene.sendKeyEvent(KeyEvent(Key.DirectionLeft, KeyEventType.KeyUp, isAltPressed = true))
            settle()
            assertNull(state.selected)
            assertSame(originalGrid, state.grid)
            scene.focused("First")
        }
    }

    @Test
    fun recentlyAddedOpensAsItsOwnPageAndEscapeRestoresTheGuestFeedHeading() = runBlocking(Dispatchers.Swing) {
        val state = startWithCatalog(DesktopCatalog(fixtures.offlineCatalog().api) { true })
        state.preferences.feed.save(null, PersonalFeedPreferences(hidden = FeedSection.entries.toSet() - FeedSection.Latest))
        state.select(BrowseSection.Catalog, CatalogTarget.Feed)
        val feed = state.feed
        val heading = "Недавно добавленные"
        withScene(state, 1280, 720) {
            awaitLabel(heading, clickable = true)
            scene.click(scene.action(heading))
            state.awaitLoaded()
            settle()
            assertEquals(CatalogTarget.Latest, state.list)
            scene.assertSectionPage(heading, "Поиск", "Фильтры")
            scene.action(titles.first())
            press(Key.Escape)
            awaitLabel(heading, clickable = true)
            assertEquals(CatalogTarget.Feed, state.list)
            assertSame(feed, state.feed)
            assertEquals(FeedSection.Latest, feed.openedSection)
            scene.focused(heading)
        }
    }

    @Test
    fun finishingAgainAfterDismissingTheSequelGivesTheNewPromptKeyboardFocus() = runBlocking(Dispatchers.Swing) {
        val starts = mutableListOf<Long>()
        val player = object : DesktopVideoPlayer by DesktopPlayback() {
            override var completedVideoId: Long? = null
            override suspend fun playEpisodes(
                title: String, playback: DesktopEpisodePlayback, resumeMs: Long,
                onProgress: (VideoVariant, Long, Long) -> Unit,
            ) {
                val id = playback.queue.episodes[playback.queue.startIndex].id
                starts += id
                completedVideoId = id.takeIf { it == 102L }
            }
        }
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime", "/anime/1/recommendations", "/anime/2/recommendations" -> "[]"
                "/comments/anime/1", "/comments/anime/2" -> """{"comments":[]}"""
                "/anime/1" -> firstTitle.dropLast(1) + ""","viewing_order":[
                    {"anime_id":1,"title":"First"},{"anime_id":2,"title":"Sequel"}]}"""
                "/anime/2" -> """{"anime_id":2,"title":"Sequel","videos":[
                    {"video_id":201,"number":"1","duration":100,"iframe_url":"https://media.invalid/201.mp4",
                    "data":{"player":"Studio","dubbing":"Voice"}}]}"""
                else -> throw AssertionError(path)
            }
        }
        val state = DesktopState(
            this, DesktopCatalog(api) { true }, DesktopShelf(temporary.newFolder()), player,
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        state.open(1)
        state.awaitLoaded()
        val finale = checkNotNull(state.details).videos.single { it.id == 102L }
        withScene(state, 960, 600) {
            settle()
            state.play(finale, 0)
            awaitLabel("Не сейчас", clickable = true)
            val firstRequest = checkNotNull(state.nextTitleSuggestion).requestId
            scene.click(scene.action("Не сейчас"))
            awaitDismissal("Не сейчас")
            assertNull(state.nextTitleSuggestion)
            assertEquals(1L, state.visibleTitle)
            assertEquals(listOf(102L), starts)
            state.play(finale, 0)
            awaitLabel("Не сейчас", clickable = true)
            assertTrue(firstRequest != checkNotNull(state.nextTitleSuggestion).requestId)
            scene.focused("Смотреть")
            press(Key.Enter)
            withTimeout(5_000) { while (starts.size < 3) delay(5) }
            assertEquals(listOf(102L, 102L, 201L), starts)
            assertNull(state.nextTitleSuggestion)
            assertEquals(2L, state.visibleTitle)
            press(Key.Escape)
            assertEquals(1L, state.visibleTitle)
        }
    }

    @Test
    fun episodeMenuRequiresConfirmationBeforeUpdatingTheSignedInViewersHistory() = runBlocking(Dispatchers.Swing) {
        val writes = CopyOnWriteArrayList<String>()
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime", "/anime/1/recommendations", "/video/watch-history", "/users/42/lists" -> "[]"
                "/comments/anime/1" -> """{"comments":[]}"""
                "/anime/1" -> firstTitle
                "/anime/1/list" -> """{"list":1}"""
                "/video/101" -> {
                    writes += "${request.method} ${request.header("Authorization")}"
                    "true"
                }
                else -> throw AssertionError(path)
            }
        }
        val state = startWithCatalog(DesktopCatalog(api) { true }, profile = UserProfile(42, "Юки", ""))
        withTimeout(5_000) { while (state.historyLoading) delay(5) }
        state.open(1)
        state.awaitLoaded()
        withScene(state, 960, 600) {
            settle()
            scene.click(scene.action("Серии"))
            settle()
            scene.focused("Серия 1")
            press(Key.F10)
            val mark = "Отметить просмотр"
            scene.click(scene.action(mark))
            settle()
            scene.action("Отмена")
            assertTrue(writes.isEmpty())
            scene.click(scene.action(mark))
            awaitDismissal(mark)
            withTimeout(5_000) { while (writes.isEmpty() || state.historyLoading) delay(5) }
            assertEquals(listOf("PUT Bearer offline-session"), writes.toList())
            assertEquals(listOf(101L), state.episodeHistory(1).map { it.videoId })
            assertFalse(state.sync)
            assertEquals(1L, state.visibleTitle)
        }
    }

    @Test
    fun ratingTheOpenTitleRefreshesBothTheBadgeAndTheReturningCatalogCard() = runBlocking(Dispatchers.Swing) {
        val votes = AtomicInteger()
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime" -> """[{"anime_id":1,"title":"First","rating":6.0}]"""
                "/anime/1/recommendations", "/video/watch-history", "/users/42/lists" -> "[]"
                "/comments/anime/1" -> """{"comments":[]}"""
                "/anime/1" -> if (votes.get() == 0) firstTitle.dropLast(1) + ""","rating":6.0}"""
                    else """{"anime_id":1,"title":"First","user_rating":10}"""
                "/anime/1/list" -> """{"list":1}"""
                "/anime/1/rate" -> {
                    assertEquals("PUT", request.method)
                    assertEquals("Bearer offline-session", request.header("Authorization"))
                    votes.incrementAndGet()
                    "{}"
                }
                "/anime/1/rates" -> """[{"rating":10,"count":1},{"rating":6,"count":3}]"""
                else -> throw AssertionError(path)
            }
        }
        val state = startWithCatalog(DesktopCatalog(api) { true }, profile = UserProfile(42, "Юки", ""))
        withScene(state, 960, 600) {
            settle()
            scene.click(scene.action("First"))
            awaitLabel("В планах")
            val titleLayers = scene.semanticsOwners.size
            scene.click(scene.action("6.0"))
            awaitLabel("Оценка 10", clickable = true)
            scene.click(scene.action("Оценка 10"))
            awaitDismissal("Оценка 10")
            assertEquals(1, votes.get())
            assertEquals(10, state.details?.info?.userRating)
            scene.action("7.0", "Общая оценка: 7.0. Ваша оценка: 10")
            // The score and focus can return while the outgoing modal still receives keyboard events.
            withTimeout(5_000) {
                while (scene.semanticsOwners.size != titleLayers ||
                    scene.focusedNodes().none { "7.0" in it.labels() }
                ) {
                    settle()
                    delay(5)
                }
            }
            press(Key.Escape)
            awaitLabel("First", clickable = true)
            assertNull(state.visibleTitle)
            scene.focused("First")
            val card = state.items.single()
            assertEquals(10, card.userRating)
            assertEquals(7.0, checkNotNull(card.rating), 0.0)
        }
    }

    private val firstTitle = """{"anime_id":1,"title":"First","videos":[
        {"video_id":101,"number":"1","duration":100,"iframe_url":"https://media.invalid/101.mp4",
         "data":{"player":"Studio","dubbing":"Voice"}},
        {"video_id":102,"number":"2","duration":100,"iframe_url":"https://media.invalid/102.mp4",
         "data":{"player":"Studio","dubbing":"Voice"}}]}"""
}
