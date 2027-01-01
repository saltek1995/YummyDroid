package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.rememberSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderEpisodesTest : DesktopRenderFixture() {
    @Test fun singleEpisodeOpensTheSavedVoiceDirectlyWithoutAnEpisodeButton() = runBlocking(Dispatchers.Swing) {
        val started = CompletableDeferred<Pair<Long, Long>>()
        val player = object : DesktopVideoPlayer by DesktopPlayback() {
            override suspend fun playEpisodes(
                title: String, playback: DesktopEpisodePlayback, resumeMs: Long,
                onProgress: (VideoVariant, Long, Long) -> Unit,
            ) {
                started.complete(playback.queue.episodes[playback.queue.startIndex].id to resumeMs)
            }
        }
        val state = DesktopState(
            this, fixtures.offlineCatalog(), DesktopShelf(temporary.newFolder()), player, DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        state.open(5)
        state.awaitLoaded()
        val saved = checkNotNull(state.details).videos.single { it.id == 201L }
        state.preferences.playbackSelections.rememberSource(state.profile?.id, saved)
        withScene(state, 960, 540) {
            settle()
            scene.assertAbsent("Серии", "Серия 1")
            capture("episodes-movie")
            scene.focused("Смотреть")
            press(Key.Enter)
            assertEquals(201L to 0L, withTimeout(5_000) { started.await() })
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test fun episodeActionsOnlyOfferWatchMarksToSignedInViewers() = runBlocking(Dispatchers.Swing) {
        for (signedIn in listOf(false, true)) {
            val state = startOffline(signedIn)
            state.open(fixtures.longTitleId)
            state.awaitLoaded()
            withScene(state, 960, 540) {
                settle()
                scene.focused("Смотреть")
                press(Key.DirectionRight)
                scene.focused("Серии")
                press(Key.Enter)
                scene.action("Серия 1")
                press(Key.DirectionDown)
                scene.focused("Серия 1")
                repeat(3) { scene.sendKeyEvent(KeyEvent(Key.F10, KeyEventType.KeyDown)) }
                settle()
                scene.assertAbsent("Отметить просмотр", "Снять отметку о просмотре")
                scene.sendKeyEvent(KeyEvent(Key.F10, KeyEventType.KeyUp))
                settle()
                scene.assertAbsent("Поделиться серией", "Ссылка для YummyDroid")
                if (signedIn) {
                    scene.action("Отметить просмотр")
                    scene.action("Снять отметку о просмотре")
                    press(Key.Escape)
                    scene.focused("Серия 1")
                    press(Key.F10)
                    scene.action("Отметить просмотр")
                    press(Key.Escape)
                } else {
                    scene.assertAbsent("Отметить просмотр", "Снять отметку о просмотре")
                }
                scene.focused("Серия 1")
                press(Key.Escape)
                scene.focused("Серии")
            }
        }
    }

    @Test fun longEpisodeListSupportsPagingAndJumpingToTheLastEpisodeByNumber() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.open(fixtures.longTitleId)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Серии"))
            capture("episodes-long")
            val pager = scene.action("Перейти к серии").boundsInWindow
            val firstRow = scene.action("Серия 1").boundsInWindow.top
            scene.assertAbsent("Серия 1181")
            press(Key.DirectionDown)
            scene.focused("Серия 1")
            repeat(4) { press(Key.DirectionDown) }
            scene.focused("Перейти к серии")
            press(Key.DirectionUp)
            scene.focused("Серия 18")
            press(Key.PageDown)
            scene.focused("Серия 21")
            press(Key.DirectionRight)
            scene.focused("Серия 22")
            press(Key.PageUp)
            scene.focused("Серия 1")
            scene.click(scene.action("Перейти к серии"))
            capture("episode-ranges")
            val lastRange = scene.action("401-420")
            assertTrue("The last visible range must fit above the edge", lastRange.boundsInRoot.height >= lastRange.size.height - 1f)
            scene.assertNoDialogHeader("Перейти к серии")
            scene.visible("Перейти к серии")
            scene.visible("Номер серии")
            typeInFocusedField("1182")
            settle()
            scene.visible("Серия не найдена")
            typeInFocusedField("1181")
            settle()
            scene.assertAbsent("Серия не найдена")
            press(Key.Enter)
            capture("episodes-last")
            scene.focused("Серия 1181")
            scene.assertAbsent("Серия 1")
            assertEquals(firstRow, scene.action("Серия 1181").boundsInWindow.top, 0f)
            assertEquals(pager, scene.action("Перейти к серии").boundsInWindow)
            press(Key.DirectionDown)
            scene.focused("Перейти к серии")
            press(Key.DirectionLeft)
            scene.focused("Предыдущие")
            press(Key.Enter)
            scene.focused("Предыдущие")
            scene.action("Серия 1161")
            assertEquals(pager, scene.action("Перейти к серии").boundsInWindow)
            scene.click(scene.action("Далее"))
            settle()
            scene.focused("Предыдущие")
            scene.action("Серия 1181")
            assertEquals(pager, scene.action("Перейти к серии").boundsInWindow)
            scene.click(scene.action("Перейти к серии"))
            settle()
            press(Key.Escape)
            scene.focused("Перейти к серии")
            scene.action("Серия 1181")
            press(Key.Escape)
            scene.focused("Серии")
            assertEquals(fixtures.longTitleId, state.selected)
        }
    }

    @Test fun shortEpisodeDialogShowsTheResumeRowFromItsFirstFrame() = runBlocking(Dispatchers.Swing) {
        val videos = fixtures.offlineCatalog().details(fixtures.longTitleId, null).videos
        val sources = DesktopEpisodeSources(fixtures.longTitleId, videos)
        val presentation = sources.catalog.presentation(sources.initialGroup(null))
        val resume = HeroResumeTarget(presentation.displayVideos[1179], 510_000)
        val scene = ImageComposeScene(960, 300, Density(1f), coroutineContext = coroutineContext) {
            AppAppearanceTheme(AppAppearance.Classic) {
                ClientTitleEpisodeDialog(
                    ClientTitleEpisodes(sources.catalog, presentation.selectedSourceKey, resume, emptyList(), { _, _ -> }, {}),
                    offline = false, onDismiss = {}, beforePlay = {},
                )
            }
        }
        AutoCloseable { scene.close() }.use {
            var top: Float? = null
            repeat(20) { frame ->
                scene.render(frame * 16_000_000L).close()
                val dialog = scene.semanticsOwners.last().rootSemanticsNode.descendants()
                if (dialog.none { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Серии" }) return@repeat
                val card = scene.action("Серия 1180")
                val bounds = card.boundsInWindow
                assertEquals("Clipped resume row on frame $frame", card.size.height.toFloat(), bounds.height, 0f)
                if (top == null) top = bounds.top
                assertEquals("Resume row moved on frame $frame", top, bounds.top, 0f)
                scene.action("Перейти к серии")
            }
            scene.focused("Серия 1180")
        }
    }
}
