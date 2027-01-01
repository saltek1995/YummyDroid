package me.yummydroid.app.ui

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.Density
import java.awt.Dimension
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderWindowTest : DesktopRenderFixture() {
    @Test fun missingAndUnavailableArtworkUseTheSameCoverWithoutNetworkAccess() = runBlocking(Dispatchers.Swing) {
        fun cover(url: String): BufferedImage {
            val scene = ImageComposeScene(160, 240, Density(1f), coroutineContext = coroutineContext) {
                CompositionLocalProvider(LocalDesktopPoster provides { _: String -> null }) {
                    CatalogPoster(11L, url, 160)
                }
            }
            return try {
                scene.render(0).use { image ->
                    checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { data ->
                        ImageIO.read(data.bytes.inputStream())
                    }
                }
            } finally {
                scene.close()
            }
        }
        val empty = cover("")
        val unavailable = cover("fixture:unavailable")
        val pixels = (0 until empty.height).map { empty.getRGB(16, it) }
        assertTrue("The fallback is painted", pixels.distinct().size > 16)
        assertEquals(pixels, (0 until unavailable.height).map { unavailable.getRGB(16, it) })
    }

    @OptIn(InternalComposeUiApi::class)
    @Test fun enterShortcutsDistinguishEditorsFromRemoteAndModifiedInput() = runBlocking(Dispatchers.Swing) {
        for (editor in listOf(false, true)) {
            var keyboard = false
            var submissions = 0
            val focus = FocusRequester()
            val device = ClientInput(keyboardEvent = { keyboard })
            val scene = ImageComposeScene(320, 100, Density(1f), coroutineContext = coroutineContext) {
                CompositionLocalProvider(LocalClientInput provides device) {
                    BasicTextField(
                        state = rememberTextFieldState(),
                        modifier = Modifier.focusRequester(focus).submitOnEnter(control = editor) { submissions++ },
                    )
                }
            }
            try {
                scene.render(0).close()
                assertTrue(focus.requestFocus())
                fun enter(key: Key = Key.Enter, ctrl: Boolean = editor, shift: Boolean = false) {
                    for (type in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) {
                        scene.sendKeyEvent(KeyEvent(key, type, isCtrlPressed = ctrl, isShiftPressed = shift))
                    }
                }
                enter()
                keyboard = true
                enter(shift = true)
                enter(ctrl = !editor)
                assertEquals(0, submissions)
                enter()
                assertEquals(1, submissions)
                enter(Key.NumPadEnter)
                assertEquals(2, submissions)
            } finally {
                scene.close()
            }
        }
    }

    private fun ImageComposeScene.assertToolbarSpacing(account: String = "Аккаунт") {
        val buttons = listOf("Поиск", "Фильтры", "Меню", "Настройки", account,
            "Свернуть", "Развернуть", "Закрыть окно").map { action(it).boundsInRoot }
        val step = buttons[1].center.x - buttons[0].center.x
        buttons.zipWithNext().forEach { (left, right) ->
            assertEquals(left.size, right.size)
            assertEquals(left.top, right.top, 1f)
            assertEquals("Uneven spacing in $buttons", step, right.center.x - left.center.x, 1f)
        }
    }

    @Test fun toolbarFollowsBothGridEdgesInMaximizedAndScaledWindows() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        for ((width, height, density) in listOf(
            Triple(960, 960, 1f), Triple(2560, 1080, 1.25f),
            Triple(1920, 1080, 1f), Triple(2560, 1440, 1.5f),
            Triple(3840, 2160, 2.5f), Triple(3840, 2160, 2f),
        )) {
            withScene(state, width, height, density) {
                settle()
                val tab = scene.action("Каталог").boundsInRoot
                val close = scene.action("Закрыть окно").boundsInRoot
                val count = state.grid.layoutInfo.maxSpan
                val first = scene.action(titles.first()).boundsInRoot
                val last = scene.action(titles[count - 1]).boundsInRoot
                val gutter = 16f * density
                assertEquals(first.top, last.top, 1f)
                assertEquals(first.width, last.width, 1f)
                assertEquals(gutter, first.left, 1f)
                assertEquals(width - gutter, last.right, 1f)
                assertEquals(first.left, tab.left + 3f * density, 1f)
                assertEquals(last.right, close.right - 3f * density, 1f)
                assertEquals(tab.size, close.size)
                scene.assertToolbarSpacing()
                capture("audit-grid-${(density * 100).toInt()}")
                if (width == 3840 && density == 2.5f) {
                    assertEquals(8, count)
                    assertTrue(state.grid.dispatchRawDelta(240f) > 0f)
                    settle()
                    assertEquals(close, scene.action("Закрыть окно").boundsInRoot)
                    assertEquals(first.left, scene.action(titles.first()).boundsInRoot.left, 1f)
                    assertEquals(last.right, scene.action(titles[count - 1]).boundsInRoot.right, 1f)
                    state.grid.dispatchRawDelta(-240f)
                }
            }
        }
    }

    @Test fun scaledDesktopKeepsToolbarAndGridAlignedAndBackConsumesOneClick() = runBlocking(Dispatchers.Swing) {
        val state = DesktopState(
            this, fixtures.offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        withScene(state, 3200, 2000, density = 2.5f) {
            settle()
            val close = scene.action("Закрыть окно").boundsInRoot
            val first = scene.action(titles.first()).boundsInRoot
            val tab = scene.action("Каталог").boundsInRoot
            scene.assertToolbarSpacing()
            assertEquals(40f, first.left, 1f)
            assertEquals(first.left, tab.left + 3f * 2.5f, 1f)
            assertEquals(tab.size, close.size)
            assertEquals(3200f - first.left, close.right - 3f * 2.5f, 1f)
            assertTrue(first.top - close.bottom in 0f..70f)
            scene.click(scene.action(titles.first()))
            state.awaitLoaded()
            settle()
            scene.click(scene.action("Серии"))
            settle()
            scene.focused("Озвучка · Ветер · 12 серий")
            scene.rightClick(scene.action("Серия 1"))
            settle()
            scene.assertAbsent("Серия 1")
            scene.focused("Серии")
            assertEquals(1L, state.selected)
            scene.rightClick(scene.action("Серии"))
            settle()
            assertNull(state.selected)
            scene.focused(titles.first())
        }
    }

    @Test fun adaptiveScreensKeepPrimaryActionsVisible() = runBlocking(Dispatchers.Swing) {
        for ((width, height, density) in listOf(
            Triple(400, 650, 1f), Triple(840, 840, 1f),
            Triple(1024, 440, 1f), Triple(2560, 1080, 1.25f),
        )) {
            val state = startOffline(signedIn = false)
            withScene(state, width, height, density) {
                fun checkRow(vararg labels: String) {
                    val bounds = labels.map { scene.action(it).boundsInRoot }
                    bounds.forEachIndexed { index, rect ->
                        assertTrue("$width × $height, ${labels[index]} outside the viewport: $rect",
                            rect.width > 0 && rect.height > 0 && rect.left >= 0 && rect.right <= width &&
                                rect.top >= 0 && rect.bottom <= height)
                        assertTrue("$width × $height, overlapping actions $bounds",
                            bounds.take(index).none { it.overlaps(rect) })
                    }
                }
                settle()
                checkRow("Настройки", "Аккаунт", "Закрыть окно")
                scene.click(scene.action("Настройки"))
                capture("audit-settings")
                checkRow("Язык интерфейса", "Язык контента", "Тема оформления")
                if (width / density > 1200) {
                    val section = scene.action("Интерфейс и каталог").boundsInRoot
                    val setting = scene.action("Язык интерфейса").boundsInRoot
                    assertTrue("Long setting row $setting", setting.width <= 960f * density)
                    assertEquals(section.left, width - setting.right, 16f * density)
                }
                press(Key.Escape)
                assertNull(state.panel)
                scene.click(scene.action(titles.first()))
                state.awaitLoaded()
                awaitLabel("Серии", clickable = true)
                capture("audit-title")
                checkRow("Смотреть", "Серии")
                scene.click(scene.action("Серии"))
                capture("audit-episodes")
                scene.focused("Озвучка · Ветер · 12 серий")
                press(Key.Escape)
                scene.focused("Серии")
                press(Key.Escape)
                assertNull(state.selected)
                scene.focused(titles.first())
            }
        }
    }

    @Test fun snappedWindowKeepsEveryToolbarActionInsideTheViewport() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        for ((width, height) in listOf(360 to 260, 480 to 320, 600 to 700, 683 to 364, 740 to 480, 800 to 480, 960 to 520)) {
            withScene(state, width, height) {
                settle()
                val before = scene.action("Каталог").boundsInRoot
                scene.click(scene.action("История"))
                settle()
                assertEquals(before, scene.action("Каталог").boundsInRoot)
                val controls = listOf("Каталог", "История", "График", "Загрузки", "Поиск", "Фильтры",
                    "Меню", "Настройки", "Свернуть", "Развернуть", "Закрыть окно")
                val bounds = controls.map { scene.action(it).boundsInRoot }
                val windows = bounds.takeLast(3)
                assertEquals(1, windows.map { it.size }.distinct().size)
                assertEquals(1, windows.map { it.top }.distinct().size)
                if (width >= 740) {
                    assertEquals(scene.action("Настройки").boundsInRoot.size, windows.first().size)
                    assertEquals(before.left, width - windows.last().right, 1f)
                }
                assertControlsInsideViewport(width, height, controls, bounds)
                scene.click(scene.action("Каталог"))
                awaitLabel(titles.first())
                if (width >= 740) scene.assertToolbarSpacing()
                capture("snap")
            }
        }
    }

    private fun assertControlsInsideViewport(width: Int, height: Int, controls: List<String>, bounds: List<Rect>) {
        for ((i, rect) in bounds.withIndex()) {
            assertTrue("$width × $height, ${controls[i]} clipped: $rect", rect.width >= 28 && rect.height >= 28 &&
                rect.left >= 0 && rect.right <= width && rect.top >= 0 && rect.bottom <= height)
            assertTrue("$width × $height, overlapping ${controls[i]}", bounds.take(i).none { it.overlaps(rect) })
        }
    }

    @Test fun scaledWorkAreaKeepsWindowControlsAccessibleBeforeAndAfterStartup() = runBlocking(Dispatchers.Swing) {
        assertEquals(Dimension(1280, 800), initialWindowSize(Dimension(1920, 1040)))
        assertEquals(Dimension(1280, 680), initialWindowSize(Dimension(1366, 728)))
        assertEquals(Dimension(640, 400), initialWindowSize(Dimension(640, 400)))
        val state = DesktopState(
            this, fixtures.offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        val actions = mutableListOf<String>()
        val frame = DesktopFrame(minimize = { actions += "min" }, maximize = { actions += "max" }, close = { actions += "close" })
        withScene(state, 1280, 800, density = 2f, frame = frame) {
            settle()
            scene.click(scene.action("Свернуть"))
            settle()
            state.start()
            state.awaitLoaded()
            awaitLabel(titles.first())
            scene.action("Поиск")
            scene.action("Настройки")
            scene.click(scene.action("Развернуть"))
            settle()
            scene.click(scene.action("Закрыть окно"))
            settle()
            assertEquals(listOf("min", "max", "close"), actions)
        }
    }
}
