package me.yummydroid.app.ui

import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UiLanguagePreference
import me.yummydroid.app.data.CatalogPageRequest
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.awt.Dimension
import java.awt.image.BufferedImage
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import me.yummydroid.app.R
import me.yummydroid.app.rememberSource
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.data.TvPairingOffer
import me.yummydroid.app.data.isValidTvPairingTarget
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalComposeUiApi::class)
class DesktopRenderTest {
    // Compose schedules delayed spatial-index updates on the AWT event thread.
    // Keep scene creation, input, rendering and disposal on that same thread.
    @get:Rule val temporary = TemporaryFolder()
    private val artwork = DesktopAuditArtwork()
    private val collections = DesktopCollectionFixture()
    private var historyGets = 0

    @Test fun missingAndUnavailableArtworkUseTheSameCoverWithoutNetworkAccess() = runBlocking(Dispatchers.Swing) {
        fun cover(url: String): java.awt.image.BufferedImage {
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

    @Test fun smallWindow() = audit(960, 540)
    @Test fun regularWindow() = audit(1280, 780)

    @Test fun historyProgressStaysInsideFocusedPostersAtDifferentScales() = runBlocking(Dispatchers.Swing) {
        val anime = Anime(
            id = 7L, title = "Ветер", description = "", posterUrl = "", animeUrl = "", year = 2025,
            rating = 8.5, views = 300L, status = "", type = "ТВ", genres = emptyList(), blockedIn = emptyList(),
        )
        val history = PlaybackProgress(
            animeId = anime.id, videoId = 1L, episode = "5", groupKey = "Студия",
            positionMs = 0L, durationMs = 1_440_000L, updatedAtMs = 1L,
        )
        for ((widthDp, heightDp, scale) in listOf(
            Triple(144, 216, 1), Triple(192, 288, 2), Triple(102, 153, 1), Triple(224, 336, 2),
        )) {
            val name = "poster-$widthDp"
            val width = widthDp * scale * 2
            val height = heightDp * scale
            lateinit var input: ClientInput
            val focused = mutableStateOf(false)
            val scene = ImageComposeScene(width, height, Density(scale.toFloat()), coroutineContext = coroutineContext) {
                YummyDroidTheme {
                    input = LocalClientInput.current
                    AppAppearanceTheme(AppAppearance.Classic) {
                        // Compare empty and full tracks at exactly the same phase of the animated outline.
                        Row {
                            for (position in listOf(0L, history.durationMs)) {
                                val progress = history.copy(positionMs = position)
                                CompositionLocalProvider(LocalHistoryProgress provides mapOf(anime.id to progress)) {
                                    Box(Modifier.width(widthDp.dp)) {
                                        AdaptiveAnimeCard(
                                            anime, anime.meta, extra = null, focused = focused.value,
                                            expanded = focused.value,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            try {
                val session = RenderSession(scene, width, height)
                val before = ImageIO.read(session.capture("history-focus-$name-off"))
                input.navigationKeyUsed()
                focused.value = true
                repeat(3) { yield(); session.settle() }
                val after = ImageIO.read(session.capture("history-focus-$name-on"))
                assertHistoryProgressPixels(before, after, scale)
            } finally {
                scene.close()
            }
        }
    }

    private fun assertHistoryProgressPixels(before: BufferedImage, after: BufferedImage, scale: Int) {
        val width = before.width / 2
        val height = before.height
        val left = 10 * scale
        val right = width - left
        val bottom = height - 7 * scale
        val top = bottom - 4 * scale
        val radius = 2 * scale
        val middle = width + width / 2
        val accent = before.getRGB(middle, top + radius)
        assertTrue("Missing focus outline at ${width}x$height",
            before.getRGB(middle, height - 2 * scale) != after.getRGB(middle, height - 2 * scale))
        // Only the fill should differ between the two cards below the caption, including at the curved ends.
        for (y in height - 14 * scale until height) for (x in 0 until width) {
            val at = "($x, $y) in ${width}x$height"
            if (x in left until right && y in top until bottom) {
                assertEquals("Track moved at $at", before.getRGB(x, y), after.getRGB(x, y))
                assertEquals("Fill moved at $at", before.getRGB(width + x, y), after.getRGB(width + x, y))
                if (x in left + radius until right - radius) {
                    assertEquals("Missing fill at $at", accent, after.getRGB(width + x, y))
                    assertTrue("Empty track matches fill at $at", after.getRGB(x, y) != accent)
                }
            } else {
                assertEquals("Fill outside track at $at", before.getRGB(x, y), before.getRGB(width + x, y))
                // Skia can round translated antialiased edges differently by 1–2 RGB levels.
                val empty = after.getRGB(x, y)
                val full = after.getRGB(width + x, y)
                for (shift in 0..24 step 8) {
                    val delta = ((empty ushr shift) and 255) - ((full ushr shift) and 255)
                    assertTrue("Fill under outline at $at, channel $shift changed by $delta", delta in -2..2)
                }
            }
        }
        for (x in listOf(left, right - 1)) {
            assertTrue("Missing end at $x", after.getRGB(x, top + radius) != after.getRGB(width + x, top + radius))
            assertTrue("Square end at $x", after.getRGB(width + x, top) != accent)
        }
    }

    private fun RenderSession.goToSettingsSection(label: String, compact: Boolean = false) {
        if (compact) {
            scene.click(scene.action("Разделы"))
            settle()
        }
        fun option() = scene.semanticsOwners.last().rootSemanticsNode.descendants().single {
            label in it.labels() && SemanticsProperties.Selected in it.config &&
                it.isEnabledAction() && !it.boundsInRoot.isEmpty
        }
        scene.click(option())
        settle()
        if (!compact) assertTrue(option().config[SemanticsProperties.Selected])
    }

    @Test fun changingUiLanguageKeepsSettingsOpenAndContentLanguageReloadsTheCatalog() = runBlocking(Dispatchers.Swing) {
        val languages = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val state = DesktopState(
            this, offlineCatalog(catalogLanguage = { languages.add(it) }), DesktopShelf(temporary.newFolder()),
            DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        assertEquals(listOf("ru"), languages.toList())
        withScene(state, 1280, 900) {
            settle()
            scene.click(scene.action("Настройки"))
            awaitLabel("Язык интерфейса", clickable = true)
            scene.click(scene.action("Язык интерфейса"))
            awaitLabel("English", clickable = true)
            scene.click(scene.action("English"))
            awaitLabel("Content language", clickable = true)
            assertEquals(UiLanguagePreference.English, state.preferences.current.uiLanguagePreference)
            assertEquals(listOf("ru"), languages.toList())
            scene.click(scene.action("Content language"))
            awaitLabel("Ukrainian", clickable = true)
            scene.click(scene.action("Ukrainian"))
            state.awaitLoaded()
            settle()
            assertEquals(ContentLanguage.English, state.preferences.uiLanguage)
            assertEquals(ContentLanguage.Ukrainian, state.preferences.current.contentLanguage)
            assertEquals(listOf("ru", "uk"), languages.toList())
            press(Key.Escape)
            awaitLabel("Settings", clickable = true)
        }
    }

    @Test fun settingsSidebarShowsScrollPositionBeforeAndAfterWheelInput() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 1024, 380) {
            settle()
            scene.click(scene.action("Настройки"))
            val before = ImageIO.read(capture("settings-sidebar-start"))
            val list = scene.semanticsOwners.last().rootSemanticsNode.descendants().single { node ->
                SemanticsActions.ScrollBy in node.config && node.descendants().any { row ->
                    "Интерфейс и каталог" in row.labels() && SemanticsProperties.Selected in row.config
                }
            }.boundsInRoot
            val x = list.right.toInt() + 9
            val top = list.top.toInt() + 8
            val bottom = list.bottom.toInt() - 8
            assertTrue(before.getRGB(x, top) != before.getRGB(x, bottom))
            scene.sendPointerEvent(PointerEventType.Scroll, list.center, scrollDelta = Offset(0f, 32f))
            val after = ImageIO.read(capture("settings-sidebar-end"))
            assertEquals(before.getRGB(x, top), after.getRGB(x, bottom))
            assertEquals(before.getRGB(x, bottom), after.getRGB(x, top))
            goToSettingsSection("Приложение")
            scene.assertSectionPage("Настройки")
        }
    }

    @Test fun settingsChangesHomeOrderAndPlayerSpeedAtNormalAndCompactSizes() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        val originalSections = state.preferences.sections
        val completion = "Считать серию просмотренной по времени до конца"
        withScene(state, 1280, 780) {
            settle()
            scene.click(scene.action("Настройки"))
            capture("settings-controls")
            scene.assertSectionPage("Настройки")
            assertTrue(scene.action("Приложение").boundsInRoot.right < scene.action("Масштаб интерфейса").boundsInRoot.left)
            scene.click(scene.action("Главный экран"))
            capture("settings-home")
            scene.click(scene.action("Показывать «Продолжить»"))
            settle()
            scene.click(scene.action("Переместить раздел «Каталог» вниз"))
            settle()
            assertEquals(true, state.preferences.current.showContinue)
            assertEquals(originalSections, state.preferences.sections)
            scene.click(scene.action("Отмена"))
            settle()
            assertEquals(true, state.preferences.current.showContinue)
            assertEquals(originalSections, state.preferences.sections)
            scene.click(scene.action("Главный экран"))
            settle()
            scene.click(scene.action("Показывать «Продолжить»"))
            settle()
            scene.click(scene.action("Переместить раздел «Каталог» вниз"))
            settle()
            scene.click(scene.action("Применить"))
            settle()
            assertEquals(false, state.preferences.current.showContinue)
            assertEquals(originalSections[1], state.preferences.sections.first())
            scene.click(scene.action("Главный экран"))
            settle()
            scene.click(scene.action("Сбросить порядок"))
            settle()
            assertEquals(originalSections[1], state.preferences.sections.first())
            scene.click(scene.action("Применить"))
            settle()
            assertEquals(DesktopPreferences.defaultSections, state.preferences.sections)
            assertEquals(false, state.preferences.current.showContinue)
            goToSettingsSection("Плеер")
            capture("settings-player")
            scene.action("Скорость воспроизведения")
            scene.assertAbsent("Главный экран", "Язык интерфейса", completion)
            goToSettingsSection("Завершение серии")
            scene.action(completion)
            scene.assertAbsent("Скорость воспроизведения", "Ограничение скорости")
            goToSettingsSection("Плеер")
            scene.action("Скорость воспроизведения")
            scene.assertAbsent(completion)
        }
        withScene(state, 560, 540) {
            fun assertOffscreen(label: String) {
                assertTrue("Still visible: $label", scene.semanticsOwners.last().rootSemanticsNode.descendants().none {
                    label in it.labels() && !it.boundsInRoot.isEmpty
                })
            }
            capture("settings-compact")
            scene.action("Язык интерфейса")
            goToSettingsSection("Плеер", compact = true)
            assertOffscreen("Язык интерфейса")
            scene.click(scene.action("Скорость воспроизведения"))
            settle()
            scene.click(scene.action("1,25×"))
            settle()
            assertEquals(1.25, state.preferences.player.client.playerSpeed.value.toDouble(), 0.0)
            goToSettingsSection("Завершение серии", compact = true)
            assertOffscreen("Скорость воспроизведения")
            scene.action(completion)
            scene.visible("Загрузки и хранилище")
            scene.visible("Ограничение скорости")
        }
    }

    @Test fun guestHistorySearchAndFiltersStayWithinTheLocalShelf() = runBlocking(Dispatchers.Swing) {
        val catalog = offlineCatalog()
        val anime = catalog.search("", BrowseFilters(), 0, null).value.associateBy { it.id }
        val island = anime.getValue(8L)
        val finished = anime.getValue(13L)
        val series = anime.getValue(1L)
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(0, DesktopProgress(island, 801, "1", "Студия|Ветер", 510_000, 1_440_000, 3))
        shelf.save(0, DesktopProgress(finished, 1301, "1", "Студия|Ветер", 5_400_000, 5_400_000, 2))
        shelf.save(0, DesktopProgress(series, 102, "2", "Студия|Ветер", 920_000, 1_440_000, 1))
        val state = DesktopState(
            this, catalog, shelf, DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        assertNull(state.profile)
        withScene(state, 960, 540) {
            suspend fun assertHistory(vararg expected: Anime) {
                settle()
                withTimeout(5_000) { while (state.loading || state.historyLoading) { settle(); delay(5) } }
                settle()
                assertNull(state.panel)
                assertEquals(BrowseSection.History, state.section)
                assertEquals(expected.map { it.id }, state.items.map { it.id })
                expected.forEach { scene.action(it.title) }
                for (other in listOf(island, finished, series)) {
                    if (other !in expected) scene.assertAbsent(other.title)
                }
                assertEquals("", state.query)
                assertEquals(BrowseFilters(), state.filters)
            }

            settle()
            scene.click(scene.action("История"))
            assertHistory(island, finished, series)
            scene.click(scene.action("Поиск"))
            settle()
            assertEquals(DesktopPanel.Search, state.panel)
            scene.visible("Поиск в истории")
            press(Key.Escape)
            press(Key.F, ctrl = true)
            assertEquals(DesktopPanel.Search, state.panel)
            typeInFocusedField("Остров")
            scene.assertNoDialogHeader("Поиск в истории")
            capture("history-search")
            scene.assertInsetClearButton()
            scene.click(scene.action("Очистить"))
            settle()
            scene.assertAbsent("Очистить")
            typeInFocusedField("Остров")
            press(Key.Enter)
            assertHistory(island, finished)
            assertEquals("Остров", state.historyQuery)
            scene.click(scene.action("Изменить запрос"))
            settle()
            assertEquals(DesktopPanel.Search, state.panel)
            assertTrue(scene.focusedNodes().any { SemanticsActions.SetText in it.config })
            press(Key.Escape)
            assertHistory(island, finished)
            scene.focused("Изменить запрос")
            press(Key.DirectionUp)
            press(Key.DirectionDown)
            scene.focused("Изменить запрос")
            press(Key.DirectionDown)
            scene.focused(island.title)
            capture("history-active-query")

            scene.click(scene.action("Фильтры"))
            settle()
            assertEquals(DesktopPanel.Filters, state.panel)
            scene.assertNoDialogHeader("Фильтры истории")
            scene.click(scene.action("Недосмотренные"))
            capture("history-filters")
            scene.click(scene.action("Применить"))
            assertHistory(island)
            assertTrue(state.historyFilters.unfinishedOnly)
            assertEquals("Остров", state.historyQuery)

            scene.click(scene.action("Сбросить поиск"))
            assertHistory(island, series)
            assertTrue(state.historyFilters.unfinishedOnly)
            assertEquals("", state.historyQuery)
            scene.assertAbsent("Изменить запрос", "Сбросить поиск")
            scene.click(scene.action(series.title))
            state.awaitLoaded()
            awaitLabel("Серии")
            assertEquals(series.id, state.selected)
            press(Key.Escape)
            assertHistory(island, series)
            scene.focused(series.title)
            scene.click(scene.action("Фильтры"))
            settle()
            scene.click(scene.action("Сбросить"))
            assertHistory(island, finished, series)
            assertEquals(BrowseFilters(), state.historyFilters)
            assertEquals(0, historyGets)
        }
    }

    @Test fun signedInHistoryRefreshUsesGetAndAccountSettingsPersistControls() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("История"))
            withTimeout(5_000) { while (state.historyLoading) { settle(); delay(5) } }
            val beforeManualRefresh = historyGets
            capture("history-manual-controls")
            scene.click(scene.action("Обновить историю"))
            withTimeout(5_000) {
                while (historyGets == beforeManualRefresh || state.historyLoading) { settle(); delay(5) }
            }
            assertTrue(historyGets > beforeManualRefresh)

            scene.click(scene.action("Настройки"))
            settle()
            goToSettingsSection("Загрузки и хранилище")
            scene.visible("Ограничение скорости")
            scene.action("Автоматически экспортировать новые загрузки в MP4")
            scene.assertAbsent("Сохранять открытые обсуждения")
            goToSettingsSection("Сохранённые обсуждения")
            scene.action("Сохранять открытые обсуждения")
            scene.assertAbsent("Ограничение скорости", "История на сайте")
            goToSettingsSection("История")
            scene.assertAbsent("Сохранять открытые обсуждения")
            scene.click(scene.action("История на сайте"))
            capture("history-settings")
            scene.action("Загружать историю с сайта")
            scene.action("Отправлять прогресс на сайт")
            scene.click(scene.action("Загружать историю с сайта"))
            withTimeout(5_000) { while (state.siteHistory) { settle(); delay(5) } }
            assertEquals(false, state.siteHistory)
            assertEquals(false, state.sync)
            awaitLabel("Готово", clickable = true)
            press(Key.Escape)
            scene.action("История на сайте")
            press(Key.Escape)
            scene.visible("На устройстве нет истории")
            scene.assertAbsent("Настройки истории")
            scene.action("Открыть каталог")
        }
    }

    private fun RenderSession.scrollToTitleSection(label: String) {
        val viewport = scene.semanticsOwners.first().rootSemanticsNode.descendants().first {
            SemanticsProperties.VerticalScrollAxisRange in it.config
        }
        val top = viewport.descendants().first { label in it.labels() }.positionInRoot.y
        checkNotNull(viewport.config[SemanticsActions.ScrollBy].action)(0f, top - viewport.positionInRoot.y)
        settle()
    }

    @Test fun similarTitleBackRestoresParentRowAndFocusWithoutJumpingToPlay() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 1280, 780) {
            val child = "Далёкий маяк"
            withTimeout(5_000) {
                do {
                    settle()
                    delay(5)
                } while (scene.semanticsOwners.first().rootSemanticsNode.descendants().none { child in it.labels() })
            }
            scrollToTitleSection("Похожие")
            val original = state.detailsScroll.value
            assertTrue(original > 0)
            scene.click(scene.action(child))
            settle()
            state.awaitLoaded()
            settle()
            assertEquals(2L, state.selected)
            assertEquals(0, state.detailsScroll.value)
            press(Key.Escape)
            settle()
            assertEquals(3L, state.selected)
            scene.visible("Похожие")
            scene.focused(child)
            assertEquals(original, state.detailsScroll.value)
        }
    }

    @Test fun titleIncludesSimilarTitlesAndInlineCommentsAfterTheScreenshots() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 1280, 780) {
            val comment = "Особенно понравился эпизод у пристани."
            withTimeout(5_000) {
                do {
                    settle()
                    delay(5)
                } while (scene.semanticsOwners.first().rootSemanticsNode.descendants().none { comment in it.labels() })
            }
            scrollToTitleSection("Похожие")
            capture("title-related-and-discussion")
            scene.visible("Похожие")
            scrollToTitleSection("Комментарии")
            scene.assertAbsent("Все комментарии")
            scene.action(comment)
            capture("title-inline-comments")
            scene.click(scene.action(comment))
            awaitLabel("Показать спойлер", clickable = true)
            assertNull(state.panel)
            press(Key.Escape)
            awaitDismissal("Показать спойлер")
            scene.action(comment)
            assertEquals(3L, state.selected)
            fun offset() = scene.semanticsOwners.first().rootSemanticsNode.descendants().first {
                SemanticsProperties.VerticalScrollAxisRange in it.config
            }.config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertTrue(offset() > 0f)
            press(Key.Escape)
            settle()
            assertEquals(0f, offset(), 0.1f)
            assertEquals(3L, state.selected)
            scrollToTitleSection("Комментарии")
            scene.rightClick(scene.action(comment))
            settle()
            assertEquals(0f, offset(), 0.1f)
            assertEquals(3L, state.selected)
            scene.rightClick(scene.action("Серии"))
            settle()
            assertNull(state.selected)
        }
    }

    @Test fun titleShareIsAvailableFromTheActionStripWithAndWithoutASession() = runBlocking(Dispatchers.Swing) {
        for (signedIn in listOf(false, true)) {
            val state = startOffline(signedIn = signedIn)
            state.open(3)
            state.awaitLoaded()
            withScene(state, if (signedIn) 960 else 360, if (signedIn) 540 else 260) {
                settle()
                if (!signedIn) {
                    // In the smallest supported window the secondary actions can be below the fold.
                    assertEquals(0, state.detailsScroll.value)
                    val caption = scene.visible("Тихий город").boundsInRoot
                    val minimize = scene.action("Свернуть").boundsInRoot
                    assertTrue(caption.top < minimize.bottom && caption.right <= minimize.left)
                    for (label in listOf("Смотреть", "Серии")) {
                        val button = scene.action(label)
                        assertTrue("$label clipped at launch", button.boundsInRoot.height >= button.size.height - 1f)
                        assertTrue(button.boundsInRoot.bottom <= 260f)
                    }
                    capture("compact-title")
                    scrollToTitleSection("Смотреть")
                }
                val share = scene.action("Поделиться")
                scene.click(share)
                settle()
                val copy = scene.action("Скопировать ссылку")
                val url = scene.visible("https://ru.yummyani.me/catalog/item/3").boundsInWindow
                val qr = scene.visible("QR-код со ссылкой на аниме").boundsInWindow
                val button = copy.boundsInWindow
                assertTrue(button.left >= qr.right + 8f && button.top >= url.bottom)
                assertEquals(qr.width, qr.height, 1f)
                assertEquals(copy.size.height.toFloat(), button.height, 1f)
                capture("share-title")
                press(Key.Escape)
                scene.focused("Поделиться")
            }
        }
    }

    @Test fun titleCaptionTogglesByMouseWithoutKeyboardFocus() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.open(denseTitleId)
        state.awaitLoaded()
        val frame = DesktopFrame(
            titleDrag = Modifier.windowCaptionInput(null),
            dragArea = { Box(it.windowCaptionInput(null) {}) },
        )
        withScene(state, 1710, 1505, density = 2.5f, frame = frame) {
            settle()
            fun clickHeading(label: String, onArrow: Boolean) {
                val area = scene.action(label).boundsInWindow
                val point = Offset(if (onArrow) area.right - 50f else area.left + 90f, area.center.y)
                scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
                scene.sendPointerEvent(PointerEventType.Release, point, button = PointerButton.Primary)
                settle()
            }
            clickHeading("Все названия", onArrow = false)
            clickHeading("Свернуть названия", onArrow = true)
            scene.action("Все названия")
            clickHeading("Все названия", onArrow = true)
            state.detailsScroll.scrollTo(25)
            settle()
            clickHeading("Свернуть названия", onArrow = false)
            scene.action("Все названия")
            assertEquals(0, state.detailsScroll.value)
        }
    }

    @Test fun rightPosterTracksTheActionStripAndAcceptsKeyboardNavigation() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.open(denseTitleId)
        state.awaitLoaded()
        val title = checkNotNull(state.details).info.title
        withScene(state, 960, 540) {
            settle()
            fun poster() = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }.single {
                title in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() && it.isEnabledAction()
            }
            fun verify(label: String): Int {
                val art = poster()
                val heading = scene.action(label)
                val strip = scene.action("Поделиться")
                scene.assertAbsent("Назад")
                assertTrue(heading.boundsInRoot.left in 0f..ToolbarTarget.value)
                assertTrue(heading.boundsInRoot.right < scene.action("Свернуть").boundsInRoot.left)
                val firstLine = heading.labels().first { it != label }
                assertTrue("Header text lost during line wrapping", title.startsWith(firstLine))
                val rest = title.removePrefix(firstLine).trimStart()
                assertTrue(rest.isNotEmpty())
                val lines = scene.semanticsOwners.first().unmergedRootSemanticsNode.descendants()
                val first = lines.first { firstLine in it.labels() }
                val continuation = lines.first { rest in it.labels() }
                assertEquals(10f, first.boundsInRoot.left - heading.boundsInRoot.left, .5f)
                assertEquals(continuation.boundsInRoot.left, first.boundsInRoot.left, .5f)
                assertTrue(heading.boundsInRoot.right - first.boundsInRoot.right >= 10f)
                assertTrue(continuation.boundsInRoot.top >= scene.action("Свернуть").boundsInRoot.bottom)
                assertEquals(16f, continuation.boundsInRoot.left, 0.5f)
                assertEquals(944f, continuation.boundsInRoot.right, 0.5f)
                assertEquals(944f, art.positionInRoot.x + art.size.width, 0.5f)
                assertTrue(heading.positionInRoot.y < scene.action("Закрыть окно").boundsInRoot.bottom)
                assertTrue(heading.positionInRoot.y + heading.size.height <= art.positionInRoot.y)
                assertEquals(art.size.width * 1.5f, art.size.height.toFloat(), 1f)
                val bottom = strip.positionInRoot.y + strip.size.height
                assertEquals(minOf(bottom, art.positionInRoot.y + 429f), art.positionInRoot.y + art.size.height, 0.5f)
                return (art.positionInRoot.y - heading.positionInRoot.y).toInt()
            }
            val shortHeight = verify("Все названия")
            scene.focused("Смотреть")
            press(Key.DirectionRight)
            scene.focused("Серии")
            press(Key.DirectionRight)
            scene.focused(title)
            press(Key.DirectionLeft)
            scene.focused("Смотреть")
            scene.click(scene.action("Все названия"))
            capture("dense-title-names")
            assertTrue(verify("Свернуть названия") > shortHeight)
            scene.click(scene.action("Свернуть названия"))
            settle()
            assertEquals(shortHeight, verify("Все названия"))
        }
    }

    @Test fun revisitingTitleKeepsItsExpandedHeadingWithoutAnIntermediateLoad() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        state.open(denseTitleId)
        state.awaitLoaded()
        val initial = checkNotNull(state.details)
        withScene(state, 960, 540) {
            settle()
            scene.focused("Смотреть")
            scene.click(scene.action("Все названия"))
            settle()
            scene.action("Свернуть названия")
            state.open(3)
            state.awaitLoaded()
            settle()
            state.open(denseTitleId)
            assertTrue(state.details === initial)
            settle()
            scene.action("Свернуть названия")
            state.back()
            settle()
            assertEquals(3L, state.selected)
            state.back()
            settle()
            scene.action("Свернуть названия")
        }
    }

    @Test fun denseTitleExpandsAndKeepsEveryEpisodeReachableInASmallWindow() = runBlocking(Dispatchers.Swing) {
        val state = DesktopState(
            this, offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        state.open(denseTitleId)
        state.awaitLoaded()
        val info = checkNotNull(state.details).info
        withScene(state, 960, 540) {
            fun viewport() = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
                .single { SemanticsProperties.VerticalScrollAxisRange in it.config }
            fun scrollTo(label: String) {
                val viewport = viewport()
                val target = viewport.descendants().first { label in it.labels() }
                val scrollBy = checkNotNull(viewport.config[SemanticsActions.ScrollBy].action)
                // Scroll the paragraph into the reading area, below the fixed window controls.
                val top = scene.action("Закрыть окно").boundsInRoot.bottom + 12f
                assertTrue(scrollBy(0f, target.positionInRoot.y - top))
                settle()
            }

            capture("dense-title")
            scene.focused("Смотреть")
            val heading = scene.action("Все названия")
            val collapsedTop = scene.action("Смотреть").positionInRoot.y
            assertTrue(heading.boundsInWindow.bottom <= scene.action("Смотреть").boundsInWindow.top)
            scene.click(heading)
            settle()
            val expanded = scene.action("Свернуть названия")
            assertTrue(scene.action("Смотреть").positionInRoot.y > collapsedTop)
            scene.assertAbsent("Назад")
            assertEquals(heading.boundsInRoot.left, expanded.boundsInRoot.left, 1f)
            assertTrue(expanded.boundsInRoot.right < scene.action("Свернуть").boundsInRoot.left)
            assertTrue("Last alternate title missing", viewport().descendants().any { node ->
                node.labels().any { info.otherTitles.last() in it }
            })

            scrollTo("Об аниме")
            val firstGenre = scene.visible(info.genres.first()).boundsInWindow
            val studio = scene.visible(info.studios.single().title).boundsInWindow
            val director = scene.visible(info.creators.single().title).boundsInWindow
            assertTrue("Credits must precede genres", maxOf(studio.bottom, director.bottom) <= firstGenre.top)
            scene.click(scene.action("+2"))
            settle()
            assertTrue("Genres must wrap", scene.visible(info.genres.last()).boundsInWindow.top >= firstGenre.bottom)
            // A title link opens the filtered catalog directly. Both Back inputs restore
            // the same expanded title and the untouched query of its original catalog.
            state.query = " маяк "
            val original = state.filters
            suspend fun openLastGenre() {
                scene.click(scene.action(info.genres.last()))
                settle()
                state.awaitLoaded()
                settle()
                assertNull(state.panel)
                assertNull(state.selected)
                assertEquals(setOf(info.genreTags.last().value), state.filters.genres)
                assertEquals("", state.query)
            }
            openLastGenre()
            press(Key.Escape)
            assertEquals(info.id, state.selected)
            assertEquals(original, state.filters)
            assertEquals(" маяк ", state.query)
            scrollTo("Об аниме")
            openLastGenre()
            scene.rightClick(scene.action("Каталог"))
            settle()
            assertNull(state.panel)
            assertEquals(info.id, state.selected)
            assertEquals(original, state.filters)
            assertEquals(" маяк ", state.query)
            scrollTo(info.description)
            val more = scene.action(info.description, "Читать полностью")
            val synopsisHeight = more.size.height
            // Click the paragraph itself, above the disclosure label.
            val point = more.boundsInWindow.topLeft + Offset(16f, 10f)
            scene.sendPointerEvent(PointerEventType.Press, point)
            scene.sendPointerEvent(PointerEventType.Release, point)
            capture("dense-title-expanded")
            scene.click(scene.visible(info.description))
            settle()
            val synopsis = scene.visible(info.description)
            assertTrue(synopsis.size.height > maxOf(540, synopsisHeight))
            assertTrue(checkNotNull(synopsis.config[SemanticsActions.RequestFocus].action)())
            settle()
            fun readingTop() = scene.focusedNodes().single { info.description in it.labels() }.positionInRoot.y
            val top = readingTop()
            press(Key.DirectionDown)
            val nextPage = readingTop()
            assertTrue("Reading skipped from $top to $nextPage", nextPage < top && top - nextPage < 540)
            press(Key.DirectionUp)
            assertTrue(readingTop() > nextPage)
            // Scope the collapse action to the content. The window has a minimize button with the same label.
            scrollTo("Свернуть")
            scene.click(viewport().descendants().single { it.isEnabledAction() && "Свернуть" in it.labels() })
            settle()
            scrollTo(info.description)
            assertEquals(synopsisHeight, scene.action(info.description, "Читать полностью").size.height)

            scrollTo("Серии")
            scene.assertAbsent("Серия 1")
            scene.click(scene.action("Серии"))
            settle()
            for (episode in 1..12) {
                val card = scene.action("Серия $episode")
                assertEquals("Clipped episode $episode", card.size.height.toFloat(), card.boundsInWindow.height, 1f)
            }
            press(Key.Escape)
            scene.focused("Серии")
            scene.assertAbsent("Серия 1")
            scrollTo("Об аниме")
            openLastGenre()
        }
    }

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
            this, offlineCatalog(), DesktopShelf(temporary.newFolder()), player, DesktopDownloads(this, temporary.newFolder()),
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
            state.open(longTitleId)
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
        state.open(longTitleId)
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
            assertEquals(longTitleId, state.selected)
        }
    }

    @Test fun shortEpisodeDialogShowsTheResumeRowFromItsFirstFrame() = runBlocking(Dispatchers.Swing) {
        val videos = offlineCatalog().details(longTitleId, null).videos
        val sources = DesktopEpisodeSources(longTitleId, videos)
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

    @Test fun accountChatProfileAndBackKeepTheReplyAndCloseOneDialogAtATime() = runBlocking(Dispatchers.Swing) {
        val state = DesktopState(
            this, offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.login(UserProfile(42, "Юки", "", "Собираю коллекцию любимых сериалов", unreadMessages = 3,
            unreadNotifications = 5), "offline-session", remember = false)
        state.awaitLoaded()
        withScene(state, 1280, 780) {
            settle()
            scene.click(scene.action("Профиль"))
            capture("profile")
            scene.assertNoDialogHeader("Профиль")
            val columns = listOf(
                "Библиотека" to "Сообщения",
                "Подписки" to "Друзья",
                "Уведомления" to "Профиль на сайте",
                "Редактировать профиль" to "Изменить пароль",
                "Аккаунты" to "Выйти",
            )
            for ((first, second) in columns) {
                val left = scene.action(first).boundsInWindow
                val right = scene.action(second).boundsInWindow
                assertEquals(first, left.center.y, right.center.y, 1f)
                assertTrue(first, left.right < right.left && minOf(left.height, right.height) >= 48f)
            }
            scene.assertAbsent("Коллекции", "Новости", "Поиск пользователей", "История на сайте", "Сообщество", "Видеоблогеры")
            scene.assertAbsent("Новые серии")
            scene.assertAbsent("Мои коллекции")
            scene.action("Моя страница")
            scene.action("Уведомления")
            scene.focused("Библиотека")
            press(Key.DirectionRight)
            scene.focused("Сообщения")
            press(Key.Enter)
            awaitLabel("Мика")
            capture("inbox")
            scene.assertNoDialogHeader("Сообщения")
            scene.click(scene.visible("Мика"))
            awaitLabel("Ответить")
            scene.click(scene.action("Ответить"))
            settle()
            scene.action("Отменить ответ")
            capture("chat")
            scene.click(scene.action("Мика"))
            awaitLabel("Написать")
            awaitLabel("Вы друзья")
            capture("person")
            scene.click(scene.action("Написать"))
            settle()
            scene.action("Отменить ответ")
            scene.click(scene.action("Мика"))
            awaitLabel("Написать")
            scene.rightClick(scene.action("Написать"))
            settle()
            scene.action("Отменить ответ")
            press(Key.Escape)
            scene.action("Ответить")
            press(Key.Escape)
            scene.action("Новый диалог")
            press(Key.Escape)
            assertEquals(DesktopPanel.Profile, state.panel)
            scene.focused("Сообщения")
            scene.action("Уведомления")
            press(Key.Escape)
            assertNull(state.panel)
        }
    }

    @Test fun notificationsOpenFromProfileAndEscapePreservesTheUnderlyingAccountMenu() = runBlocking(Dispatchers.Swing) {
        val state = DesktopState(
            this, offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.login(UserProfile(42, "Юки", "", unreadNotifications = 2), "offline-session", remember = false)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            scene.click(scene.action("Уведомления"))
            awaitLabel(russianText(R.string.ui_no_notifications))
            capture("notifications")
            scene.assertNoDialogHeader("Уведомления")
            scene.click(scene.action(russianText(R.string.notification_filter_title)))
            settle()
            scene.assertNoDialogHeader(russianText(R.string.notification_filter_title))
            scene.focused("Новые серии")
            scene.action("Другое")
            press(Key.Escape)
            scene.action(russianText(R.string.notification_filter_title))
            press(Key.Escape)
            scene.focused("Уведомления")
            scene.action("Сообщения")
            press(Key.Escape)
            assertNull(state.panel)
            assertEquals(0, state.profile?.unreadNotifications)
        }
    }

    @Test fun profileListsKeepActionsBesideContentAndSwitchFriendGroups() = runBlocking(Dispatchers.Swing) {
        populatedInbox = true
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            scene.click(scene.action("Уведомления"))
            awaitLabel("Вышла новая серия")
            scene.action(russianText(R.string.ui_mark_read))
            scene.action("Прочитать все")
            capture("notification-list")
            scene.click(scene.action("Сад воспоминаний"))
            settle()
            scene.assertAbsent("Назад", "Прочитать все")
            scene.rightClick(scene.visible("Доступна третья серия"))
            awaitLabel("Прочитать все", clickable = true)
            press(Key.Escape)
            scene.click(scene.action("Друзья"))
            awaitLabel("Мика")
            capture("friend-list")
            scene.click(scene.action("Выбрать список"))
            awaitLabel("Входящие заявки", clickable = true)
            capture("friend-filters")
            scene.click(scene.action("Входящие заявки"))
            awaitLabel("Алиса")
            scene.action("Выбрать список")
        }
    }

    @Test fun myCollectionKeepsTheDraftUntilSavedAndReturnsOneLevelAtATime() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openMyCollections()
            capture("my-collections")
            scene.action("Создать коллекцию")
            scene.click(scene.action(collections.title, russianText(R.string.collection_private), "1 аниме • Юки"))
            awaitLabel("Изменить коллекцию")
            // The collection grid claims focus on its next frame.
            withTimeout(5_000) {
                while (scene.focusedNodes().none { SemanticsActions.OnClick !in it.config }) {
                    yield()
                    settle()
                }
            }
            press(Key.Enter)
            settle()
            scene.action("Нравится")
            scene.action("Не нравится")
            scene.assertAbsent("Нравится · 0", "Не нравится · 0")
            capture("collection-details")
            scene.assertMainPage("Коллекция")
            scene.visible(collections.title)
            scene.click(scene.action("Удалить коллекцию"))
            settle()
            scene.focused("Отмена")
            assertTrue(scene.semanticsOwners.last().rootSemanticsNode.descendants().any { node ->
                !node.boundsInRoot.isEmpty && node.labels().any { collections.title in it && "Восстановить её не получится." in it }
            })
            scene.rightClick(scene.action("Удалить"))
            settle()
            scene.assertAbsent("Удалить")
            scene.click(scene.action("Изменить коллекцию"))
            awaitLabel("Название")
            scene.assertNoDialogHeader("Изменить коллекцию")
            scrollDownFrom("Название")
            capture("collection-edit")
            scene.click(scene.action("Убрать «${titles.first()}» из коллекции"))
            settle()
            scene.visible("Аниме · 0")
            scene.action("Сохранить")
            press(Key.Escape)
            scene.visible("Несохранённые изменения будут потеряны.")
            scene.action("Отменить изменения")
            scene.click(scene.action("Продолжить"))
            settle()
            assertTrue(collections.patches.isEmpty())
            scene.click(scene.action("Сохранить"))
            awaitDismissal("Сохранить")
            awaitLabel("В этой коллекции пока нет аниме")
            assertEquals(Json.parseToJsonElement("""{"anime_ids":[]}"""), collections.patches.single())
            scene.rightClick(scene.action("Изменить коллекцию"))
            awaitDismissal("Изменить коллекцию")
            awaitLabel("0 аниме • Юки")
            scene.assertAbsent("В этой коллекции пока нет аниме")
            scene.click(scene.action(collections.title))
            awaitLabel("В этой коллекции пока нет аниме")
            press(Key.Escape)
            scene.assertAbsent("Изменить коллекцию")
            scene.action("Создать коллекцию")
            press(Key.Escape)
            scene.assertAbsent(collections.title)
            assertEquals(DesktopPanel.Shortcuts, state.panel)
            press(Key.Escape)
            assertNull(state.panel)
        }
    }

    @Test fun titleFromMyCollectionReturnsToTheOpenCollectionThenSiteMenu() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openMyCollections()
            scene.click(scene.action(collections.title))
            awaitLabel("Изменить коллекцию")
            scene.click(scene.collectionTitle(titles.first()))
            state.awaitLoaded()
            awaitLabel("Серии", clickable = true)
            assertEquals(1L, state.selected)
            scene.assertAbsent("Удалить коллекцию", "Серия 1")
            scene.rightClick(scene.action("Серии"))
            awaitLabel("Изменить коллекцию")
            assertNull(state.selected)
            assertEquals(true, scene.collectionTitle(titles.first()).config.getOrNull(SemanticsProperties.Focused))
            press(Key.Escape)
            scene.action(collections.title)
            scene.assertAbsent("Удалить коллекцию")
            press(Key.Escape)
            scene.action("Коллекции")
            press(Key.Escape)
            assertNull(state.panel)
        }
    }

    @Test fun newPrivateCollectionKeepsTheSelectedTitlesInTheEditedOrder() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        val title = "Ветер и облака"
        withScene(state, 960, 540) {
            openMyCollections()
            scene.click(scene.action("Создать коллекцию"))
            awaitLabel("Название")
            scene.assertNoDialogHeader("Создать коллекцию")
            typeInFocusedField(title)
            scrollDownFrom("Название")
            scene.click(scene.action("Английский"))
            settle()
            scene.click(scene.action("Добавить аниме"))
            awaitLabel("Введите минимум 2 символа")
            typeInFocusedField("над")
            press(Key.Enter)
            awaitLabel("Добавить")
            scene.click(scene.action(titles[0], "Добавить"))
            awaitLabel("В коллекции · 1")
            scene.visible(titles[0], "В коллекции")
            capture("collection-search")
            scene.assertInsetClearButton()
            val first = scene.action(titles[0], "В коллекции").boundsInWindow
            val second = scene.action(titles[3], "Добавить").boundsInWindow
            val done = scene.action("Готово").boundsInWindow
            assertEquals(first.top, second.top, 1f)
            assertEquals(second.right, done.right, 2f)
            assertTrue("Extra space below results: $second, $done", done.top - second.bottom in 4f..20f)
            scene.click(scene.action(titles[3], "Добавить"))
            awaitLabel("В коллекции · 2")
            scene.click(scene.action("Готово"))
            settle()
            scrollDownFrom("Добавить аниме")
            scene.click(scene.action("Переместить «${titles[3]}» вверх"))
            settle()
            scene.click(scene.action("Сохранить"))
            awaitDismissal("Сохранить")
            awaitLabel("Изменить коллекцию")
            assertEquals(
                Json.parseToJsonElement("""{"title":"$title","description":"","public":false,"language":"en","anime_ids":[4,1]}"""),
                collections.creations.single(),
            )
            press(Key.Escape)
            awaitLabel(title)
            scene.assertAbsent("Изменить коллекцию")
            scene.action(title, russianText(R.string.collection_private), "2 аниме • Юки")
        }
    }

    @Test fun signedInTitleAddsToAnExistingCollectionOnlyOnce() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("В коллекцию"))
            awaitLabel(collections.title)
            scene.click(scene.action(collections.title))
            awaitLabel("Добавить")
            scene.click(scene.action("Добавить"))
            awaitLabel("Добавлено в коллекцию")
            scene.click(scene.action("Готово"))
            awaitLabel("2 аниме")
            scene.click(scene.action(collections.title))
            awaitLabel("Уже в коллекции")
            scene.click(scene.action("Готово"))
            awaitLabel(collections.title)
            press(Key.Escape)
            scene.assertAbsent(collections.title)
            scene.focused("В коллекцию")
            press(Key.Escape)
            scene.assertAbsent("В коллекцию")
            assertEquals(3L, state.selected)
            scene.action("Статус просмотра")
            assertEquals(Json.parseToJsonElement("""{"anime_ids":[1,3]}"""), collections.patches.single())
        }
    }

    @Test fun guestSeesOnlyPublicCollectionsWithoutOwnerOrVotingActions() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            val catalogCard = scene.action(titles.first()).size
            openSiteAction("Коллекции")
            awaitLabel(collections.publicTitle)
            scene.assertMainPage("Коллекции")
            val filter = scene.action("Поиск в загруженных коллекциях")
            assertEquals(scene.action("Меню").boundsInRoot.center.y, filter.boundsInRoot.center.y, 1f)
            scene.assertAbsent(titles.first(), "Обновить каталог", "Загружено · 1")
            scene.assertAbsent(collections.title, "Мои коллекции", "Только мои", "Создать коллекцию", "Люди", "Новости", "Рецензии")
            val card = scene.action(collections.publicTitle, "Мика")
            assertEquals(catalogCard, card.size)
            assertTrue(card.labels().none { it.endsWith(" аниме") })
            scene.click(card)
            awaitLabel("${russianText(R.string.collection_visible)}   ·   1 аниме")
            scene.assertAbsent("Скопировать ссылку для YummyDroid", "Поделиться коллекцией")
            scene.assertMainPage("Коллекция")
            scene.assertAbsent("Поиск в загруженных коллекциях", "Нравится · 0", "Не нравится · 0")
            scene.assertAbsent("Изменить коллекцию", "Удалить коллекцию", "Нравится", "Не нравится")
            scene.click(scene.collectionTitle(titles[1]))
            state.awaitLoaded()
            awaitLabel("Серии", clickable = true)
            assertEquals(2L, state.selected)
            press(Key.Escape)
            awaitLabel("${russianText(R.string.collection_visible)}   ·   1 аниме")
            scene.assertAbsent("Скопировать ссылку для YummyDroid", "Поделиться коллекцией")
            assertEquals(true, scene.collectionTitle(titles[1]).config.getOrNull(SemanticsProperties.Focused))
            press(Key.Escape)
            scene.assertAbsent("Скопировать ссылку для YummyDroid")
            awaitLabel(collections.publicTitle)
            scene.action(collections.publicTitle, "1 аниме • Мика")
            scene.focused(collections.publicTitle)
            scene.click(scene.action("Каталог"))
            settle()
            scene.action(titles.first())
            assertNull(state.accountNavigation)
        }
    }

    @Test fun subscriptionArrowsReachTheOnlyPosterAndItsSeparateAction() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true, library = true)
        withScene(state, 760, 540) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            scene.click(scene.action("Подписки"))
            awaitLabel("Только подписка", clickable = true)
            settle()
            capture("subscription-entry")
            press(Key.DirectionDown)
            scene.focused("Только подписка")
            press(Key.DirectionDown)
            scene.focused("Отписаться")
            assertTrue(scene.action("Отписаться").boundsInWindow.top >=
                scene.action("Только подписка").boundsInWindow.bottom)
            press(Key.Enter)
            awaitLabel("Отмена", clickable = true)
            press(Key.Escape)
            scene.focused("Отписаться")
            press(Key.DirectionUp)
            scene.focused("Только подписка")
            press(Key.DirectionUp)
            scene.focused("Все")
            press(Key.DirectionRight)
            scene.focused("Озвучка")
            press(Key.DirectionDown)
            scene.focused("Только подписка")
            press(Key.Enter)
            state.awaitLoaded()
            awaitLabel("Серии", clickable = true)
            press(Key.Escape)
            awaitLabel("Только подписка", clickable = true)
            scene.focused("Только подписка")
        }
    }

    @Test fun subscriptionsUseTheWindowGridAndRestoreTheCardAfterOpeningATitle() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 720) {
            settle()
            val catalogCard = scene.action(titles.first()).boundsInRoot
            scene.click(scene.action("Профиль"))
            settle()
            scene.click(scene.action("Подписки"))
            awaitLabel("Только подписка", clickable = true)
            scene.assertMainPage("Подписки")
            scene.assertAbsent(titles.first(), "Библиотека")
            capture("subscriptions")
            scene.assertAbsent("Название, озвучка или плеер")
            scene.click(scene.action("Поиск по подпискам"))
            settle()
            press(Key.DirectionDown)
            scene.focused("Только подписка")
            press(Key.DirectionUp)
            assertTrue(scene.focusedNodes().any { SemanticsActions.SetText in it.config })
            typeInFocusedField("Другой тайтл")
            scene.visible("Подходящих подписок нет")
            press(Key.Escape)
            scene.assertAbsent("Название, озвучка или плеер")
            assertEquals(catalogCard.width, scene.action("Только подписка").boundsInRoot.width, 1f)
            scene.click(scene.action("Озвучка"))
            settle()
            scene.click(scene.action("Только подписка"))
            state.awaitLoaded()
            awaitLabel("Серии", clickable = true)
            press(Key.Escape)
            awaitLabel("Только подписка", clickable = true)
            scene.focused("Только подписка")
            assertEquals(true, scene.action("Озвучка").config.getOrNull(SemanticsProperties.Selected))
            scene.click(scene.action("Настройки"))
            settle()
            press(Key.Escape)
            scene.assertMainPage("Подписки")
            scene.rightClick(scene.action("Только подписка"))
            settle()
            assertEquals(DesktopPanel.Profile, state.panel)
            scene.focused("Подписки")
            scene.action("Библиотека")
        }
    }

    @Test fun compactCollectionTabsSwitchByArrowAndKeepLocalSearchSeparate() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 840, 480) {
            openSiteAction("Коллекции")
            awaitLabel(collections.publicTitle)
            scene.focused("Все")
            press(Key.DirectionDown)
            scene.focused(collections.publicTitle)
            press(Key.DirectionUp)
            scene.focused("Все")
            press(Key.DirectionRight)
            awaitLabel(collections.title)
            scene.focused("Мои коллекции")
            press(Key.DirectionDown)
            scene.focused(collections.title)
            press(Key.DirectionUp)
            scene.focused("Мои коллекции")
            press(Key.DirectionRight)
            scene.focused("Поиск в загруженных коллекциях")
            press(Key.Enter)
            press(Key.DirectionDown)
            scene.focused(collections.title)
            press(Key.DirectionUp)
            assertTrue(scene.focusedNodes().any { SemanticsActions.SetText in it.config })
            typeInFocusedField("запрос без совпадений")
            scene.visible("Среди загруженных ничего не найдено")
            scene.click(scene.action("Все"))
            awaitLabel(collections.publicTitle)
            scene.assertAbsent("Поиск по загруженным")
            press(Key.DirectionRight)
            awaitLabel("Среди загруженных ничего не найдено")
            press(Key.Escape)
            scene.action(collections.title)
            scene.assertAbsent("Поиск по загруженным")
            scene.assertMainPage("Коллекции")
            press(Key.DirectionDown)
            scene.focused(collections.title)
            press(Key.DirectionLeft)
            awaitLabel(collections.publicTitle)
            assertTrue(scene.action("Все").config[SemanticsProperties.Selected])
            scene.focused(collections.publicTitle)
            scene.assertAbsent("Поиск по загруженным")
            press(Key.DirectionRight)
            awaitDismissal(collections.publicTitle)
            assertTrue(scene.action("Мои коллекции").config[SemanticsProperties.Selected])
            scene.focused(collections.title)
            scene.assertAbsent("Поиск по загруженным", "Среди загруженных ничего не найдено")
            press(Key.DirectionUp)
            scene.focused("Мои коллекции")
        }
    }

    @Test fun guestAccountsRestoreTheProfileAndThePreviousPrimarySection() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.select(BrowseSection.History)
        withScene(state, 960, 720) {
            openAccounts(guest = true)
            scene.visible("Гость")
            press(Key.Escape)
            assertEquals(BrowseSection.History, state.section)
            scene.focused("Аккаунты на устройстве")
            scene.action("Войти с телефона")
            scene.assertAbsent("Библиотека", "Подписки", "Уведомления", "Сообщения", "Друзья")
            press(Key.Escape)
            scene.action("Обновить историю")
            assertNull(state.accountNavigation)
        }
    }

    private suspend fun RenderSession.openMyCollections() {
        openSiteAction("Коллекции")
        awaitLabel(collections.publicTitle)
        scene.assertAbsent("Люди", "Новости", "Рецензии", "Поиск по загруженным", "Только мои")
        val all = scene.action("Все").boundsInRoot
        val mine = scene.action("Мои коллекции").boundsInRoot
        val search = scene.action("Поиск в загруженных коллекциях").boundsInRoot
        val create = scene.action("Создать коллекцию").boundsInRoot
        assertTrue(all.right < mine.left && mine.right < search.left && search.right < create.left)
        assertTrue(mine.right < create.right / 2)
        assertEquals(all.center.y, create.center.y, 1f)
        scene.click(scene.action("Мои коллекции"))
        awaitLabel(collections.title)
        scene.assertAbsent(collections.publicTitle)
        assertEquals(true, scene.action("Мои коллекции").config.getOrNull(SemanticsProperties.Selected))
    }

    private fun RenderSession.openSiteAction(label: String) {
        settle()
        scene.click(scene.action("Меню"))
        settle()
        chooseMenuItem(label)
    }

    private fun RenderSession.openTitleMaterials() {
        settle()
        scene.click(scene.action("Материалы", "Материалы и обсуждения"))
        settle()
    }

    private fun RenderSession.chooseMenuItem(label: String) {
        val root = scene.semanticsOwners.last().rootSemanticsNode
        val action = root.descendants().first { label in it.labels() && it.isEnabledAction() }
        if (action.boundsInRoot.height < action.size.height) {
            val menu = root.descendants().first { node ->
                SemanticsActions.ScrollBy in node.config && node.descendants().any { label in it.labels() }
            }
            val scroll = checkNotNull(menu.config[SemanticsActions.ScrollBy].action)
            assertTrue(scroll(0f, action.positionInRoot.y - menu.positionInRoot.y))
            settle()
        }
        scene.click(scene.collectionTitle(label))
        settle()
    }

    @Test fun onlyAcceptedDownloadsLeaveTheTitle() = runBlocking(Dispatchers.Swing) {
        val jobs = CoroutineScope(coroutineContext + Job())
        try {
            val downloads = fixtureDownloads(jobs, temporary.newFolder()) { _, _, _, _, _ -> awaitCancellation() }
            val state = DesktopState(
                this, offlineCatalog(downloadable = true), DesktopShelf(temporary.newFolder()), DesktopPlayback(), downloads,
            )
            state.start()
            state.awaitLoaded()
            state.open(1L)
            state.awaitLoaded()
            val sources = listOf(checkNotNull(state.details).videos.first())
            val plan = fixturePlan(sources, me.yummydroid.app.data.PreferredQuality.P720)

            state.startDownload(plan.copy(animeId = 2L), sources)
            state.startDownload(plan, emptyList())
            assertEquals(1L, state.visibleTitle)
            assertTrue(downloads.tasks.isEmpty())

            state.startDownload(plan, sources)
            assertEquals(BrowseSection.Downloads, state.section)
            assertNull(state.visibleTitle)
            assertEquals(1, downloads.tasks.size)
            state.back()
            assertEquals(1L, state.visibleTitle)
            state.startDownload(plan, sources)
            assertEquals(1L, state.visibleTitle)
            assertEquals(1, downloads.tasks.size)
        } finally {
            jobs.cancel()
        }
    }

    @Test fun downloadPagesKeepSelectionAcrossJumpQualityAndReturn() = runBlocking(Dispatchers.Swing) {
        val jobs = CoroutineScope(coroutineContext + Job())
        try {
            val downloads = fixtureDownloads(jobs, temporary.newFolder()) { _, _, _, _, _ -> awaitCancellation() }
            val state = DesktopState(
                this, offlineCatalog(downloadable = true), DesktopShelf(temporary.newFolder()), DesktopPlayback(), downloads,
            )
            state.start()
            state.awaitLoaded()
            state.open(longTitleId)
            state.awaitLoaded()
            withScene(state, 960, 540) {
                settle()
                scene.click(scene.action("Скачать"))
                settle()
                scene.action("Серия 1")
                scene.assertAbsent("Серия 13")
                val pager = scene.action("Перейти к серии").boundsInWindow
                scene.click(scene.action("Все доступные"))
                settle()
                scene.visible("Выбрано 1181 из 1181")
                scene.click(scene.action("Снять выбор"))
                settle()
                scene.click(scene.action("Серия 2"))
                settle()
                scene.click(scene.action("Далее"))
                settle()
                scene.focused("Далее")
                scene.assertAbsent("Серия 2")
                scene.click(scene.action("Серия 13"))
                settle()
                capture("download-pages")
                scene.click(scene.action("Далее"))
                settle()
                scene.focused("Далее")
                press(Key.DirectionLeft)
                scene.focused("Перейти к серии")
                press(Key.Enter)
                settle()
                typeInFocusedField("1181")
                press(Key.Enter)
                settle()
                scene.click(scene.action("Серия 1181"))
                settle()
                assertEquals(pager, scene.action("Перейти к серии").boundsInWindow)
                awaitLabel("720p", clickable = true)
                scene.click(scene.action("720p"))
                awaitLabel("720p", clickable = true)
                scene.click(scene.action("720p"))
                settle()
                scene.action("Серия 1181")
                scene.click(scene.action("Ветер"))
                settle()
                press(Key.Escape)
                settle()
                scene.action("Серия 1181")
                scene.visible("Выбрано 3 из 1181 · 2, 13, 1181")
                capture("download-pages-last")
                val submit = scene.semanticsOwners.last().rootSemanticsNode.descendants().first {
                    "Скачать" in it.labels() && it.isEnabledAction() && !it.boundsInRoot.isEmpty
                }
                scene.click(submit)
                settle()
                assertEquals(listOf("2", "13", "1181"), downloads.tasks.map { it.video.episode })
                assertEquals(BrowseSection.Downloads, state.section)
                assertNull(state.visibleTitle)
                scene.visible("Очередь загрузок")
                scene.focused("Загрузки")
                press(Key.Escape)
                settle()
                assertEquals(longTitleId, state.visibleTitle)
                scene.action("Скачать")
            }
        } finally {
            jobs.cancel()
        }
    }

    @Test fun downloadPickerKeepsTypedRangeWhenChoosingQualityAndSkipsExistingFiles() = runBlocking(Dispatchers.Swing) {
        for ((width, height) in listOf(960 to 540, 1280 to 780)) {
            val root = temporary.newFolder()
            for (id in listOf(101, 104)) root.resolve("YummyDroid-1-$id.mp4").writeText("existing")
            val jobs = CoroutineScope(coroutineContext + Job())
            try {
                val downloads = fixtureDownloads(jobs, root) { _, _, _, _, _ -> awaitCancellation() }
                val state = DesktopState(
                    this, offlineCatalog(downloadable = true, mirroredVoices = true), DesktopShelf(temporary.newFolder()),
                    DesktopPlayback(), downloads,
                )
                state.start()
                state.awaitLoaded()
                state.open(1)
                state.awaitLoaded()
                withTimeout(5_000) { while (downloads.recordings?.size != 2) delay(5) }
                withScene(state, width, height) {
                    settle()
                    scene.click(scene.action("Скачать"))
                    settle()
                    val initialProvider = scene.semanticsOwners.last().rootSemanticsNode.descendants()
                        .flatMap { it.labels() }.first { it == "Aksor" || it == "Kodik" }
                    scene.click(scene.action(initialProvider))
                    settle()
                    scene.visible("Kodik")
                    scene.visible("Aksor")
                    capture("download-sources")
                    scene.click(scene.action("Kodik"))
                    settle()
                    scene.visible("Выбрано 0 из 10")
                    scene.assertAbsent("Перейти к серии")
                    scene.click(scene.action("Ветер"))
                    settle()
                    val voiceActions = scene.semanticsOwners.last().rootSemanticsNode.descendants()
                        .filter { it.isEnabledAction() && !it.boundsInRoot.isEmpty }.flatMap { it.labels() }.toList()
                    assertEquals(1, voiceActions.count { it == "Ветер" })
                    assertEquals(1, voiceActions.count { it == "Волна" })
                    assertTrue(voiceActions.none { "Kodik" in it || "Aksor" in it })
                    capture("download-voices")
                    scene.click(scene.action("Ветер"))
                    settle()
                    scene.click(scene.action("Все доступные"))
                    settle()
                    scene.visible("Выбрано 10 из 10 · 2-3, 5-12")
                    scene.click(scene.action("Снять выбор"))
                    settle()
                    scene.click(scene.visible("Номера серий"))
                    settle()
                    typeInFocusedField("1–5, 9")
                    scene.visible("Выбрано 4 из 10 · 2-3, 5, 9")
                    awaitLabel("720p", clickable = true)
                    scene.click(scene.action("720p"))
                    awaitLabel("720p", clickable = true)
                    scene.click(scene.action("720p"))
                    settle()
                    scene.visible("Выбрано 4 из 10 · 2-3, 5, 9")
                    scene.visible("720p")
                    capture("download-picker")
                    val submit = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }.last {
                        "Скачать" in it.labels() && it.isEnabledAction() && !it.boundsInRoot.isEmpty
                    }
                    scene.click(submit)
                    settle()
                    assertTrue(downloads.tasks.all { it.video.player.contains("Kodik") })
                    assertEquals(listOf(102L, 103L, 105L, 109L), downloads.tasks.map { it.video.id })
                    assertTrue(downloads.tasks.all { it.quality == me.yummydroid.app.data.PreferredQuality.P720 })
                    assertEquals(BrowseSection.Downloads, state.section)
                    scene.visible("Очередь загрузок")
                    scene.rightClick(scene.action("Загрузки"))
                    settle()
                    assertEquals(1L, state.visibleTitle)
                    assertEquals(BrowseSection.Catalog, state.section)
                }
            } finally {
                jobs.cancel()
            }
        }
    }

    @Test fun savedTitleOpensOfflineEpisodesAndBackRestoresItsRow() = runBlocking(Dispatchers.Swing) {
        val directory = temporary.newFolder()
        val video = VideoVariant(
            id = 3, animeId = 73, player = "Плеер", dubbing = "Русская озвучка", episode = "3",
            url = "", index = 2, durationSeconds = 1_440, views = 0,
        )
        DesktopDownloadTickets.save(directory, DesktopDownloadTicket(video, "Ночной причал", 1, complete = true))
        val file = directory.resolve(desktopMp4FileName(video)).apply { writeText("download") }
        val other = video.copy(id = 4, episode = "4", index = 3)
        DesktopDownloadTickets.save(directory, DesktopDownloadTicket(other, "Ночной причал", 2, complete = true))
        directory.resolve(desktopMp4FileName(other)).writeText("another")
        val shelf = DesktopShelf(temporary.newFolder())
        val key = desktopLocalKey(file, file.length(), file.lastModified())
        shelf.localResume.save(0, key, DesktopLocalPosition(510_000, 1_440_000))
        val state = DesktopState(
            this, offlineCatalog(), shelf, DesktopPlayback(),
            DesktopDownloads(this, directory),
        )
        state.start()
        state.awaitLoaded()
        state.select(BrowseSection.Downloads)
        withScene(state, 960, 540) {
            awaitLabel("Ночной причал", clickable = true)
            scene.assertAbsent("Открыть файл")
            scene.action("Обновить список")
            scene.click(scene.action("Ночной причал"))
            awaitLabel("Серии", clickable = true)
            assertTrue(state.details?.offlineMode == true)
            assertEquals(listOf(3L, 4L), state.details?.videos?.map { it.id })
            assertEquals(510_000L, state.episodeHistory(73).single().positionMs)
            scene.assertAbsent("Скачать")
            scene.assertAbsent("Материалы")
            scene.click(scene.action("Серии"))
            awaitLabel("Серия 3", clickable = true)
            scene.action("Серия 4")
            scene.rightClick(scene.action("Серия 3"))
            settle()
            scene.focused("Серии")
            scene.rightClick(scene.action("Серии"))
            awaitLabel("Ночной причал", clickable = true)
            settle()
            scene.focused("Ночной причал")
            scene.click(scene.action("Хранилище"))
            awaitLabel("Удалить аниме", clickable = true)
            scene.click(scene.action("Удалить аниме"))
            awaitLabel("Отмена", clickable = true)
            scene.focused("Отмена")
            scene.click(scene.action("Отмена"))
            settle()
            assertTrue(file.exists())
            scene.click(scene.action("Удалить аниме"))
            awaitLabel("Удалить", clickable = true)
            scene.click(scene.action("Удалить"))
            awaitLabel(russianText(R.string.ui_no_downloaded_episodes_yet))
            assertTrue(!file.exists())
            assertEquals(BrowseSection.Downloads, state.section)
            assertNull(state.selected)
        }
    }

    @Test fun localResumeDialogTakesFocusAndRightClickReturnsToDownloads() = runBlocking(Dispatchers.Swing) {
        val directory = temporary.newFolder()
        val video = VideoVariant(
            id = 3, animeId = 73, player = "Плеер", dubbing = "Русская озвучка", episode = "3",
            url = "", index = 2, durationSeconds = 1_440, views = 0,
        )
        val file = directory.resolve(desktopMp4FileName(video)).apply { writeText("download") }
        val shelf = DesktopShelf(temporary.newFolder())
        val key = desktopLocalKey(file, file.length(), file.lastModified())
        shelf.localResume.save(0, key, DesktopLocalPosition(510_000, 1_440_000))
        val state = DesktopState(
            this, offlineCatalog(), shelf, DesktopPlayback(),
            DesktopDownloads(this, directory),
        )
        state.start()
        state.awaitLoaded()
        state.select(BrowseSection.Downloads)
        withScene(state, 960, 540) {
            awaitLabel(file.name, clickable = true)
            scene.assertAbsent("Открыть файл")
            scene.action("Обновить список")
            scene.click(scene.action(file.name))
            awaitLabel("Продолжить с 08:30")
            scene.focused("Продолжить с 08:30")
            capture("local-resume")
            val restart = scene.action("С начала").boundsInWindow
            val resume = scene.action("Продолжить с 08:30").boundsInWindow
            assertEquals(restart.top, resume.top, 1f)
            assertTrue(scene.activePanelBounds().width - (resume.right - restart.left) in 16f..54f)
            scene.rightClick(scene.action(russianText(R.string.ui_from_start)))
            settle()
            assertNull(state.localChoice)
            assertEquals(BrowseSection.Downloads, state.section)
            assertEquals(510_000L, state.positions[key]?.positionMs)
            scene.action(file.name)
        }
    }

    @Test fun windowsDownloadQueuePausesResumesAndCancelsOffline() = runBlocking(Dispatchers.Swing) {
        val directory = temporary.newFolder()
        val childScope = CoroutineScope(coroutineContext + Job())
        val started = CompletableDeferred<Unit>()
        fun video(id: Long, episode: String) = me.yummydroid.app.data.VideoVariant(
            id = id, animeId = 73, player = "Локальный плеер", dubbing = "Русская озвучка", episode = episode,
            url = "https://media.invalid/$id.mp4", index = id.toInt(), durationSeconds = null, views = 0,
        )
        val complete = video(3, "3")
        val paused = video(4, "4")
        val active = video(5, "5")
        DesktopDownloadTickets.save(directory, DesktopDownloadTicket(complete, "Вечерний маяк", 1, complete = true))
        directory.resolve(desktopMp4FileName(complete)).writeBytes(ByteArray(2_048) { 7 })
        DesktopDownloadTickets.save(directory, DesktopDownloadTicket(paused, "Тихий город", 2))
        val downloads = fixtureDownloads(childScope, directory) { _, _, _, _, progress ->
            progress(3_145_728, 6_291_456)
            started.complete(Unit)
            awaitCancellation()
        }
        try {
            val state = DesktopState(
                this, offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(), downloads,
            )
            state.start()
            state.awaitLoaded()
            state.select(BrowseSection.Downloads)
            downloads.refresh()
            withTimeout(5_000) {
                while (downloads.tasks.size != 1 || downloads.recordings.orEmpty().size != 1) delay(5)
            }
            // The render fixture models the persisted byte counts. The transport test
            // creates a real interrupted transfer and verifies these values on restore.
            downloads.tasks.single().savedProgress(20_971_520L to 83_886_080L)
            assertTrue(downloads.enqueue(active, "Ветер над заливом"))
            withTimeout(5_000) { started.await() }
            withScene(state, 960, 540) {
                fun queueAction(title: String, label: String): SemanticsNode {
                    val text = scene.visible(title).boundsInRoot
                    return scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
                        .filter {
                            label in it.labels() && it.isEnabledAction() && !it.boundsInRoot.isEmpty &&
                                it.boundsInRoot.left >= text.right
                        }.minBy { kotlin.math.abs(it.boundsInRoot.top - text.top) }
                }
                awaitLabel("Вечерний маяк")
                awaitLabel("20.0 МБ из 80.0 МБ")
                awaitLabel("3.0 МБ из 6.0 МБ")
                capture("resume-queue")
                scene.click(queueAction("Ветер над заливом", "Приостановить загрузку"))
                awaitLabel("Продолжить загрузку")
                scene.click(queueAction("Ветер над заливом", "Продолжить загрузку"))
                awaitLabel("Приостановить загрузку")
                scene.click(queueAction("Ветер над заливом", "Отменить загрузку"))
                awaitLabel("Удалить из очереди")
                scene.click(queueAction("Тихий город", "Удалить из очереди"))
                awaitLabel("Вечерний маяк")
                assertTrue(downloads.tasks.isEmpty())
            }
        } finally {
            childScope.cancel()
        }
    }

    private suspend fun CoroutineScope.startOffline(
        signedIn: Boolean, downloadable: Boolean = false, library: Boolean = false,
    ): DesktopState {
        val state = DesktopState(
            this, offlineCatalog(downloadable = downloadable, library = library), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        if (signedIn) state.login(UserProfile(42, "Юки", ""), "offline-session", remember = false)
        state.awaitLoaded()
        return state
    }

    private suspend fun CoroutineScope.startWithSavedAccount(): DesktopState {
        // The temporary shelf uses the same per-user Windows DPAPI vault as the desktop app.
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val state = startOffline(signedIn = false)
        state.login(UserProfile(71, "Рен", ""), "offline-session-71", remember = true)
        state.login(UserProfile(42, "Юки", ""), "offline-session", remember = false)
        state.awaitLoaded()
        return state
    }

    private suspend fun RenderSession.openAccounts(guest: Boolean = false) {
        settle()
        scene.click(scene.action(if (guest) "Аккаунт" else "Профиль"))
        settle()
        if (!guest) {
            val menu = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
                .first { "Аккаунты" in it.labels() }
            if (menu.boundsInRoot.height < menu.size.height) scrollDownFrom("Моя страница")
        }
        scene.click(scene.action(if (guest) "Аккаунты на устройстве" else "Аккаунты"))
        // The list is rendered before the vault refresh enables its actions.
        awaitLabel(if (guest) "Вход" else "Добавить аккаунт", clickable = true)
    }

    private suspend fun RenderSession.awaitAccountChange(state: DesktopState, id: Long?) {
        withTimeout(5_000) {
            while (state.panel != null) { settle(); delay(5) }
        }
        state.awaitLoaded()
        settle()
        scene.assertAbsent("Аккаунты")
        assertEquals(id, state.profile?.id)
    }

    @Test fun guestAndAdditionalAccountOfferPhoneSignIn() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Аккаунт"))
            settle()
            val phone = scene.action("Войти с телефона").boundsInWindow
            val login = scene.action("Вход с логином/паролем")
            val accounts = scene.action("Аккаунты на устройстве").boundsInWindow
            assertEquals(phone.width, login.boundsInWindow.width, 1f)
            assertTrue(phone.bottom <= login.boundsInWindow.top && login.boundsInWindow.bottom <= accounts.top)
            scene.assertAbsent("Вход")
            capture("guest-login")
            scene.click(login)
            awaitLabel("Логин или email")
            assertFalse(scene.visible("Войти").isEnabledAction())
            scene.assertAbsent("Аккаунты на устройстве")
            val fields = scene.semanticsOwners.last().rootSemanticsNode.descendants()
                .filter { SemanticsActions.SetText in it.config }.toList()
            assertEquals(2, fields.size)
            for ((field, value) in fields.zip(listOf("viewer", "fixture-password"))) {
                assertTrue(checkNotNull(field.config[SemanticsActions.SetText].action)(AnnotatedString(value)))
            }
            awaitLabel("Войти", clickable = true)
            press(Key.Escape)
            awaitLabel("Аккаунты на устройстве", clickable = true)
            scene.click(scene.action("Аккаунты на устройстве"))
            awaitLabel("Вход", clickable = true)
            scene.click(scene.action("Вход"))
            awaitLabel("Войти с телефона", clickable = true)
            val top = scene.semanticsOwners.last().rootSemanticsNode.descendants()
            assertTrue(top.any { "Войти с телефона" in it.labels() && it.isEnabledAction() })
            press(Key.Escape)
            awaitLabel("Вход", clickable = true)
            scene.assertAbsent("Логин или email")
            scene.visible("Гость")
        }
    }

    @Test fun phoneLoginRendersScannableQrThenOneCodeWithoutPcApprovalAtDifferentScales() = runBlocking(Dispatchers.Swing) {
        val ip = "192.168.10.24"
        val address = "$ip:54128"
        val payload = "yummydroid-pair://$address/" + "0123456789abcdef".repeat(4) + "/" + "ab".repeat(16)
        val qrLabel = "QR-код для входа с телефона"
        val rememberLabel = "Запомнить на этом компьютере"
        for ((width, height, density) in listOf(Triple(840, 480, 1f), Triple(1280, 780, 1.5f))) {
            val scan = CompletableDeferred<Unit>()
            val pairing = DesktopPhonePairing(
                this, { error("No login expected") }, { _, _, _ -> error("No commit expected") },
                networks = { listOf(DesktopPairingNetwork(InetAddress.getByName(ip) as Inet4Address, 24)) },
                exchange = { _, ready, onCode, _ ->
                    ready(TvPairingOffer(payload))
                    scan.await()
                    onCode("482915")
                    awaitCancellation()
                },
            )
            var dismissed = false
            val scene = ImageComposeScene(width, height, Density(density), coroutineContext = coroutineContext) {
                YummyDroidTheme {
                    AppAppearanceTheme(AppAppearance.Classic) {
                        PhoneLoginPanel(pairing) { dismissed = true; pairing.close() }
                    }
                }
            }
            try {
                pairing.start()
                with(RenderSession(scene, width, height)) {
                    awaitLabel(qrLabel)
                    scene.assertAbsent(address, "Адрес для ручного ввода")
                    scene.click(scene.action(rememberLabel))
                    settle()
                    assertTrue(pairing.rememberAccount)
                    val screenshot = ImageIO.read(capture("phone-login"))
                    val offer = scene.activePanelBounds()
                    val qr = scene.visible(qrLabel).boundsInWindow
                    assertTrue("Unexpected QR padding: $offer, $qr", (offer.height - qr.height) / density in 24f..58f)
                    val pixels = screenshot.getRGB(0, 0, width, height, null, 0, width)
                    val source = RGBLuminanceSource(width, height, pixels)
                    val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
                    assertEquals(payload, decoded)
                    assertTrue(isValidTvPairingTarget(decoded))
                    scan.complete(Unit)
                    awaitLabel("482 915")
                    scene.visible("Если коды совпадают, подтвердите вход на телефоне.")
                    scene.assertAbsent(qrLabel, rememberLabel, "Обе совпадают", "Не совпадают")
                    capture("phone-compare")
                    val comparison = scene.activePanelBounds()
                    assertTrue(comparison.width < offer.width && comparison.height < offer.height)
                    val prompt = scene.visible("Сверьте код на обоих экранах").boundsInWindow
                    assertTrue((prompt.top - comparison.top) / density in 8f..22f)
                    press(Key.Escape)
                    assertTrue(dismissed)
                }
            } finally {
                pairing.close()
                scene.close()
            }
        }
    }

    @Test fun accountsRememberSwitchAndForgetWithoutRemovingOtherSavedLogins() = runBlocking(Dispatchers.Swing) {
        val state = startWithSavedAccount()
        withScene(state, 1280, 780) {
            openAccounts()
            scene.visible("Текущий аккаунт · #42")
            scene.click(scene.action("Сохранить этот аккаунт"))
            awaitLabel("Забыть аккаунт Юки", clickable = true)
            scene.visible("Текущий аккаунт · сохранён · #42")
            scene.action("Забыть аккаунт Рен")
            capture("accounts")
            scene.assertNoDialogHeader("Аккаунты на устройстве")
            scene.click(scene.action("Рен", "Переключиться · #71"))
            awaitLabel("Переключиться", clickable = true)
            scene.assertNoDialogHeader("Переключиться на Рен?")
            scene.focused("Отмена")
            press(Key.Escape)
            assertEquals(42L, state.profile?.id)
            scene.click(scene.action("Рен", "Переключиться · #71"))
            awaitLabel("Переключиться", clickable = true)
            scene.click(scene.action("Переключиться"))
            awaitAccountChange(state, 71L)
            assertTrue(state.rememberSession)
            assertEquals(setOf(42L, 71L), state.savedAccounts.map { it.id }.toSet())

            openAccounts()
            scene.action("Юки", "Переключиться · #42")
            scene.click(scene.action("Перейти в гостевой режим"))
            awaitAccountChange(state, null)
            openAccounts(guest = true)
            scene.visible("Гость")
            scene.assertAbsent("Перейти в гостевой режим")
            scene.action("Рен", "Переключиться · #71")
            scene.click(scene.action("Юки", "Переключиться · #42"))
            awaitLabel("Переключиться", clickable = true)
            assertNull(state.profile)
            scene.click(scene.action("Переключиться"))
            awaitAccountChange(state, 42L)

            openAccounts()
            scene.click(scene.action("Забыть аккаунт Юки"))
            awaitLabel("Отмена", clickable = true)
            scene.focused("Отмена")
            press(Key.Escape)
            scene.visible("Текущий аккаунт · сохранён · #42")
            scene.click(scene.action("Забыть аккаунт Юки"))
            awaitLabel("Отмена", clickable = true)
            scene.click(scene.action("Забыть"))
            awaitLabel("Сохранить этот аккаунт", clickable = true)
            scene.visible("Текущий аккаунт · #42")
            assertEquals(42L, state.profile?.id)
            assertEquals(71L, state.savedAccounts.single().id)
            scene.click(scene.action("Перейти в гостевой режим"))
            awaitLabel("Сохранить и продолжить", clickable = true)
            scene.click(scene.action("Продолжить без сохранения"))
            awaitAccountChange(state, null)
            assertEquals(71L, state.savedAccounts.single().id)
        }
    }

    @Test fun accountsAskBeforeLeavingATemporaryLoginAndAllowBackingOutOfAdd() = runBlocking(Dispatchers.Swing) {
        val state = startWithSavedAccount()
        withScene(state, 960, 540) {
            openAccounts()
            scene.focused("Рен")
            press(Key.Enter)
            scene.action("Сохранить и продолжить")
            scene.focused("Отмена")
            capture("account-switch")
            val commands = listOf("Отмена", "Продолжить без сохранения", "Сохранить и продолжить")
                .map { scene.action(it).boundsInWindow }
            commands.zipWithNext().forEach { (left, right) ->
                assertEquals(left.top, right.top, 1f)
                assertEquals(left.height, right.height, 1f)
                assertEquals(8f, right.left - left.right, 1f)
            }
            press(Key.Enter)
            scene.visible("Текущий аккаунт · #42")
            assertEquals(42L, state.profile?.id)
            assertEquals(71L, state.savedAccounts.single().id)

            scene.click(scene.action("Добавить аккаунт"))
            awaitLabel("Сохранить и продолжить", clickable = true)
            scene.click(scene.action("Продолжить без сохранения"))
            awaitLabel("Логин или email")
            scene.visible("Пароль")
            scene.action("Запомнить меня на этом компьютере")
            capture("account-add")
            scene.rightClick(scene.action("Запомнить меня на этом компьютере"))
            awaitLabel("Рен", clickable = true)
            scene.assertAbsent("Логин или email")
            assertEquals(42L, state.profile?.id)
            assertEquals(71L, state.savedAccounts.single().id)

            scene.click(scene.action("Рен", "Переключиться · #71"))
            awaitLabel("Продолжить без сохранения", clickable = true)
            scene.click(scene.action("Сохранить и продолжить"))
            awaitAccountChange(state, 71L)
            openAccounts()
            scene.visible("Текущий аккаунт · сохранён · #71")
            scene.action("Юки", "Переключиться · #42")
        }
    }

    @Test fun ownPublicProfileRestoresTheAccountMenuOnBack() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 1280, 780) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            scene.click(scene.action("Моя страница"))
            awaitLabel("Пишу о тихих историях.")
            scene.focused("Статистика просмотров")
            scene.action("Мои рецензии")
            scene.action("Мои публикации")
            scene.assertAbsent("Написать")
            press(Key.Escape)
            scene.focused("Моя страница")
            scene.assertAbsent("Пишу о тихих историях.")
            press(Key.Escape)
            assertNull(state.accountNavigation)
        }
    }

    @Test fun guestCanReadTheCommentAuthorProfileAndReturnToTheDiscussion() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 960, 720) {
            openTitleMaterials()
            scene.click(scene.action("Все обсуждения"))
            awaitLabel("Мика", clickable = true)
            scene.click(scene.action("Мика"))
            awaitLabel("Люблю старую анимацию и истории о космосе.")
            scene.focused("Друзья")
            scene.action("Списки аниме")
            scene.assertAbsent("Написать", "Добавить в друзья")
            scene.rightClick(scene.action("Друзья"))
            awaitDismissal("Люблю старую анимацию и истории о космосе.")
            scene.action("Ответы · 1")
            assertEquals(DesktopPanel.Comments, state.panel)
            press(Key.Escape)
            scene.focused("Все обсуждения")
            press(Key.Escape)
            scene.focused("Материалы")
            assertEquals(3L, state.selected)
        }
    }

    @Test fun guestThreadFromNarrowTitleReturnsToTheComment() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 360, 640) {
            val comment = "Особенно понравился эпизод у пристани."
            settle()
            scrollToTitleSection("Комментарии")
            awaitLabel(comment, clickable = true)
            scene.click(scene.action(comment))
            awaitLabel("Показать спойлер", clickable = true)
            scene.assertAbsent("Сохранённые обсуждения")
            capture("live-thread")
            scene.click(scene.action("Показать спойлер"))
            settle()
            capture("live-thread-revealed")
            press(Key.Escape)
            awaitDismissal("Рен")
            scene.action(comment)
        }
    }

    @Test fun guestThreadCopiesAreOptInHideSpoilersAndRespectClearing() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        val threads = state.socialCopies().threads
        assertNull(threads.recordingGeneration())
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Настройки"))
            settle()
            goToSettingsSection("Сохранённые обсуждения")
            val switch = "Сохранять открытые обсуждения"
            awaitLabel(switch, clickable = true)
            scene.click(scene.action(switch))
            awaitLabel("Только чтение", clickable = true)
            scene.click(scene.action("Только чтение"))
            awaitLabel("Сохранённых обсуждений пока нет.")
            capture("offline-threads")
            press(Key.Escape)
            press(Key.Escape)
            state.open(3)
            state.awaitLoaded()
            val title = checkNotNull(state.details).info.title
            openTitleMaterials()
            scene.click(scene.action("Все обсуждения"))
            awaitLabel("Ответы · 1")
            scene.assertAbsent("Сохранённые обсуждения")
            scene.click(scene.action("Ответы · 1"))
            awaitLabel("Показать спойлер")
            scene.assertAbsent("Сохранённые обсуждения")
            capture("live-thread")
            withTimeout(5_000) { while (threads.list().isEmpty()) { delay(5); settle() } }
            assertEquals(title, threads.list().single().animeTitle)
            press(Key.Escape)
            assertEquals(3L, state.selected)
            assertEquals(DesktopPanel.Comments, state.panel)
            scene.focused("Ответы · 1")
            press(Key.Escape)
            assertNull(state.panel)
            scene.focused("Все обсуждения")
            press(Key.Escape)
            scene.focused("Материалы")
            press(Key.Escape)
            scene.click(scene.action("Настройки"))
            settle()
            goToSettingsSection("Сохранённые обсуждения")
            awaitLabel("Только чтение", clickable = true)
            scene.click(scene.action("Только чтение"))
            withTimeout(5_000) {
                while (scene.semanticsOwners.last().rootSemanticsNode.descendants().none {
                    title in it.labels() && it.isEnabledAction() && !it.boundsInRoot.isEmpty
                }) {
                    delay(5)
                    settle()
                }
            }
            scene.click(scene.collectionTitle(title))
            awaitLabel("Показать спойлер", clickable = true)
            val spoiler = "Последний паром вернётся в город."
            scene.assertAbsent(spoiler)
            scene.click(scene.action("Показать спойлер"))
            awaitLabel(spoiler)
            press(Key.Escape)
            press(Key.Escape)
            scene.click(scene.action("Очистить обсуждения"))
            awaitLabel("Новые обсуждения продолжат сохраняться.")
            scene.focused("Отмена")
            press(Key.Escape)
            assertEquals(1, threads.list().size)
            scene.click(scene.action("Очистить обсуждения"))
            awaitLabel("Новые обсуждения продолжат сохраняться.")
            scene.click(scene.action("Удалить"))
            awaitLabel("Копии удалены")
            assertTrue(threads.list().isEmpty())
            assertTrue(threads.recordingGeneration() != null)
            scene.click(scene.action(switch))
            awaitLabel("Новые обсуждения больше не будут сохраняться.")
            scene.click(scene.action("Отключить и удалить"))
            awaitLabel(switch)
            assertNull(threads.recordingGeneration())
            press(Key.Escape)
            assertNull(state.panel)
        }
    }

    @Test fun signedInTitleShowsListsRatingsAndVoiceSubscriptionsInASmallWindow() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true, downloadable = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            settle()
            awaitLabel("В планах")
            awaitLabel("Добавить в любимые на сайте")
            scene.click(scene.action("Статус просмотра"))
            capture("lists")
            scene.assertNoDialogHeader("Статус просмотра")
            scene.action("Без статуса")
            scene.action("Просмотрено")
            press(Key.Escape)
            scene.assertAbsent("Ещё", "На сайт", "Видео о тайтле", "Рецензии", "Новости", "Все обсуждения")
            val badge = me.yummydroid.app.formatRating(checkNotNull(state.details?.info?.rating))
            scene.click(scene.action(badge))
            capture("rating")
            scene.action("Оценка 10")
            press(Key.Escape)
            scene.action(badge)
            openTitleMaterials()
            scene.assertNoDialogHeader("Материалы и обсуждения", "Любимые", "Статус просмотра", "Подписки на новые серии")
            scene.focused("Трейлеры")
            scene.assertAbsent("Оценить аниме")
            press(Key.Escape)
            scene.focused("Материалы")
            scene.assertAbsent("В коллекцию")
            listOf("В планах", "Любимые", "Скачать", "Подписки", "Материалы", "Поделиться").map {
                scene.action(it).boundsInWindow
            }.zipWithNext().forEach { (a, b) ->
                assertTrue(a.right <= b.left)
                assertEquals(a.top, b.top, 1f)
            }
            capture("signed-title")
            scene.assertAbsent("Серия 1")
            scene.click(scene.action("Серии"))
            capture("signed-episodes")
            assertTrue("Last episode clipped in a small window", scene.action("Серия 5").boundsInWindow.bottom <= 540f)
            press(Key.Escape)
            scene.focused("Серии")
            scene.click(scene.action("Подписки на новые серии"))
            awaitLabel("Подписаться")
            capture("voice-subscriptions")
            scene.rightClick(scene.action("Подписаться"))
            settle()
            assertEquals(3L, state.selected)
            scene.action("Статус просмотра")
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

    @Test fun selectingEachSizeInSettingsReflowsTheCurrentGridAndKeepsNavigation() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 1280, 720) {
            settle()
            fun choose(label: String): Float {
                scene.click(scene.action("Настройки"))
                settle()
                scene.click(scene.action("Размер карточек"))
                settle()
                scene.click(scene.action(label))
                settle()
                scene.action("Размер карточек", label)
                press(Key.Escape)
                assertNull(state.panel)
                scene.click(scene.action("Каталог"))
                settle()
                scene.focused(titles.first())
                press(Key.DirectionRight)
                scene.focused(titles[1])
                press(Key.DirectionLeft)
                scene.focused(titles.first())
                return scene.action(titles.first()).boundsInRoot.width
            }
            val initial = scene.action(titles.first()).boundsInRoot.width
            val compact = choose("Компактный")
            val large = choose("Большой")
            val normal = choose("Стандартный")
            assertEquals(initial, normal, 1f)
            assertTrue(compact < normal && normal < large)
        }
    }

    @Test fun changingPosterSizeResizesTheVisibleCardsWithoutReopeningTheCatalog() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        for ((width, height) in listOf(360 to 680, 411 to 812, 960 to 540, 1280 to 720, 1679 to 900, 640 to 300, 640 to 700)) {
            withScene(state, width, height) {
                fun firstCard(option: PosterCardSize): androidx.compose.ui.geometry.Rect {
                    state.preferences.save(state.preferences.current.copy(posterCardSize = option))
                    settle()
                    if (width == 360 || width == 960 || width == 640) capture("posters-$option")
                    return scene.action(titles.first()).boundsInRoot
                }
                val normal = firstCard(PosterCardSize.Standard)
                val compact = firstCard(PosterCardSize.Compact)
                val large = firstCard(PosterCardSize.Large)
                assertTrue("$width × $height, $compact, $normal, $large",
                    compact.height < normal.height && normal.height < large.height)
                assertEquals(normal.left, compact.left, 1f)
                assertEquals(normal.left, large.left, 1f)
                val firstButton = scene.action("Каталог").boundsInRoot
                val lastButton = scene.action("Закрыть окно").boundsInRoot
                for (card in listOf(compact, normal, large)) {
                    assertEquals("Cut off at $width × $height, $card", card.width * 1.5f, card.height, 1f)
                }
                if (width >= 640) assertEquals(firstButton.center.y, lastButton.center.y, 1f)
                assertEquals(normal.left, firstButton.left + firstButton.width / 16f, 1f)
                assertEquals(normal.left, width - lastButton.right + lastButton.width / 16f, 1f)
                assertEquals(normal, firstCard(PosterCardSize.Standard))
            }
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
            this, offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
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

    @Test fun siteMenuOpensPublicPagesDirectlyAndReturnsOneLevelAtATime() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 1280, 780) {
            openSiteAction("Пользователи")
            awaitLabel("Никнейм")
            press(Key.Escape)
            chooseMenuItem("Новости")
            awaitLabel("Пока нет новостей")
            scene.assertSectionPage("Новости")
            scene.assertAbsent("Рецензии", "Люди", "Коллекции")
            scene.click(scene.action("Настройки"))
            settle()
            scene.assertSectionPage("Настройки", "Пока нет новостей")
            press(Key.Escape)
            settle()
            scene.assertSectionPage("Новости")
            scene.visible("Пока нет новостей")
            press(Key.Escape)
            scene.focused("Новости")
            chooseMenuItem("Видео")
            awaitLabel("Мария")
            scene.click(scene.action("Мария"))
            awaitLabel("Первый взгляд")
            scene.action("Отписаться")
            capture("blogger-author")
            scene.click(scene.action("Первый взгляд"))
            awaitLabel("Смотреть на YouTube")
            capture("bloggers")
            scene.rightClick(scene.action("Смотреть на YouTube"))
            settle()
            scene.action("Первый взгляд")
            press(Key.Escape)
            scene.action("Мария")
            press(Key.Escape)
            assertEquals(DesktopPanel.Shortcuts, state.panel)
            scene.action("Пользователи")
            press(Key.Escape)
            assertNull(state.panel)
        }
    }

    @Test fun bloggerCountersShareTheHeaderWithSubscriptionAtBothWidths() = runBlocking(Dispatchers.Swing) {
        for (width in listOf(320, 760)) {
            val state = startOffline(signedIn = true)
            withScene(state, width, 640) {
                openSiteAction("Видео")
                awaitLabel("Орбита")
                scene.click(scene.action("Орбита"))
                awaitLabel("Первый взгляд")
                val stats = scene.visible(if (width == 320) "10 видео\n2 подписчика" else "10 видео · 2 подписчика").boundsInWindow
                val subscribe = scene.action("Подписаться").boundsInWindow
                assertTrue(stats.right <= subscribe.left && stats.center.y in subscribe.top..subscribe.bottom)
                assertTrue(subscribe.right <= width && subscribe.bottom <= scene.action("Первый взгляд").boundsInWindow.top)
                capture("blogger-summary")
                press(Key.Escape)
                scene.focused("Орбита")
            }
        }
    }

    @Test fun offlineBloggerVoteKeepsRealTotalsAndCanBeRemovedBeforeReconnect() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openSiteAction("Видео")
            awaitLabel("Мария")
            scene.click(scene.action("Мария"))
            awaitLabel("Первый взгляд")
            scene.click(scene.action("Первый взгляд"))
            awaitLabel("Нравится · 11")
            scene.click(scene.action("Не нравится · 2"))
            awaitLabel(russianText(R.string.vote_pending))
            val initial = scene.action("Не нравится · 2")
            assertEquals(true, initial.config.getOrNull(SemanticsProperties.Selected))
            capture("vote-queued")
            scene.click(initial)
            withTimeout(5_000) {
                while (true) {
                    settle()
                    val label = scene.visible("Не нравится · 2")
                    if (label.config.getOrNull(SemanticsProperties.Selected) == false &&
                        SemanticsProperties.Disabled !in label.config) break
                    delay(5)
                }
            }
            assertEquals(false, scene.action("Нравится · 11").config.getOrNull(SemanticsProperties.Selected))
            press(Key.Escape)
            scene.action("Первый взгляд")
        }
    }

    @Test fun createPostKeepsDraftAcrossRetryAndPicksAnimeWithoutDuplicates() = runBlocking(Dispatchers.Swing) {
        posts.failNextCategories = true
        val state = startOffline(signedIn = true)
        val title = "Свет на набережной"
        val body = "Режиссёр рассказал о встрече героев спустя годы.\nВ пятницу пройдёт показ фильма & беседа с актёрами."
        withScene(state, 960, 540) {
            openSiteAction("Новости")
            awaitLabel("Пока нет новостей")
            scene.click(scene.action("Написать пост"))
            awaitLabel("Не удалось загрузить категории.")
            typeInFocusedField(title)
            press(Key.Tab)
            typeInFocusedField(body)
            assertTrue(runCatching { scene.action("Отправить пост") }.isFailure)
            scene.click(scene.action("Повторить"))
            awaitLabel("Новости аниме")
            scene.click(scene.action("Статьи"))
            settle()
            scene.click(scene.action("Добавить аниме"))
            awaitLabel("Введите минимум 2 символа")
            typeInFocusedField("Тихий")
            press(Key.Enter)
            awaitLabel("Добавить")
            scene.click(scene.action("Тихий город", "Добавить"))
            awaitLabel("Аниме · 1")
            scene.click(scene.action("Добавить аниме"))
            awaitLabel("Введите минимум 2 символа")
            typeInFocusedField("Тихий")
            press(Key.Enter)
            awaitLabel("В публикации")
            scene.visible("Тихий город", "В публикации")
            assertTrue(runCatching { scene.action("Тихий город", "В публикации") }.isFailure)
            press(Key.Escape)
            scene.action("Убрать «Тихий город» из публикации")
            press(Key.Escape)
            scene.visible("Несохранённые изменения будут потеряны.")
            scene.action("Отменить изменения")
            scene.focused("Продолжить")
            scene.click(scene.action("Продолжить"))
            settle()
            scene.assertNoDialogHeader("Написать пост", "Сортировка", "Сначала новые")
            capture("post-editor")
            scene.click(scene.action("Отправить пост"))
            settle()
            scene.visible("Отправить пост на публикацию?")
            assertNull(posts.created)
            scene.click(scene.action("Отправить"))
            awaitLabel("Пост отправлен на публикацию")
            awaitLabel(title)
            capture("post-feed")
            scene.focused("Категория")
            assertEquals(
                Json.parseToJsonElement("""{"title":"$title","text":"${body.replace("\n", "<br>").replace("&", "&amp;")}","category":3,"anime_ids":[3]}"""),
                Json.parseToJsonElement(checkNotNull(posts.created)),
            )
            scene.click(scene.action(title))
            awaitLabel("Изменить пост")
            scene.visible(body)
            scene.collectionTitle("Тихий город")
        }
    }

    @Test fun userPostFiltersAndTitleOnlyEditPreserveFormattedTextAndLinks() = runBlocking(Dispatchers.Swing) {
        posts.written = true
        posts.failNextEdit = true
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            scene.click(scene.action("Моя страница"))
            awaitLabel("Мои публикации")
            scene.click(scene.action("Мои публикации"))
            awaitLabel(postHeadline)
            assertEquals("42", posts.lastOwner)
            scene.click(scene.action("Сортировка"))
            awaitLabel("Сначала лучшие", clickable = true)
            scene.click(scene.action("Сначала лучшие"))
            awaitLabel(postHeadline)
            scene.click(scene.action("Категория"))
            awaitLabel("Интервью")
            scene.assertNoDialogHeader("Категория", postHeadline, "Написать пост")
            capture("post-filters")
            scene.click(scene.action("Интервью"))
            awaitLabel("В этой категории нет публикаций")
            assertEquals("best", posts.lastOrder)
            assertEquals("interview", posts.lastCategory)
            scene.click(scene.action("Категория"))
            awaitLabel("Статьи")
            scene.click(scene.action("Новости аниме"))
            awaitLabel(postHeadline)
            assertEquals("anime_news", posts.lastCategory)
            scene.click(scene.action(postHeadline))
            awaitLabel("Изменить пост")
            scene.readingIcon("Нравится")
            scene.readingIcon("Не нравится")
            scene.readingIcon("Удалить пост")
            capture("post-details")
            scene.click(scene.readingIcon("Изменить пост"))
            awaitLabel("Интервью")
            val title = "Тихий город готовится к премьере"
            typeInFocusedField(title)
            press(Key.Enter, ctrl = true)
            scene.visible("Сохранить изменения в посте?")
            scene.assertAbsent("После изменения текста исходное форматирование не сохранится.")
            scene.click(scene.action("Сохранить"))
            awaitLabel("Не удалось сохранить пост. Попробуйте ещё раз.")
            assertEquals(1, posts.edits)
            scene.click(scene.action("Сохранить"))
            awaitLabel("Изменения сохранены")
            awaitLabel(title)
            assertEquals(2, posts.edits)
            assertEquals("""{"title":"$title"}""", posts.patch)
            scene.click(scene.action(title))
            awaitLabel("Изменить пост")
            scene.visible("Свет на набережной")
            scene.collectionTitle("Тихий город")
        }
    }

    @Test fun deletingPostInsideLinkedTitleRefreshesTheOriginalFeed() = runBlocking(Dispatchers.Swing) {
        posts.written = true
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openSiteAction("Новости")
            awaitLabel(postHeadline)
            scene.click(scene.action(postHeadline))
            awaitLabel("Изменить пост")
            scene.click(scene.collectionTitle("Тихий город"))
            state.awaitLoaded()
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Новости"))
            awaitLabel(postHeadline)
            assertEquals("3", posts.lastAnime)
            scene.click(scene.action("Написать пост"))
            awaitLabel("Интервью")
            scene.action("Убрать «Тихий город» из публикации")
            press(Key.Escape)
            scene.click(scene.action(postHeadline))
            awaitLabel("Удалить пост")
            scene.click(scene.action("Удалить пост"))
            settle()
            scene.rightClick(scene.action("Удалить"))
            settle()
            assertEquals(2, posts.articleReads)
            assertTrue(!posts.deleted)
            scene.click(scene.action("Удалить пост"))
            settle()
            scene.click(scene.action("Удалить"))
            awaitLabel("Пост удалён")
            awaitLabel("Пока нет новостей")
            press(Key.Escape)
            scene.focused("Новости")
            press(Key.Escape)
            press(Key.Escape)
            awaitLabel("Пока нет новостей")
            assertNull(state.panel)
            assertTrue(state.mainPage is ClientAccountPage.Posts)
            assertEquals(2, posts.articleReads)
            scene.assertAbsent(postHeadline, "Удалить пост", "Повторить")
        }
    }

    @Test fun guestTitleMaterialsReturnFocusToTheStripOnCancel() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 840, 480) {
            settle()
            scene.assertAbsent("На сайт", "Любимые", "Статус просмотра", "Подписки на новые серии")
            scene.assertAbsent("Ещё", "Видео о тайтле", "Рецензии", "Новости", "Все обсуждения")
            openTitleMaterials()
            scene.assertNoDialogHeader(
                "Материалы и обсуждения", "Оценить аниме", "В коллекцию",
                "Любимые", "Статус просмотра", "Подписки на новые серии",
            )
            val rows = listOf("Трейлеры", "Коллекции", "Рецензии", "Новости", "Все обсуждения", "В списках зрителей", "Видео о тайтле")
            val positions = rows.map { scene.collectionTitle(it).boundsInWindow.top }
            assertTrue(positions.zipWithNext().all { (first, next) -> first < next })
            scene.focused("Трейлеры")
            press(Key.Escape)
            scene.focused("Материалы")
            press(Key.Enter)
            scene.focused("Трейлеры")
            scene.rightClick(scene.action("Новости"))
            settle()
            scene.assertAbsent(*rows.toTypedArray())
            scene.focused("Материалы")
            assertEquals(3L, state.selected)
        }
    }

    @Test fun guestTitleMaterialsOpenTheCurrentDiscussionAndRestoreItsRow() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 840, 480) {
            openTitleMaterials()
            scene.click(scene.action("Все обсуждения"))
            awaitLabel("Ответы · 1", clickable = true)
            assertEquals(DesktopPanel.Comments, state.panel)
            scene.assertAbsent("Сохранённые обсуждения", "Все обсуждения", "Рецензии", "Новости", "Видео о тайтле")
            press(Key.Escape)
            assertNull(state.panel)
            scene.focused("Все обсуждения")
            press(Key.Escape)
            scene.focused("Материалы")
            assertEquals(3L, state.selected)
        }
    }

    @Test fun guestReadsPostFromTitleWithoutAuthorControls() = runBlocking(Dispatchers.Swing) {
        posts.guest = true
        posts.written = true
        val state = startOffline(signedIn = false)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 840, 480) {
            openTitleMaterials()
            scene.click(scene.action("Новости"))
            awaitLabel(postHeadline)
            scene.assertAbsent("Написать пост")
            scene.click(scene.action(postHeadline))
            awaitLabel("Свет на набережной")
            scene.assertAbsent("Изменить пост", "Удалить пост", "Написать пост")
            scene.rightClick(scene.visible("Свет на набережной"))
            settle()
            scene.focused(postHeadline)
            press(Key.Escape)
            scene.focused("Новости")
            press(Key.Escape)
            scene.focused("Материалы")
            assertNull(state.panel)
            assertEquals(3L, state.selected)
        }
    }

    @Test fun guestNewsRetainsCategoryOrderAndFocusAfterReadingALongPost() = runBlocking(Dispatchers.Swing) {
        posts.festivalCover = artwork.url(3, wide = true)
        val state = startOffline(signedIn = false)
        withScene(state, 840, 480) {
            openSiteAction("Новости")
            awaitLabel("Открытие фестиваля")
            scene.assertSectionPage("Новости")
            scene.assertAbsent("Рецензии", "Коллекции", "Люди", "Написать пост")
            scene.click(scene.action("Сортировка"))
            awaitLabel("Сначала лучшие", clickable = true)
            scene.click(scene.action("Сначала лучшие"))
            awaitLabel("Сначала лучшие")
            awaitLabel("Открытие фестиваля")
            assertEquals(2, posts.feedReads)
            scene.click(scene.action("Категория"))
            awaitLabel("Статьи")
            scene.click(scene.action("Статьи"))
            awaitLabel(posts.programmeTitle)
            scene.visible("Статьи · Сначала лучшие")
            scene.assertAbsent("Открытие фестиваля")
            assertEquals("articles", posts.lastCategory)
            assertEquals("best", posts.lastOrder)
            scene.click(scene.action(posts.programmeTitle))
            awaitLabel("Показы на набережной")
            assertTrue(SemanticsProperties.Heading in scene.visible("Показы на набережной").config)
            scene.visible("Вход на вечерние сеансы свободный.")
            scene.assertSingleArticleTitle(posts.programmeTitle)
            scene.action("Александра")
            scene.assertAbsent("Написать пост", "Изменить пост", "Удалить пост", "Нравится", "Не нравится")
            capture("news-long")
            repeat(12) { press(Key.PageDown) }
            scene.visible("До встречи на фестивале!")
            scene.readingIcon("Комментарии")
            press(Key.Escape)
            scene.focused(posts.programmeTitle)
            scene.visible("Статьи · Сначала лучшие")
            // Initial page, then one request for each committed change. Back reuses the filtered feed.
            assertEquals(3, posts.feedReads)
            assertTrue(reviews.offsets.isEmpty())
            press(Key.Escape)
            scene.focused("Новости")
        }
    }

    @Test fun newsArticleReadsTheViewersChoiceAndUpdatesTheCountFromTheReply() = runBlocking(Dispatchers.Swing) {
        posts.festivalCover = artwork.url(3, wide = true)
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openSiteAction("Новости")
            awaitLabel("Открытие фестиваля")
            scene.assertSectionPage("Новости")
            scene.assertAbsent("Рецензии", "Коллекции", "Люди", "История маленького города")
            scene.action("Написать пост")
            capture("news-list")
            scene.click(scene.action("Открытие фестиваля"))
            awaitLabel("Не нравится · 5")
            scene.assertSingleArticleTitle("Открытие фестиваля")
            scene.click(scene.action("Мика"))
            awaitLabel("Написать", clickable = true)
            scene.action("Друзья")
            press(Key.Escape)
            awaitLabel("Не нравится · 5", clickable = true)
            scene.click(scene.action("Иллюстрация"))
            settle()
            assertTrue(scene.semanticsOwners.last().rootSemanticsNode.descendants().any {
                it.config.getOrNull(SemanticsProperties.PaneTitle) == "Иллюстрация"
            })
            capture("news-illustration")
            press(Key.Escape)
            assertEquals(true, scene.readingIcon("Не нравится · 5").config.getOrNull(SemanticsProperties.Selected))
            scene.click(scene.readingIcon("Нравится · 12"))
            awaitLabel("Нравится · 13", clickable = true)
            assertEquals(true, scene.readingIcon("Нравится · 13").config.getOrNull(SemanticsProperties.Selected))
            assertEquals(false, scene.readingIcon("Не нравится · 4").config.getOrNull(SemanticsProperties.Selected))
            capture("news-voted")
            press(Key.PageDown)
            scene.visible("В субботу состоится премьера нового фильма студии. После показа режиссёр ответит на вопросы зрителей.")
            capture("news-short")
            scene.click(scene.readingIcon("Комментарии"))
            awaitLabel("В посте мне особенно запомнился разговор на набережной.")
            capture("article-comments")
            press(Key.Escape)
            scene.readingIcon("Нравится · 13")
            press(Key.Escape)
            scene.focused("Открытие фестиваля")
            assertTrue(reviews.offsets.isEmpty())
        }
    }

    @Test fun titleReviewOpensFromMaterialsAndBackReturnsToTheSameReview() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel("Лена")
            scene.visible("Сначала новые")
            scene.collectionTitle("Сортировка")
            scene.assertSectionPage("Рецензии", "Статус рецензий", "Новые", "Старые", "Лучшие")
            scene.click(scene.collectionTitle("Лена"))
            awaitLabel("Нравится · 4")
            val liked = scene.readingIcon("Нравится · 4")
            assertEquals(true, liked.config.getOrNull(SemanticsProperties.Selected))
            scene.click(liked)
            awaitLabel("Нравится · 3", clickable = true)
            assertEquals(false, scene.readingIcon("Нравится · 3").config.getOrNull(SemanticsProperties.Selected))
            capture("review")
            scene.assertSectionPage("Рецензия", "Изменить рецензию", "Удалить рецензию")
            scene.click(scene.readingIcon("Комментарии"))
            awaitLabel("В отзыве мне особенно запомнился разговор на набережной.")
            press(Key.Escape)
            scene.rightClick(scene.readingIcon("Нравится · 3"))
            settle()
            scene.focused("Лена")
            press(Key.Escape)
            scene.focused("Рецензии")
            press(Key.Escape)
            assertEquals(3L, state.selected)
        }
    }

    @Test fun reviewReturnsToTheSamePageAfterVisitingALinkedTitle() = runBlocking(Dispatchers.Swing) {
        reviews.paged = true
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openSiteAction("Рецензии")
            awaitLabel("История 1")
            val list = scene.semanticsOwners.last().rootSemanticsNode.descendants().first {
                SemanticsActions.ScrollBy in it.config && it.descendants().any { row -> "История 1" in row.labels() }
            }
            val scroll = checkNotNull(list.config[SemanticsActions.ScrollBy].action)
            assertTrue(scroll(0f, 20_000f))
            settle()
            scene.assertAbsent("Показать ещё")
            val title = "История маленького города"
            // The interceptor records the offset before Compose receives the new page.
            withTimeout(5_000) {
                val range = list.config[SemanticsProperties.VerticalScrollAxisRange]
                while (true) {
                    settle()
                    if (range.value() < range.maxValue()) {
                        assertTrue(scroll(0f, 20_000f))
                    } else if (scene.semanticsOwners.last().rootSemanticsNode.descendants().any {
                            title in it.labels() && it.isEnabledAction() && !it.boundsInRoot.isEmpty
                        }) break
                    delay(5)
                }
            }
            val row = scene.collectionTitle(title)
            assertEquals(row.size.height.toFloat(), row.boundsInWindow.height, 1f)
            val top = row.boundsInWindow.top
            scene.click(row)
            awaitLabel("Нравится · 4")
            scene.click(scene.collectionTitle("Тихий город"))
            state.awaitLoaded()
            awaitLabel("В планах")
            press(Key.Escape)
            awaitLabel("Нравится · 4")
            press(Key.Escape)
            awaitLabel(title)
            scene.focused(title)
            assertEquals(top, scene.collectionTitle(title).boundsInWindow.top, 1f)
            assertEquals(2, reviews.offsets.size)
        }
    }

    @Test fun reviewsOpenDirectlyAndRetainTheChosenOrderOnReturn() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openSiteAction("Рецензии")
            awaitLabel("История маленького города")
            scene.assertSectionPage("Рецензии")
            scene.assertAbsent("Новости", "Люди", "Коллекции", "Категория", "Написать пост")
            scene.visible("Сначала новые")
            scene.assertAbsent("Статус рецензий", "Новые", "Старые", "Лучшие")
            capture("reviews-list")
            scene.click(scene.collectionTitle("Сортировка"))
            awaitLabel("Сначала лучшие", clickable = true)
            scene.action("Сначала новые")
            scene.action("Сначала старые")
            capture("reviews-sort")
            scene.click(scene.action("Сначала лучшие"))
            awaitLabel("Свет в окнах")
            scene.visible("Сначала лучшие")
            scene.focused("Сортировка")
            scene.assertAbsent("Чужой черновик", "Написать рецензию")
            scene.click(scene.action("Свет в окнах"))
            awaitLabel("Нравится · 4")
            scene.action("Лена")
            scene.collectionTitle("Тихий город")
            scene.assertSingleArticleTitle("Тихий город")
            capture("review-short")
            press(Key.Escape)
            scene.focused("Свет в окнах")
            scene.visible("Сначала лучшие")
            scene.collectionTitle("Сортировка")
            scene.assertAbsent("Новые", "Старые", "Лучшие")
            assertEquals(2, reviews.offsets.size)
            assertEquals(0, posts.feedReads)
            press(Key.Escape)
            scene.focused("Рецензии")
        }
    }

    @Test fun createReviewUsesZeroAndDoesNotDiscardTheDraftOnBack() = runBlocking(Dispatchers.Swing) {
        reviews.enabled = true
        val state = startOffline(signedIn = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel("Написать рецензию")
            scene.click(scene.action("Написать рецензию"))
            awaitLabel("Текст рецензии")
            val body = "Финал перечёркивает всё, ради чего я смотрел этот сериал. Жаль, что история бухты осталась без развязки."
            typeInFocusedField(body)
            assertTrue(runCatching { scene.action("Отправить рецензию") }.isFailure)
            scene.click(scene.action("0"))
            settle()
            scene.click(scene.action("Разрешить комментарии"))
            settle()
            press(Key.Escape)
            scene.click(scene.action("Продолжить"))
            settle()
            capture("review-editor")
            scene.click(scene.action("Отправить рецензию"))
            settle()
            scene.visible("Отправить рецензию на проверку?")
            assertNull(reviews.created)
            scene.click(scene.action("Отправить"))
            awaitLabel("Рецензия отправлена на проверку")
            awaitLabel("Юки")
            scene.assertAbsent("Написать рецензию")
            assertEquals(
                Json.parseToJsonElement("""{"anime_id":3,"text":"$body","rating":{"average":0},"commentable":false}"""),
                Json.parseToJsonElement(checkNotNull(reviews.created)),
            )
        }
    }

    @Test fun profileReviewOpensAnimeReturnsToArticleAndOnlySendsChangedFields() = runBlocking(Dispatchers.Swing) {
        reviews.enabled = true
        reviews.written = true
        reviews.declined = true
        reviews.allowComments = false
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            scene.click(scene.action("Моя страница"))
            awaitLabel("Мои рецензии")
            scene.click(scene.action("Мои рецензии"))
            awaitLabel("Нет опубликованных рецензий")
            scene.visible("Опубликованные")
            scene.assertAbsent("На проверке", "Отклонённые")
            scene.click(scene.collectionTitle("Статус рецензий"))
            awaitLabel("На проверке", clickable = true)
            scene.action("Опубликованные")
            scene.action("Отклонённые")
            capture("review-status-picker")
            scene.click(scene.action("На проверке"))
            awaitLabel("Нет рецензий на проверке")
            scene.visible("На проверке")
            scene.focused("Статус рецензий")
            scene.click(scene.collectionTitle("Статус рецензий"))
            awaitLabel("Отклонённые", clickable = true)
            scene.click(scene.action("Отклонённые"))
            val preview = "Тихий город раскрывается медленно. Каждый вечер здесь важнее громких событий."
            awaitLabel(preview)
            scene.visible("Отклонённые")
            capture("review-status")
            scene.click(scene.action(preview))
            awaitLabel("Комментарий модератора")
            scene.visible("Пожалуйста, уточните финальный абзац перед публикацией.")
            scene.assertAbsent("Комментарии", "Нравится", "Не нравится")
            capture("review-moderation")
            scene.click(scene.collectionTitle("Тихий город"))
            state.awaitLoaded()
            awaitLabel("В планах")
            assertEquals(3L, state.selected)
            press(Key.Escape)
            awaitLabel("Комментарий модератора")
            scene.click(scene.readingIcon("Изменить рецензию"))
            awaitLabel("Текст рецензии")
            scene.click(scene.action("9"))
            settle()
            scene.click(scene.action("Сохранить"))
            settle()
            scene.visible("Сохранить изменения в рецензии?")
            scene.assertAbsent("После изменения текста исходное форматирование не сохранится.")
            scene.click(scene.action("Сохранить"))
            awaitLabel("Изменения сохранены")
            assertEquals("""{"rating":{"average":9}}""", reviews.patch)
            awaitLabel(preview)
            scene.click(scene.action(preview))
            awaitLabel("Удалить рецензию")
            scene.click(scene.readingIcon("Удалить рецензию"))
            settle()
            press(Key.Escape)
            assertTrue(!reviews.deleted)
            scene.click(scene.action("Удалить рецензию"))
            settle()
            scene.click(scene.action("Удалить"))
            awaitLabel("Рецензия удалена")
            awaitLabel("Нет отклонённых рецензий")
            assertTrue(reviews.deleted)
        }
    }

    @Test fun deletingReviewFromAnimeAlsoClosesTheDeletedArticleBackInProfile() = runBlocking(Dispatchers.Swing) {
        reviews.enabled = true
        reviews.written = true
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            scene.click(scene.action("Моя страница"))
            awaitLabel("Мои рецензии")
            scene.click(scene.action("Мои рецензии"))
            awaitLabel("Нет опубликованных рецензий")
            scene.click(scene.collectionTitle("Статус рецензий"))
            awaitLabel("На проверке", clickable = true)
            scene.click(scene.action("На проверке"))
            val preview = "Тихий город раскрывается медленно. Каждый вечер здесь важнее громких событий."
            awaitLabel(preview)
            scene.click(scene.action(preview))
            awaitLabel("Изменить рецензию")
            scene.click(scene.collectionTitle("Тихий город"))
            state.awaitLoaded()
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel(preview)
            scene.click(scene.action(preview))
            awaitLabel("Удалить рецензию")
            scene.click(scene.action("Удалить рецензию"))
            settle()
            scene.click(scene.action("Удалить"))
            awaitLabel("Рецензия удалена")
            awaitLabel("У этого аниме пока нет рецензий")
            press(Key.Escape)
            press(Key.Escape)
            press(Key.Escape)
            awaitLabel("Нет рецензий на проверке")
            scene.assertAbsent("Удалить рецензию", "Повторить", preview)
            assertTrue(reviews.deleted)
            assertEquals(2, reviews.articleReads)
        }
    }

    @Test fun reviewEditorPreservesLongFormattedDraftAndWaitsForExplicitRetry() = runBlocking(Dispatchers.Swing) {
        reviews.enabled = true
        reviews.written = true
        reviews.failNextEdit = true
        val state = startOffline(signedIn = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 840, 480) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel("Юки")
            scene.click(scene.action("Юки"))
            awaitLabel("Изменить рецензию")
            scene.click(scene.action("Изменить рецензию"))
            awaitLabel("Текст рецензии")
            val body = (1..55).joinToString("\n\n") { "Глава $it. Здесь начинается история приморского города и его жителей." }
            typeInFocusedField(body)
            val warning = "После изменения текста исходное форматирование не сохранится."
            scene.visible(warning)
            capture("review-long-editor")
            press(Key.Enter, ctrl = true)
            scene.visible("Сохранить изменения в рецензии?")
            scene.visible(warning)
            scene.click(scene.action("Сохранить"))
            awaitLabel("Не удалось сохранить рецензию. Попробуйте ещё раз.")
            assertEquals(1, reviews.edits)
            scene.rightClick(scene.action("Отмена"))
            settle()
            scene.visible(warning)
            scene.click(scene.action("Сохранить"))
            settle()
            scene.click(scene.action("Сохранить"))
            awaitLabel("Изменения сохранены")
            assertEquals(2, reviews.edits)
            assertEquals(
                kotlinx.serialization.json.buildJsonObject { put("text", kotlinx.serialization.json.JsonPrimitive(body)) },
                Json.parseToJsonElement(checkNotNull(reviews.patch)),
            )
        }
    }

    @Test fun reviewEditorAndTokenAreDiscardedAfterAccountChange() = runBlocking(Dispatchers.Swing) {
        reviews.enabled = true
        val state = startOffline(signedIn = true)
        val oldSession = checkNotNull(state.reviewSession())
        state.open(3)
        state.awaitLoaded()
        withScene(state, 840, 480) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel("Написать рецензию")
            scene.click(scene.action("Написать рецензию"))
            awaitLabel("Текст рецензии")
            typeInFocusedField("Личный черновик")
            state.logout()
            state.awaitLoaded()
            settle()
            scene.assertAbsent("Текст рецензии", "Личный черновик", "Написать рецензию")
            val error = runCatching { oldSession.getAnimeReviewPage(3) }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertNull(reviews.created)
        }
    }

    @Test fun guestCanPageThroughALongReviewWithoutVoteActions() = runBlocking(Dispatchers.Swing) {
        longReview = true
        val state = startOffline(signedIn = false)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 840, 480) {
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel("Лена")
            scene.click(scene.action("Лена"))
            awaitLabel("Впечатления от фильма")
            assertTrue(SemanticsProperties.Heading in scene.visible("Впечатления от фильма").config)
            capture("review-long-start")
            val bottom = "Последний кадр"
            assertTrue(runCatching { scene.visible(bottom) }.isFailure)
            repeat(10) { press(Key.PageDown) }
            scene.visible(bottom)
            for (counter in listOf("Нравится · 4", "Не нравится · 2")) {
                assertTrue(SemanticsActions.OnClick !in scene.visible(counter).config)
            }
            capture("review-long")
            repeat(10) { press(Key.PageUp) }
            scene.visible("Впечатления от фильма")
            press(Key.Escape)
            scene.action("Лена")
            press(Key.Escape)
            scene.focused("Рецензии")
            press(Key.Escape)
            scene.focused("Материалы")
            assertEquals(3L, state.selected)
        }
    }

    @Test fun titleVideoReturnsToMaterialsThenToTheSameTitle() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Видео о тайтле"))
            awaitLabel("Первый взгляд")
            scene.rightClick(scene.action("Первый взгляд"))
            settle()
            scene.focused("Видео о тайтле")
            press(Key.Escape)
            scene.focused("Материалы")
            assertEquals(3L, state.selected)
            scene.action("Статус просмотра")
        }
    }

    @Test fun backDuringTabAnimationKeepsTheCatalogAndItsKeyboardEntry() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Загрузки"))
            frame()
            frame()
            assertEquals(BrowseSection.Downloads, state.section)
            press(Key.Escape)
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Catalog, state.section)
            scene.focused("Каталог")
            press(Key.DirectionDown)
            scene.focused(titles.first())
        }
    }

    @Test fun browseDragsFollowTheToolbarOrderWithoutOpeningCardsOrWrapping() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            val card = scene.action(titles[2]).boundsInWindow.center
            drag(card, Offset(160f, 0f))
            drag(card, Offset(-20f, 0f))
            assertEquals(BrowseSection.Catalog, state.section)
            assertNull(state.selected)
            drag(card, Offset(-160f, 4f))
            assertEquals(BrowseSection.History, state.section)
            assertNull(state.selected)
            scene.focused("История")
            val center = Offset(480f, 300f)
            drag(center, Offset(-160f, 0f))
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Schedule, state.section)
            press(Key.F, ctrl = true)
            assertNull(state.panel)
            drag(center, Offset(-160f, 0f))
            scene.focused("Загрузки")
            drag(center, Offset(-160f, 0f))
            assertEquals(BrowseSection.Downloads, state.section)
            drag(center, Offset(160f, 0f))
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Schedule, state.section)
            scene.focused("График")
        }
    }

    @Test fun guestGridArrowsKeepTheSecondRowAcrossCatalogAndHistory() = runBlocking(Dispatchers.Swing) {
        val catalog = offlineCatalog()
        val rows = catalog.search("", BrowseFilters(), 0, null).value
        val shelf = DesktopShelf(temporary.newFolder())
        rows.forEachIndexed { index, anime ->
            shelf.save(0, DesktopProgress(anime, 100L + index, "1", "Studio", 510_000, 1_440_000, index + 1L))
        }
        val state = DesktopState(
            this, catalog, shelf, DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        state.preferences.save(state.preferences.current.copy(showContinue = false))
        state.start()
        state.awaitLoaded()
        withScene(state, 960, 780) {
            settle()
            val columns = state.grid.layoutInfo.maxSpan
            val outgoing = state.items[2 * columns - 1].title
            assertTrue(scene.action(outgoing).config[SemanticsActions.RequestFocus].action!!.invoke())
            settle()
            press(Key.DirectionRight)
            withTimeout(5_000) {
                while (state.historyLoading || state.historyFiltering) { settle(); delay(5) }
            }
            settle()
            assertEquals(BrowseSection.History, state.section)
            scene.focused(state.items[columns].title)
            press(Key.DirectionLeft)
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Catalog, state.section)
            scene.focused(outgoing)
        }
    }

    @Test fun returningFromDetailsFindsTheOpenedPosterOutsideTheNewViewport() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.preferences.save(state.preferences.current.copy(showContinue = false))
        withScene(state, 760, 500) {
            settle()
            val opened = state.items.first()
            press(Key.DirectionDown)
            scene.focused(opened.title)
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            assertEquals(opened.id, state.selected)
            state.preferences.save(state.preferences.current.copy(posterCardSize = PosterCardSize.Large))
            state.grid.requestScrollToItem(state.items.lastIndex)
            settle()
            assertTrue(state.grid.firstVisibleItemIndex > 0)
            press(Key.Escape)
            settle()
            assertNull(state.selected)
            scene.focused(opened.title)
            press(Key.DirectionRight)
            scene.focused(state.items[1].title)
        }
    }

    @Test fun browseArrowsSwitchSectionsOnlyAtTheEndsOfRows() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 1280, 780) {
            settle()
            val columns = state.grid.layoutInfo.visibleItemsInfo.count { it.row == 0 }
            assertTrue(columns > 3)
            press(Key.DirectionDown)
            for (index in 0 until columns) {
                scene.focused(titles[index])
                press(Key.DirectionRight)
            }
            assertEquals(BrowseSection.History, state.section)
            scene.focused("Открыть каталог")
            press(Key.DirectionUp)
            scene.focused("История")
            press(Key.DirectionDown)
            scene.focused("Открыть каталог")
            press(Key.DirectionRight)
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Schedule, state.section)
            press(Key.DirectionDown)
            press(Key.DirectionDown)
            // Three titles in the fixture leave an incomplete last row.
            repeat(2) { press(Key.DirectionRight) }
            scene.focused(titles[2])
            press(Key.DirectionRight)
            scene.focused("Загрузки")
            press(Key.DirectionDown)
            scene.focused("Обновить список")
            press(Key.DirectionLeft)
            state.awaitLoaded()
            settle()
            scene.focused("График")
            press(Key.DirectionDown)
            press(Key.DirectionLeft)
            scene.focused("История")
        }
    }

    @Test fun guestMenuRestoresHistoryAndRetriesRandomOnlyOnRequest() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.select(BrowseSection.History)
        withScene(state, 840, 480) {
            settle()
            scene.click(scene.action("Меню"))
            capture("site-menu")
            scene.assertAbsent("Открыть файл", "Обновить каталог", "Библиотека")
            scene.action("Обновить историю")
            for (action in SiteMenuAction.entries) {
                scene.collectionTitle(russianText(action.labelResource()))
            }
            for (mode in listOf(CatalogTarget.Ongoing, CatalogTarget.Announcements, CatalogTarget.Top)) {
                val label = russianText(checkNotNull(mode.siteAction).labelResource())
                chooseMenuItem(label)
                state.awaitLoaded()
                settle()
                assertEquals(mode, state.list)
                assertEquals(BrowseSection.Catalog, state.section)
                scene.assertMainPage(label)
                scene.assertAbsent("Аниме")
                val refresh = scene.action("Обновить").boundsInRoot
                val menu = scene.action("Меню").boundsInRoot
                assertEquals(menu.center.y, refresh.center.y, 1f)
                assertTrue(refresh.right <= menu.left)
                press(Key.Escape)
                assertEquals(BrowseSection.History, state.section)
                assertEquals(DesktopPanel.Shortcuts, state.panel)
                scene.focused(label)
            }
            chooseMenuItem("Случайное")
            awaitLabel(russianText(R.string.site_menu_random_failed))
            assertEquals(1, randomRequests)
            scene.click(scene.action("Повторить"))
            awaitLabel("Серии", clickable = true)
            assertEquals(1L, state.selected)
            press(Key.Escape)
            scene.focused("Случайное")
            press(Key.Escape)
            assertEquals(2, randomRequests)
            assertNull(state.panel)
            assertEquals(BrowseSection.History, state.section)
            assertNull(state.profile)
        }
    }

    @Test fun recommendationsKeepPosterSizingFocusAndSeparateSourcesOnRefresh() = runBlocking(Dispatchers.Swing) {
        val catalog = offlineCatalog()
        val recent = catalog.search("", BrowseFilters(), 0, null).value.first()
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(0, DesktopProgress(recent, 102, "2", "Студия|Ветер", 510_000, 1_400_000, 1))
        val state = DesktopState(
            this, catalog, shelf, DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        withScene(state, 960, 540) {
            settle()
            val normal = scene.action(titles[1]).boundsInRoot.width
            scene.click(scene.action("Меню"))
            settle()
            scene.click(scene.action("Рекомендации"))
            awaitLabel(titles[1], clickable = true)
            scene.assertMainPage("Рекомендации")
            val session = checkNotNull(state.recommendations)
            assertEquals(normal, scene.action(titles[1]).boundsInRoot.width, 1f)
            state.preferences.save(state.preferences.current.copy(posterCardSize = PosterCardSize.Compact))
            settle()
            assertTrue(scene.action(titles[1]).boundsInRoot.width < normal)
            state.preferences.save(state.preferences.current.copy(posterCardSize = PosterCardSize.Large))
            settle()
            assertTrue(scene.action(titles[1]).boundsInRoot.width > normal)
            state.preferences.save(state.preferences.current.copy(posterCardSize = PosterCardSize.Standard))
            capture("recommendations")
            scene.assertAbsent(titles[3])
            scene.click(scene.action("Похожие"))
            awaitLabel(titles[3], clickable = true)
            assertTrue(session.similar)
            scene.click(scene.action(titles[1]))
            state.awaitLoaded()
            settle()
            assertEquals(2L, state.selected)
            press(Key.Escape)
            awaitLabel(titles[1], clickable = true)
            assertTrue(session === state.recommendations && session.similar)
            scene.focused(titles[1])
            press(Key.DirectionRight)
            scene.focused(titles[2])
            press(Key.DirectionUp)
            scene.focused("Обновить")
            press(Key.DirectionDown)
            scene.focused(titles[1])
            scene.click(scene.action("Выбор сайта"))
            awaitDismissal(titles[3])
            assertTrue(!session.similar)
            scene.action(titles[2])
            scene.click(scene.action("Обновить"))
            awaitLabel(titles[3], clickable = true)
            scene.assertAbsent(titles[2])
            scene.click(scene.action("Похожие"))
            awaitLabel(titles[2], clickable = true)
            assertTrue(session.similar)

            val previous = session.pages
            assertEquals(2, previous.size)
            state.saveSettings(state.preferences.current.copy(
                contentLanguage = ContentLanguage.English, uiLanguagePreference = UiLanguagePreference.Russian,
            ))
            settle()
            awaitLabel(titles[2], clickable = true)
            assertTrue(session.pages !== previous)
            assertTrue(session.similar)
            assertFalse(session.pages.containsKey(null))
            scene.click(scene.action("Выбор сайта"))
            awaitLabel(titles[3], clickable = true)
            assertEquals(2, session.pages.size)
        }
    }

    @Test fun arrowsStayInRecommendationsUntilBackIsPressed() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            scene.click(scene.action("Меню"))
            settle()
            scene.assertAbsent("Новые серии", "Библиотека", "Избранное", "Открыть файл", "Продолжить")
            scene.action("Обновить каталог")
            scene.focused("Главная")
            press(Key.DirectionDown)
            scene.focused("Рекомендации")
            press(Key.DirectionDown)
            scene.focused("Онгоинги")
            press(Key.DirectionUp)
            scene.focused("Рекомендации")
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            assertEquals(CatalogTarget.Recommendations, state.list)
            awaitLabel(titles[1], clickable = true)
            scene.assertMainPage("Рекомендации")
            scene.focused("Каталог")
            press(Key.F, ctrl = true)
            assertNull(state.panel)
            press(Key.DirectionDown)
            scene.focused(titles[1])
            press(Key.DirectionRight)
            scene.focused(titles[2])
            press(Key.DirectionRight)
            scene.focused(titles[2])
            press(Key.DirectionLeft)
            press(Key.DirectionLeft)
            scene.focused(titles[1])
            assertEquals(CatalogTarget.Recommendations, state.list)
            press(Key.Escape)
            assertEquals(CatalogTarget.All, state.list)
            assertEquals(DesktopPanel.Shortcuts, state.panel)
            scene.focused("Рекомендации")
            press(Key.Escape)
            scene.focused("Каталог")
        }
    }

    @Test fun hidingAndRestoringContinueKeepsViewingHistory() = runBlocking(Dispatchers.Swing) {
        val catalog = offlineCatalog()
        val anime = catalog.search("", BrowseFilters(), 0, null).value.first()
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(0, DesktopProgress(anime, 102, "2", "Студия|Ветер", 510_000, 1_400_000, 1))
        val state = DesktopState(
            this, catalog, shelf, DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        withScene(state, 1280, 900) {
            settle()
            scene.click(scene.action("Скрыть из «Продолжить»"))
            awaitDismissal("Продолжить воспроизведение")
            assertTrue(state.history.isNotEmpty())
            scene.click(scene.action("Настройки"))
            val undo = "Вернуть последний тайтл в «Продолжить»"
            awaitLabel(undo, clickable = true)
            scene.click(scene.action(undo))
            awaitDismissal(undo)
            press(Key.Escape)
            awaitLabel("Продолжить воспроизведение")
        }
    }

    @Test fun keyboardSurvivesGridReflowAndRemovingTheFocusedResumeRow() = runBlocking(Dispatchers.Swing) {
        val catalog = offlineCatalog()
        val anime = catalog.search("", BrowseFilters(), 0, null).value.first()
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(0, DesktopProgress(anime, 102, "2", "Студия|Ветер", 510_000, 1_400_000, 1))
        val state = DesktopState(
            this, catalog, shelf, DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        val density = mutableStateOf(Density(1f))
        val scene = ImageComposeScene(1280, 780, Density(1f), coroutineContext = coroutineContext) {
            CompositionLocalProvider(LocalDesktopPoster provides artwork::load, LocalDensity provides density.value) {
                DesktopContent(state)
            }
        }
        AutoCloseable { scene.close() }.use {
            with(RenderSession(scene, 1280, 780)) {
                settle()
                press(Key.DirectionDown)
                scene.focused("Продолжить воспроизведение")
                state.preferences.save(state.preferences.current.copy(showContinue = false))
                settle()
                scene.focused(titles.first())
                press(Key.DirectionRight)
                scene.focused(titles[1])
                density.value = Density(1.5f)
                state.preferences.save(state.preferences.current.copy(posterCardSize = PosterCardSize.Large))
                settle()
                scene.focused(titles[1])
                press(Key.DirectionLeft)
                scene.focused(titles.first())
                press(Key.F, ctrl = true)
                assertEquals(DesktopPanel.Search, state.panel)
            }
        }
    }

    @Test fun firstCatalogFailureHasAnExplanationAndRetriesInPlace() = runBlocking(Dispatchers.Swing) {
        val offline = java.util.concurrent.atomic.AtomicBoolean(true)
        val catalog = offlineCatalog {
            if (offline.get()) throw java.io.IOException("Connection reset")
        }
        val state = DesktopState(
            this, catalog, DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        withTimeout(5_000) { while (state.loading) delay(5) }
        assertTrue(state.items.isEmpty() && state.error != null)
        withScene(state, 960, 540) {
            settle()
            scene.visible("Не удалось загрузить каталог")
            scene.assertAbsent("Каталог пуст", titles.first())
            offline.set(false)
            scene.click(scene.action("Повторить"))
            state.awaitLoaded()
            settle()
            scene.action(titles.first())
            scene.assertAbsent("Не удалось загрузить каталог", "Повторить")
        }
    }

    @Test fun libraryTransferOpensFromActionsAndBackKeepsTheActiveList() = runBlocking(Dispatchers.Swing) {
        val state = DesktopState(
            this, offlineCatalog(library = true), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        assertNull(state.libraryTransferAccess())
        state.login(UserProfile(42, "Юки", ""), "offline-session", remember = false)
        state.awaitLoaded()
        withScene(state, 1100, 720) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            press(Key.DirectionRight)
            state.awaitLoaded()
            settle()
            val section = state.library.section
            val grid = state.grid
            scene.click(scene.action("Действия библиотеки"))
            awaitLabel("Импорт и экспорт списков", clickable = true)
            scene.click(scene.action("Импорт и экспорт списков"))
            awaitLabel(russianText(R.string.library_import), clickable = true)
            press(Key.Escape)
            awaitDismissal(russianText(R.string.library_import))
            assertEquals(section, state.library.section)
            assertTrue(state.grid === grid)
            scene.assertMainPage("Библиотека")
        }
    }

    @Test fun libraryScrollsBehindTheWindowControlsAndTabsTogether() = runBlocking(Dispatchers.Swing) {
        val state = DesktopState(
            this, offlineCatalog(library = true), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.login(UserProfile(42, "Юки", ""), "offline-session", remember = false)
        state.awaitLoaded()
        withScene(state, 400, 480) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            val tabs = listOf("Закрыть окно", "Каталог", "Все")
            val positions = tabs.associateWith { scene.action(it).boundsInRoot }
            assertTrue(scene.action(titles.first()).boundsInRoot.top >= positions.getValue("Все").bottom)
            val before = ImageIO.read(capture("library-before-scroll"))
            assertTrue(state.grid.dispatchRawDelta(217f) > 200f)
            val after = ImageIO.read(capture("library-overlay"))
            for ((label, bounds) in positions) {
                assertEquals(bounds, scene.action(label).boundsInRoot)
                val y = bounds.center.y.toInt()
                val visible = (0 until after.width).count { before.getRGB(it, y) != after.getRGB(it, y) }
                assertTrue("No posters behind $label, changed pixels: $visible", visible > 24)
            }
        }
    }

    @Test fun sharedLibraryRestoresTheGridAfterATitleAndKeepsSwipesInsideItsTabs() = runBlocking(Dispatchers.Swing) {
        val shelf = DesktopShelf(temporary.newFolder())
        val state = DesktopState(
            this, offlineCatalog(library = true), shelf, DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.login(UserProfile(42, "Юки", ""), "offline-session", remember = false)
        state.awaitLoaded()
        withScene(state, 1100, 620) {
            settle()
            scene.click(scene.action("Профиль"))
            settle()
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            scene.assertMainPage("Библиотека")
            scene.focused("Все")
            assertEquals(5, state.items.size)
            capture("library")
            press(Key.DirectionRight)
            scene.focused("Смотрю")
            assertEquals(1L, state.items.single().id)
            press(Key.DirectionDown)
            scene.focused(titles[0])
            press(Key.DirectionRight)
            scene.focused(titles[1])
            // The badges on the focused card have the same labels as the tabs.
            fun selectedTab(label: String) = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
                .single { label in it.labels() && SemanticsProperties.Selected in it.config && it.isEnabledAction() }
                .config[SemanticsProperties.Selected]
            assertTrue(selectedTab("В планах"))
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            assertEquals(2L, state.selected)
            press(Key.Escape)
            scene.focused(titles[1])
            drag(scene.action(titles[1]).boundsInWindow.center, Offset(-120f, 0f))
            assertTrue(selectedTab("Любимые"))
            assertEquals(CatalogTarget.Library, state.list)
            scene.click(scene.action("Действия библиотеки"))
            settle()
            scene.click(scene.action("Настройки библиотеки"))
            capture("library-options")
            scene.click(scene.action("Сортировка"))
            settle()
            scene.click(scene.action("Год"))
            settle()
            scene.click(scene.action("Запоминать открытую вкладку"))
            settle()
            scene.click(scene.action("Применить"))
            settle()
            assertEquals("Year", state.library.settings.sort.name)
            assertTrue(state.library.settings.reopenLastSection)
            press(Key.Escape)
            scene.focused("Библиотека")
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            scene.focused("Любимые")
            assertEquals(listOf(2L), state.items.map { it.id })
        }
        withTimeout(5_000) {
            while (shelf.librarySelection(42) != state.library) delay(5)
        }
        assertTrue(!shelf.librarySelection(7).settings.reopenLastSection)
    }

    @Test fun wideScheduleScopesKeepKeyboardAndDragsInsideTheStripUntilTheEdge() = runBlocking(Dispatchers.Swing) {
        // Hold the initial account request so the input checks really exercise a cold list.
        val release = java.util.concurrent.CountDownLatch(1)
        beforeLists = { check(release.await(10, java.util.concurrent.TimeUnit.SECONDS)) }
        val state = startOffline(signedIn = true)
        state.select(BrowseSection.Schedule)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            settle()
            try {
                scene.assertAbsent("Выбрать раздел графика", "Из библиотеки")
                scene.action("Моя неделя")
            } finally {
                release.countDown()
            }
            awaitLabel("Из библиотеки", clickable = true)
            val tabs = ScheduleScope.entries.map { scene.action(russianText(it.label)) }
            assertTrue(tabs.all { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab })
            assertTrue(tabs.zipWithNext().all { (a, b) -> a.boundsInRoot.right < b.boundsInRoot.left })
            assertTrue(tabs.first().boundsInRoot.left > scene.action("Следующий день").boundsInRoot.right)
            assertTrue(tabs.last().boundsInRoot.right < scene.action("Обновить расписание").boundsInRoot.left)
            capture("schedule-scopes")

            assertTrue(checkNotNull(tabs.first().config[SemanticsActions.RequestFocus].action)())
            press(Key.Tab)
            scene.focused("Из библиотеки")
            assertEquals(ScheduleScope.All, state.scheduleScope)
            press(Key.DirectionRight)
            scene.focused("Моя неделя")
            state.awaitLoaded()
            settle()
            scene.focused("Моя неделя")
            assertTrue(scene.action("Моя неделя").config[SemanticsProperties.Selected])
            press(Key.DirectionLeft)
            scene.focused("Из библиотеки")
            assertEquals(ScheduleScope.Library, state.scheduleScope)
            press(Key.DirectionDown)
            scene.focused(titles[1])
            press(Key.DirectionUp)
            scene.focused("Выбрать день")

            scene.click(scene.action("Все"))
            settle()
            assertEquals(ScheduleScope.All, state.scheduleScope)
            drag(scene.action("Из библиотеки").boundsInWindow.center, Offset(-120f, 0f))
            assertEquals(ScheduleScope.Library, state.scheduleScope)
            assertEquals(BrowseSection.Schedule, state.section)
            assertTrue(checkNotNull(scene.action("Моя неделя").config[SemanticsActions.RequestFocus].action)())
            press(Key.DirectionRight)
            scene.focused("Обновить расписание")
            press(Key.DirectionRight)
            assertEquals(BrowseSection.Downloads, state.section)
        }
    }

    @Test fun wideGuestScheduleSkipsTheLibraryAndReentersTheEmptyWeek() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.select(BrowseSection.Schedule)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            settle()
            scene.assertAbsent("Выбрать раздел графика", "Из библиотеки")
            scene.click(scene.action("Моя неделя"))
            settle()
            assertEquals(ScheduleScope.MyWeek, state.scheduleScope)
            assertNull(state.scheduleDay)
            scene.click(scene.action("Показать все"))
            settle()
            assertEquals(ScheduleScope.All, state.scheduleScope)
            scene.assertAbsent("Показать все")
            scene.click(scene.action("Моя неделя"))
            settle()
            assertTrue(checkNotNull(scene.action("Моя неделя").config[SemanticsActions.RequestFocus].action)())
            press(Key.DirectionUp)
            scene.focused("График")
            press(Key.DirectionDown)
            scene.focused("Моя неделя")
            press(Key.DirectionLeft)
            scene.focused("Все")
            assertEquals(ScheduleScope.All, state.scheduleScope)
            assertEquals(BrowseSection.Schedule, state.section)
        }
    }

    @Test fun scheduleKeyboardAndDaySelectionKeepTheRightTitles() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        state.select(BrowseSection.Schedule)
        state.awaitLoaded()
        withScene(state, 760, 540) {
            settle()
            withTimeout(5_000) { while (state.scheduleMarks == null) { settle(); delay(5) } }
            assertEquals(setOf(2L), state.viewerMarks.keys)
            scene.focused("График")
            scene.action("Все", "Выбрать раздел графика")
            scene.assertAbsent("Новые серии")
            scene.action("Обновить расписание")
            assertEquals(listOf(1L, 2L, 3L), state.items.map { it.id })
            scene.action(titles.first(), "13:30")
            capture("schedule")
            press(Key.DirectionDown)
            press(Key.DirectionDown)
            scene.focused(titles.first())
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            assertEquals(1L, state.selected)
            // The individual title now reports a mark not in the original bulk result.
            withTimeout(5_000) { while (1L !in state.viewerMarks) { settle(); delay(5) } }
            press(Key.Escape)
            scene.focused(titles.first())
            scene.click(scene.action("Следующий день"))
            settle()
            assertEquals(listOf(4L, 5L, 6L, 7L), state.items.map { it.id })
            scene.action(titles[3], "16:30")
            scene.assertAbsent(titles.first())
            scene.click(scene.action("Предыдущий день"))
            settle()
            scene.action(titles.first(), "13:30")
            scene.click(scene.action("Выбрать раздел графика"))
            settle()
            scene.click(scene.action("Из библиотеки"))
            settle()
            state.awaitLoaded()
            settle()
            assertEquals(ScheduleScope.Library, state.scheduleScope)
            assertEquals(listOf(1L, 2L), state.items.map { it.id })
            // A deliberate refresh sees the newer site index, including removals.
            scene.click(scene.action("Обновить расписание"))
            state.awaitLoaded()
            settle()
            assertEquals(listOf(2L), state.items.map { it.id })
            scene.action(titles[1], "14:30")
            scene.click(scene.action("Выбрать раздел графика"))
            settle()
            scene.click(scene.action("Моя неделя"))
            settle()
            assertEquals(ScheduleScope.MyWeek, state.scheduleScope)
            assertEquals(listOf(2L), state.items.map { it.id })
            scene.click(scene.action("Выбрать раздел графика"))
            settle()
            scene.click(scene.action("Все"))
            settle()
            assertEquals(listOf(1L, 2L, 3L), state.items.map { it.id })
        }
    }

    @Test fun guestWeekKeepsBothBroadcastsAndFocusOnTheChosenEpisode() = runBlocking(Dispatchers.Swing) {
        sameDayBroadcasts = true
        val catalog = offlineCatalog()
        val shelf = DesktopShelf(temporary.newFolder())
        val anime = catalog.search("", BrowseFilters(), 0, null).value[1]
        shelf.save(0, DesktopProgress(anime, 101, "1", "Студия|Ветер", 510_000, 1_400_000, 1))
        val state = DesktopState(
            this, catalog, shelf, DesktopPlayback(), DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.select(BrowseSection.Schedule)
        state.awaitLoaded()
        withScene(state, 760, 540) {
            settle()
            scene.click(scene.action("Выбрать раздел графика"))
            settle()
            scene.assertAbsent("Из библиотеки")
            scene.click(scene.action("Моя неделя"))
            capture("schedule-week")
            scene.action(anime.title, "09:15")
            val second = scene.action(anime.title, "14:30")
            assertEquals(listOf(2, 3), state.scheduleDay?.items?.map { it.number })
            scene.click(second)
            state.awaitLoaded()
            settle()
            assertEquals(anime.id, state.selected)
            press(Key.Escape)
            assertEquals(ScheduleScope.MyWeek, state.scheduleScope)
            scene.focused("14:30")
            press(Key.DirectionLeft)
            scene.focused("09:15")
        }
    }

    @Test fun keyboardNavigatesFromStartupThroughDetailsDownloadsAndSettings() = runBlocking(Dispatchers.Swing) {
        val state = DesktopState(
            this, offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        withScene(state, 1280, 780) {
            settle()
            state.start()
            state.awaitLoaded()
            val frame = ImageIO.read(capture("no-resume"))
            scene.focused("Каталог")
            val search = scene.action("Поиск")
            val shortcuts = scene.action("Меню")
            assertEquals(
                "Quick actions belong in the toolbar", search.boundsInRoot.center.y, shortcuts.boundsInRoot.center.y, 1f,
            )
            // Sample the sky between the rating badges and the title gradient, as in the Android audit.
            titles.take(8).forEach { title ->
                val card = scene.action(title).boundsInRoot
                val x = card.left.toInt() + 20
                val y = card.top.toInt() + 40
                assertTrue("Missing poster for $title", (y until y + 32).map { frame.getRGB(x, it) }.distinct().size > 4)
            }

            press(Key.DirectionDown)
            scene.focused(titles[0])
            press(Key.DirectionRight)
            scene.focused(titles[1])
            press(Key.DirectionLeft)
            scene.focused(titles[0])
            press(Key.DirectionRight)
            press(Key.Enter)
            state.awaitLoaded()
            settle()
            assertEquals(2L, state.details?.info?.id)
            scene.visible(titles[1])
            scene.action("Серии")
            press(Key.Escape)
            assertNull(state.selected)
            scene.focused(titles[1])

            press(Key.DirectionUp)
            scene.focused("Каталог")
            press(Key.Tab)
            scene.focused("История")
            press(Key.DirectionRight)
            scene.focused("График")
            press(Key.DirectionRight)
            scene.focused("Загрузки")
            press(Key.Enter)
            assertEquals(BrowseSection.Downloads, state.section)
            scene.focused("Загрузки")
            scene.visible("Скачанных серий пока нет")
            scene.assertAbsent("Открыть файл")
            capture("downloads")
            press(Key.DirectionDown)
            scene.focused("Обновить список")
            press(Key.DirectionUp)
            scene.focused("Загрузки")

            press(Key.DirectionRight)
            scene.focused("Меню")
            press(Key.Enter)
            scene.action("Анонсы")
            scene.assertAbsent("Обновить каталог")
            press(Key.Escape)
            press(Key.DirectionRight)
            scene.focused("Настройки")
            press(Key.Enter)
            assertEquals(DesktopPanel.Settings, state.panel)
            scene.action("Тема оформления", "Классическая")
            press(Key.F, ctrl = true)
            assertEquals(DesktopPanel.Settings, state.panel)
            press(Key.Escape)
            assertNull(state.panel)
            assertEquals(BrowseSection.Downloads, state.section)
            press(Key.F, ctrl = true)
            assertNull(state.panel)
            scene.rightClick(scene.action("Обновить список"))
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Catalog, state.section)
            scene.focused("Каталог")
            press(Key.F, ctrl = true)
            assertEquals(DesktopPanel.Search, state.panel)
            assertTrue("Search should focus the input field",
                scene.focusedNodes().any { SemanticsActions.SetText in it.config })
            press(Key.Escape)
            assertNull(state.panel)
            scene.rightClick(scene.action("Закрыть окно"))
            settle()
            assertEquals(BrowseSection.Catalog, state.section)
        }
    }

    @Test fun catalogScrollsBehindFixedToolbarWithoutCoveringFocusedRows() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            val tab = scene.action("Каталог").boundsInRoot
            val first = scene.action(titles.first()).boundsInRoot
            assertTrue(first.top >= tab.bottom)
            val before = ImageIO.read(capture("catalog-before-scroll"))
            assertTrue(state.grid.dispatchRawDelta(126f) > 100f)
            val scrolled = ImageIO.read(capture("catalog-overlay"))
            assertEquals(tab, scene.action("Каталог").boundsInRoot)
            val y = tab.center.y.toInt()
            val changes = (0 until scrolled.width).count { before.getRGB(it, y) != scrolled.getRGB(it, y) }
            assertTrue("Posters must be visible between toolbar buttons, changed pixels: $changes", changes > 120)
            press(Key.DirectionDown)
            scene.focused(titles.first())
            assertTrue(scene.action(titles.first()).boundsInRoot.top >= tab.bottom)
            state.grid.dispatchRawDelta(10000f)
            settle()
            assertTrue(scene.action(titles.last()).boundsInRoot.bottom <= 540f)
        }
    }

    @Test fun catalogPaginatesFromWheelAndKeyboardAndRetriesOnlyOnRequest() = runBlocking(Dispatchers.Swing) {
        val offsets = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val page = CatalogPageRequest.DEFAULT_LIMIT
        val api = offlineCommunityApi { request ->
            check(request.url.encodedPath == "/anime")
            val start = request.url.queryParameter("offset")!!.toInt()
            offsets += start
            if (start == page && offsets.count { it == page } == 1) throw java.io.IOException("offline")
            val chunk = when (start) {
                0 -> 1..page
                page -> page + 1..page * 2
                page * 2 -> page * 2..page * 2 + 2 // A repeated boundary id and a short final page.
                else -> error("Unexpected offset $start")
            }
            chunk.joinToString(prefix = "[", postfix = "]") {
                """{"anime_id":$it,"title":"Аниме $it","year":2024,"rating":8.0}"""
            }
        }
        val state = DesktopState(
            this, DesktopCatalog(api), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        withScene(state, 960, 540) {
            state.start()
            state.awaitLoaded()
            awaitLabel("Аниме 1")
            scene.assertAbsent("Показать ещё")
            assertEquals(listOf(0), offsets.toList())
            withTimeout(5_000) {
                while (state.error == null) {
                    scene.sendPointerEvent(PointerEventType.Scroll, Offset(450f, 385f), scrollDelta = Offset(0f, 8f))
                    settle()
                    delay(5)
                }
            }
            repeat(3) {
                scene.sendPointerEvent(PointerEventType.Scroll, Offset(450f, 385f), scrollDelta = Offset(0f, 8f))
                settle()
            }
            assertEquals(listOf(0, page), offsets.toList())
            assertEquals(page, state.items.size)
            scene.click(scene.action("Повторить"))
            state.awaitLoaded()
            settle()
            assertEquals(page * 2, state.items.size)
            assertTrue(state.grid.firstVisibleItemIndex > 0)
            assertEquals(listOf(0, page, page), offsets.toList())
            // The first visible poster regains focus from the toolbar, then we only use the keyboard.
            scene.click(scene.action("Каталог"))
            settle()
            withTimeout(5_000) {
                while (state.hasMore) {
                    press(Key.DirectionDown)
                    delay(5)
                }
            }
            state.awaitLoaded()
            settle()
            assertEquals((1L..(page * 2 + 2).toLong()).toList(), state.items.map { it.id })
            assertEquals(listOf(0, page, page, page * 2), offsets.toList())
            scene.assertAbsent("Показать ещё", "Повторить")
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
                for ((i, rect) in bounds.withIndex()) {
                    assertTrue("$width × $height, ${controls[i]} clipped: $rect", rect.width >= 28 && rect.height >= 28 &&
                        rect.left >= 0 && rect.right <= width && rect.top >= 0 && rect.bottom <= height)
                    assertTrue("$width × $height, overlapping ${controls[i]}", bounds.take(i).none { it.overlaps(rect) })
                }
                scene.click(scene.action("Каталог"))
                awaitLabel(titles.first())
                if (width >= 740) scene.assertToolbarSpacing()
                capture("snap")
            }
        }
    }

    @Test fun scaledWorkAreaKeepsWindowControlsAccessibleBeforeAndAfterStartup() = runBlocking(Dispatchers.Swing) {
        assertEquals(Dimension(1280, 800), initialWindowSize(Dimension(1920, 1040)))
        assertEquals(Dimension(1280, 680), initialWindowSize(Dimension(1366, 728)))
        assertEquals(Dimension(640, 400), initialWindowSize(Dimension(640, 400)))
        val state = DesktopState(
            this, offlineCatalog(), DesktopShelf(temporary.newFolder()), DesktopPlayback(),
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

    private fun audit(width: Int, height: Int) = runBlocking(Dispatchers.Swing) {
        val catalog = offlineCatalog()
        val anime = catalog.search("", BrowseFilters(), 0, null).value.first()
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.save(0, DesktopProgress(anime, 102, "2", "Студия|Ветер", 510_000, 1_400_000, 1))
        val state = DesktopState(
            this, catalog, shelf, DesktopPlayback(resolve = { _, _ -> throw java.io.IOException("Offline fixture") }),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitLoaded()
        assertEquals(minOf(entries.size, CatalogPageRequest.DEFAULT_LIMIT), state.items.size)

        withScene(state, width, height) {
            capture("catalog")
            scene.visible("Каталог")
            val right = scene.action("Поиск").boundsInRoot
            val left = scene.action("Загрузки").boundsInRoot
            val heading = scene.semanticsOwners.first().rootSemanticsNode.descendants().first { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Каталог" } == true
            }.boundsInRoot
            assertTrue("Heading $heading between $left and $right", heading.left >= left.right && heading.right <= right.left)
            assertEquals((left.right + right.left) / 2f, heading.center.x, 2f)
            assertTrue(scene.action("Каталог").boundsInRoot.left < 30f)
            scene.action("Закрыть окно")
            val resume = scene.action("Продолжить воспроизведение")
            assertTrue(resume.labels().containsAll(listOf("Продолжить", anime.title, "Серия 2")))
            press(Key.DirectionDown)
            scene.focused("Продолжить воспроизведение")
            press(Key.DirectionUp)
            scene.focused("Каталог")
            scene.action(titles[1])
            scene.click(scene.action("Аккаунт"))
            settle()
            scene.assertAbsent("Новые серии", "Сообщество", "Видеоблогеры")
            press(Key.Escape)
            assertNull(state.panel)
            scene.click(scene.action("Меню"))
            settle()
            assertEquals(DesktopPanel.Shortcuts, state.panel)
            scene.click(scene.action("Рекомендации"))
            state.awaitLoaded()
            settle()
            assertEquals(CatalogTarget.Recommendations, state.list)
            awaitLabel(titles[1], clickable = true)
            assertEquals(listOf(titles[1], titles[2]), state.recommendations?.pages?.get(null)?.map { it.title })
            scene.click(scene.action("Каталог"))
            state.awaitLoaded()
            settle()
            assertEquals(BrowseSection.Catalog, state.section)
            assertEquals(CatalogTarget.All, state.list)

            scene.click(scene.action("Настройки"))
            capture("settings")
            assertEquals(DesktopPanel.Settings, state.panel)
            scene.assertSectionPage("Настройки")
            scene.action("Тема оформления", "Классическая")
            scene.action("Размер карточек", "Стандартный")
            goToSettingsSection("Приложение")
            state.saveSettings(state.preferences.current.copy(seekSeconds = 15))
            settle()
            scene.click(scene.action("О приложении"))
            capture("about")
            assertEquals(DesktopPanel.Settings, state.panel)
            scene.assertNoDialogHeader("О приложении")
            scene.visible("YummyDroid")
            scene.click(scene.action("Проверять обновления при запуске"))
            settle()
            assertFalse(state.preferences.current.autoCheckUpdates)
            scene.assertAbsent("Загружать обновления заранее")
            scene.click(scene.action("Проверить обновления"))
            val unpackaged = desktopText(ContentLanguage.Russian, R.string.update_windows_unpacked)
            awaitLabel(unpackaged)
            press(Key.Escape)
            scene.assertAbsent(unpackaged)
            scene.action("Проверить обновления")
            val navigation = scene.visible("Навигация").boundsInWindow
            val player = scene.semanticsOwners.last().rootSemanticsNode.descendants()
                .first { "Плеер" in it.labels() && !it.boundsInRoot.isEmpty }
            assertTrue(navigation.right < player.boundsInWindow.left)
            assertEquals(navigation.top, player.boundsInWindow.top, 1f)
            scene.visible("Выбрать", "Enter")
            scene.visible("Обновить", "F5")
            scene.visible("Пауза / продолжить", "Пробел", "K")
            scene.visible("Перемотка на 15 с", "←", "→")
            scene.visible("Сменить серию", "PgUp", "PgDn")
            scene.rightClick(player)
            settle()
            assertEquals(DesktopPanel.Settings, state.panel)
            scene.action("О приложении")
            press(Key.Escape)
            assertNull(state.panel)
            scene.visible("Каталог")

            // The same title appears on the resume shortcut, which would start the player.
            scene.click(scene.action(anime.title, "Просмотры"))
            state.awaitLoaded()
            assertEquals(anime.id, state.details?.info?.id)

            capture("details")
            scene.action(anime.title)
            val resumeButton = scene.action("Продолжить")
            assertTrue("Resume point missing: ${resumeButton.labels()}", "Серия 2 · 08:30" in resumeButton.labels())
            scene.focused("Продолжить")
            press(Key.DirectionRight)
            scene.focused("Серии")
            press(Key.DirectionRight)
            scene.focused(anime.title)
            press(Key.DirectionLeft)
            scene.focused("Продолжить")
            scene.assertAbsent("Любимые", "Добавить в любимые на сайте", "Статус просмотра")
            scene.assertAbsent("Серия 1", "Озвучка · Ветер · 12 серий")
            scene.click(scene.action("Серии"))

            capture("episodes")
            scene.assertNoDialogHeader("Серии")
            scene.focused("Серия 2")
            scene.action("Озвучка · Ветер · 12 серий")
            assertEquals(true, scene.action("Серия 2").config.getOrNull(SemanticsProperties.Selected))
            val first = scene.action("Серия 1")
            assertEquals(false, first.config.getOrNull(SemanticsProperties.Selected))
            val last = scene.action("Серия 12")
            assertEquals("Last episode must be fully visible", first.boundsInRoot.height, last.boundsInRoot.height, 1f)
            press(Key.Enter)
            capture("episode-resume")
            scene.assertNoDialogHeader("Продолжить просмотр?")
            scene.action("С начала")
            scene.focused("Продолжить с 08:30")
            press(Key.Escape)
            scene.focused("Серия 2")
            scene.click(scene.action("Озвучка · Ветер · 12 серий"))
            capture("episode-sources")
            scene.assertNoDialogHeader("Выбери озвучку")
            scene.rightClick(scene.action("Ветер"))
            settle()
            assertEquals(anime.id, state.selected)
            scene.focused("Озвучка · Ветер · 12 серий")
            scene.rightClick(scene.action("Серия 2"))
            settle()
            scene.focused("Серии")
            scene.assertAbsent("Серия 1")
            assertEquals(anime.id, state.selected)
            scene.rightClick(scene.action("Серии"))
            settle()
            assertNull(state.selected)
            scene.focused(anime.title)
            // While a dialog is open, a click on the backdrop must never reach the page beneath it.
            scene.click(scene.action("Настройки"))
            settle()
            scene.rightClick(scene.action("Закрыть окно"))
            settle()
            assertNull(state.panel)
            assertEquals(BrowseSection.Catalog, state.section)

            // A failed attempt still owns input. Back must return through the title to its launcher.
            scene.click(scene.action("Продолжить воспроизведение"))
            state.awaitLoaded()
            // The player session is published after the separate local-position lookup.
            withTimeout(5_000) { while (state.player.session == null) delay(5) }
            settle()
            assertEquals(anime.id, state.selected)
            assertNotNull(state.player.session)
            scene.action("Серии")
            scene.assertAbsent("Назад")
            scene.rightClick(scene.action("Серии"))
            withTimeout(5_000) { while (state.player.session != null) delay(5) }
            settle()
            assertNull(state.player.session)
            assertEquals(anime.id, state.selected)
            scene.rightClick(scene.action("Продолжить"))
            settle()
            scene.focused("Продолжить воспроизведение")
            if (state.message != null) {
                scene.click(scene.action("Скрыть"))
                settle()
            }
            scene.click(scene.action("История"))
            state.awaitLoaded()
            capture("history")
            assertEquals(BrowseSection.History, state.section)
            scene.action(anime.title)
        }
    }

    private inline fun CoroutineScope.withScene(
        state: DesktopState, width: Int, height: Int, density: Float = 1f, frame: DesktopFrame = DesktopFrame(),
        test: RenderSession.() -> Unit,
    ) {
        // Keep effects resumed after IO on the same thread that renders and disposes the scene.
        val scene = ImageComposeScene(width, height, Density(density), coroutineContext = coroutineContext) {
            CompositionLocalProvider(LocalDesktopPoster provides artwork::load) {
                DesktopContent(state, frame)
            }
        }
        AutoCloseable { scene.close() }.use {
            RenderSession(scene, width, height).test()
        }
    }

    private class RenderSession(val scene: ImageComposeScene, private val width: Int, private val height: Int) {
        private var timeNanos = 0L

        fun frame() {
            scene.render(timeNanos).close()
            timeNanos += 16_000_000L
        }

        fun settle() {
            // Advance the frame clock through layout, focus and scroll animations without real-time sleeps.
            repeat(5) {
                scene.render(timeNanos).close()
                timeNanos += 250_000_000L
            }
        }

        @OptIn(InternalComposeUiApi::class)
        fun press(key: Key, ctrl: Boolean = false) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isCtrlPressed = ctrl))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, isCtrlPressed = ctrl))
            settle()
        }

        fun capture(screen: String): File {
            settle()
            val directory = File("build/reports/gui-audit").apply { mkdirs() }
            val output = File(directory, "desktop-${width}x$height-$screen.png")
            scene.render(timeNanos).use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { png ->
                    output.writeBytes(png.bytes)
                }
            }
            timeNanos += 16_000_000L
            return output
        }
    }

    private suspend fun RenderSession.awaitLabel(label: String, clickable: Boolean = false) {
        withTimeoutOrNull(5_000) {
            while (true) {
                settle()
                if (scene.semanticsOwners.any { owner ->
                        owner.rootSemanticsNode.descendants().any {
                            !it.boundsInRoot.isEmpty && label in it.labels() && (!clickable || it.isEnabledAction())
                        }
                    }) break
                delay(5)
            }
        } ?: scene.visible(label, clickable = clickable)
    }

    private suspend fun RenderSession.awaitDismissal(label: String) {
        // The list behind a modal can already reflect the save while its dialog is still being disposed.
        withTimeoutOrNull(5_000) {
            while (scene.semanticsOwners.any { owner ->
                    owner.rootSemanticsNode.descendants().any { label in it.labels() }
                }) {
                settle()
                delay(5)
            }
        } ?: scene.assertAbsent(label)
    }

    private suspend fun DesktopState.awaitLoaded() {
        withTimeout(5_000) { while (loading) delay(5) }
        assertNull(error)
    }

    private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequence {
        yield(this@descendants)
        for (child in children) yieldAll(child.descendants())
    }

    private fun SemanticsNode.labels() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun SemanticsNode.isEnabledAction() =
        SemanticsActions.OnClick in config && SemanticsProperties.Disabled !in config

    private fun ImageComposeScene.visible(vararg labels: String, clickable: Boolean = false): SemanticsNode {
        val nodes = semanticsOwners.toList().asReversed().flatMap { it.rootSemanticsNode.descendants() }.filter { !it.boundsInRoot.isEmpty }
        return nodes.firstOrNull {
            it.labels().containsAll(labels.toList()) && (!clickable || it.isEnabledAction())
        } ?: error("Missing visible ${if (clickable) "action" else "label"} ${labels.toList()} in ${nodes.map { it.labels() }}")
    }

    private fun ImageComposeScene.action(vararg labels: String) = visible(*labels, clickable = true)

    private fun ImageComposeScene.activePanelBounds() =
        semanticsOwners.toList().asReversed().flatMap { it.rootSemanticsNode.descendants() }
            .first { SemanticsProperties.PaneTitle in it.config && !it.boundsInRoot.isEmpty }.boundsInWindow

    private fun ImageComposeScene.assertInsetClearButton() {
        val field = semanticsOwners.toList().asReversed().flatMap { it.rootSemanticsNode.descendants() }
            .first { SemanticsActions.SetText in it.config && !it.boundsInRoot.isEmpty }.boundsInWindow
        val clear = action("Очистить").boundsInWindow
        assertTrue("Clear button crosses the border: $field, $clear", field.right - clear.right in 4f..10f)
        assertTrue(clear.width >= 48f && clear.height >= 48f)
        assertTrue(clear.top > field.top && clear.bottom < field.bottom)
    }

    private fun ImageComposeScene.assertSectionPage(title: String, vararg absent: String) {
        val nodes = semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
        assertTrue("Unexpected dialog on $title", nodes.none { SemanticsProperties.PaneTitle in it.config })
        assertAbsent("Назад")
        val controls = action("Свернуть").boundsInRoot
        assertTrue("Missing page title $title", nodes.any {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == title || text.text.startsWith("$title · ") } &&
                it.boundsInRoot.top < controls.bottom
        })
        assertAbsent(*absent)
    }

    private fun ImageComposeScene.assertMainPage(title: String) {
        val root = semanticsOwners.first().rootSemanticsNode
        assertTrue("Unexpected dialog on $title", semanticsOwners.all { owner ->
            owner.rootSemanticsNode.descendants().none { SemanticsProperties.PaneTitle in it.config }
        })
        val tabs = listOf("Каталог", "История", "График", "Загрузки")
        val controls = tabs + listOf("Меню", "Настройки", "Свернуть", "Закрыть окно")
        controls.forEach { action(it) }
        assertAbsent("Поиск", "Фильтры")
        tabs.forEach { assertEquals(false, action(it).config.getOrNull(SemanticsProperties.Selected)) }
        assertAbsent("Назад")
        val first = action(tabs.first()).boundsInRoot
        assertTrue("Empty slot before the first tab: $first", first.left in 0f..ToolbarTarget.value)
        val left = tabs.maxOf { action(it).boundsInRoot.right }
        val right = action("Меню").boundsInRoot.left
        assertTrue("Missing window caption $title", root.descendants().any {
            title in it.labels() && it.boundsInRoot.left >= left && it.boundsInRoot.right <= right &&
                it.boundsInRoot.top < first.bottom
        })
    }

    // The title can also appear in the grid behind the active dialog.
    private fun ImageComposeScene.collectionTitle(title: String) =
        semanticsOwners.last().rootSemanticsNode.descendants().single {
            title in it.labels() && SemanticsActions.OnClick in it.config && !it.boundsInRoot.isEmpty
        }

    private fun ImageComposeScene.readingIcon(description: String) =
        semanticsOwners.last().rootSemanticsNode.descendants().single {
            description in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() &&
                it.isEnabledAction() && !it.boundsInRoot.isEmpty
        }

    private fun ImageComposeScene.assertSingleArticleTitle(title: String) {
        val texts = semanticsOwners.last().rootSemanticsNode.descendants().flatMap {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty()
        }
        assertEquals("Article title $title", 1, texts.count { it.text == title })
    }

    private fun ImageComposeScene.assertAbsent(vararg labels: String) {
        val nodes = semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
        val unexpected = nodes.flatMap { it.labels() }.intersect(labels.toSet())
        assertTrue("Unexpected labels: $unexpected", unexpected.isEmpty())
    }

    // The trigger behind the dialog can have the same text. Scope these checks to the accessible pane.
    private fun ImageComposeScene.assertNoDialogHeader(title: String, vararg absent: String) {
        val pane = semanticsOwners.last().rootSemanticsNode.descendants().firstOrNull {
            val name = it.config.getOrNull(SemanticsProperties.PaneTitle)
            name == title || name?.startsWith("$title · ") == true
        } ?: error("Missing accessible pane for $title")
        assertTrue("Missing dismiss action for $title", SemanticsActions.Dismiss in pane.config)
        // An icon action may have the pane name as its spoken description.
        // Only visible text can be a repeated heading. Still catch close icons.
        val unexpected = pane.descendants().flatMap { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.filter { it == title } +
                node.labels().filter { it == "Закрыть" || it in absent }
        }.toSet()
        assertTrue("Unexpected labels in $title: $unexpected", unexpected.isEmpty())
    }

    private fun RenderSession.scrollDownFrom(label: String) {
        val viewport = scene.semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }.first { node ->
            SemanticsActions.ScrollBy in node.config && node.descendants().any { label in it.labels() }
        }
        val scrollBy = checkNotNull(viewport.config[SemanticsActions.ScrollBy].action)
        assertTrue(scrollBy(0f, viewport.size.height.toFloat()))
        settle()
    }

    private fun RenderSession.typeInFocusedField(text: String) {
        val field = scene.focusedNodes().single { SemanticsActions.SetText in it.config }
        val setText = checkNotNull(field.config[SemanticsActions.SetText].action)
        assertTrue(setText(AnnotatedString(text)))
        settle()
    }

    private fun ImageComposeScene.focusedNodes() = semanticsOwners.flatMap { it.rootSemanticsNode.descendants() }
        .filter { !it.boundsInRoot.isEmpty && it.config.getOrNull(SemanticsProperties.Focused) == true }

    private fun ImageComposeScene.focused(label: String) {
        val focused = focusedNodes()
        assertTrue(
            "Expected focus on $label, found ${focused.map { it.labels() }}",
            focused.any { label in it.labels() && SemanticsActions.OnClick in it.config },
        )
    }

    private fun ImageComposeScene.click(node: SemanticsNode) {
        val point = node.boundsInWindow.center
        sendPointerEvent(PointerEventType.Press, point)
        sendPointerEvent(PointerEventType.Release, point)
    }

    private fun RenderSession.drag(start: Offset, delta: Offset) {
        val held = PointerButtons(isPrimaryPressed = true)
        scene.sendPointerEvent(PointerEventType.Press, start, buttons = held, button = PointerButton.Primary)
        for (i in 1..4) scene.sendPointerEvent(PointerEventType.Move, start + delta * (i / 4f), buttons = held)
        scene.sendPointerEvent(PointerEventType.Release, start + delta, buttons = PointerButtons(), button = PointerButton.Primary)
        settle()
    }

    private fun ImageComposeScene.rightClick(node: SemanticsNode) {
        val point = node.boundsInWindow.center
        sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isSecondaryPressed = true),
            button = PointerButton.Secondary)
        sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Secondary)
    }

    private data class Entry(
        val title: String, val year: Int, val type: String, val score: Double?, val views: Long, val status: String = "Вышел",
    )

    private val entries = listOf(
        Entry("Ветер над заливом", 2025, "Сериал", 8.7, 152_300),
        Entry("Далёкий маяк", 2024, "Сериал", 7.9, 86_100),
        Entry("Тихий город", 2026, "ТВ", 8.1, 27_800, "Выходит"),
        Entry("Облака над морем", 2023, "Мини-сериал", 9.2, 1_426_000),
        Entry("Последняя станция", 2024, "Фильм", 8.4, 321_500),
        Entry("Письма из лета", 2022, "Сериал", 7.6, 43_200),
        Entry("Лунная регата", 2026, "ТВ", 8.3, 17_200, "Выходит"),
        Entry("Остров туманов и его последний смотритель", 2025, "Спецвыпуск", 7.8, 63_000),
        Entry("Неоновые огни", 2021, "Сериал", 8.9, 751_900),
        Entry("Выше звёзд", 2027, "ТВ", null, 2_304, "Анонс"),
        Entry("Поезд на север", 2023, "Фильм", 8.5, 328_400),
        Entry("Сад воспоминаний", 2024, "Сериал", 8.6, 219_000),
        Entry("Остров на рассвете", 2025, "Фильм", 7.5, 17_200),
        Entry("Шаги по снегу", 2022, "ТВ", 7.3, 69_900),
        Entry("На обратной стороне неба зажигаются огни", 2026, "Сериал", 8.4, 387_400, "Выходит"),
        Entry("Время прилива", 2021, "Мини-сериал", 8.2, 216_300),
        Entry("Завтра будет дождь", 2025, "Фильм", 8.8, 2_308_000),
        Entry("Бумажный корабль", 2018, "Сериал", 7.9, 45_300),
        Entry("За горизонтом", 2027, "ТВ", null, 978, "Анонс"),
        Entry("На краю земли", 2026, "ТВ", 7.8, 64_500, "Выходит"),
        Entry("Стеклянное море", 2020, "Сериал", 8.2, 117_600),
        Entry("Ключ от лета", 2021, "Спецвыпуск", 7.5, 45_900),
        Entry("Старый трамвай", 2025, "Фильм", 7.7, 82_100),
        Entry("Цветы у дороги", 2026, "ТВ", 9.1, 946_200),
    )
    private val titles = entries.map { it.title }
    private val denseTitleId = entries.size + 1L
    private val longTitleId = denseTitleId + 1

    private fun denseTitleDetails(stills: List<String>, videos: List<String>): String {
        val genres = listOf(
            "Научная фантастика", "Морские приключения", "Историческая драма", "Магический реализм",
            "Психологический триллер", "Повседневность", "Путешествия во времени", "Детектив",
            "Семейная комедия", "Сверхъестественное",
        ).mapIndexed { index, title -> """{"id":${index + 1},"title":"$title"}""" }
        val description = (listOf(
            "В старом атласе Мика находит карту с незнакомым островом. Все пути к нему обрываются у мыса.",
            "На рассвете друзья берут лодку и идут вдоль берега. Сквозь густой туман до них доносится звон колокола.",
            "На острове их ждёт пустой маяк. Последняя запись в дневнике смотрителя сделана завтрашним числом.",
        ) + (1..15).map { day ->
            "День $day. В блокноте осталась схема маяка. Мика находит на полях пометку о глубине пролива. " +
                "За окном уже светает, и друзья решают обойти остров по отмели до прилива."
        }).joinToString("\\n\\n")
        val title = "Как мы отправились на поиски затерянного острова, едва не потеряли лодку в тумане " +
            "и нашли дневник последнего смотрителя заброшенного маяка на краю Северного моря"
        return """{"anime_id":$denseTitleId,"year":2025,"type":{"name":"Сериал"},"anime_status":{"title":"Вышел"},
            "title":"$title",
            "other_titles":["Письма с острова, которого нет на карте, или Невероятное путешествие двух друзей за край знакомого мира",
                "Дневник смотрителя","За северным проливом","Забытый маяк"],
            "poster":{"fullsize":"${artwork.url(1)}"},"rating":8.7,"views":152300,
            "description":"$description",
            "genres":[${genres.joinToString()}],
            "studios":[{"id":1,"title":"Мастерская рисованной анимации «Огни Северного архипелага»"}],
            "creators":[{"id":2,"title":"Александра Константиновна Рождественская-Ветлугина"}],
            "episodes":{"aired":12,"count":12},"random_screenshots":[${stills.joinToString()}],
            "videos":[${videos.joinToString()}]}"""
    }

    private var randomRequests = 0
    private var feedRequests = 0
    private var sameDayBroadcasts = false
    private var beforeLists: () -> Unit = {}
    private var populatedInbox = false
    private var longReview = false
    private val reviews = DesktopReviewFixture()
    private val posts = DesktopPostFixture()
    private val postHeadline = "Ночной выпуск: Тихий город готовится к премьере"

    private fun offlineCatalog(
        downloadable: Boolean = false,
        library: Boolean = false,
        mirroredVoices: Boolean = false,
        catalogLanguage: (String?) -> Unit = {},
        beforeCatalog: () -> Unit = {},
    ): DesktopCatalog {
        val rows = entries.mapIndexed { index, item ->
            val count = if (item.type in listOf("Фильм", "Спецвыпуск")) 1 else 12
            val aired = when (item.status) {
                "Анонс" -> 0
                "Выходит" -> 5
                else -> count
            }
            """{"anime_id":${index + 1},"title":"${item.title}","year":${item.year},
                "poster":{"fullsize":"${artwork.url(index + 1)}"},
                "type":{"name":"${item.type}"},"anime_status":{"title":"${item.status}"},
                "rating":${item.score},"views":${item.views},"episodes":{"aired":$aired,"count":$count}}"""
        }
        val stills = (1..6).map { """{"sizes":{"full":"${artwork.url(it, wide = true)}"}}""" }
        fun videos(aired: Int) = listOf("Ветер", "Волна").flatMapIndexed { index, voice ->
            val players = if (mirroredVoices) listOf("Плеер Kodik", "Плеер Aksor") else listOf("Студия")
            players.flatMapIndexed { playerIndex, player ->
                (1..aired).map { episode ->
                    val id = playerIndex * 10000 + (index + 1) * maxOf(100, aired) + episode
                    """{"video_id":$id,"number":"$episode","duration":1440,"views":${(5200 - episode * 112).coerceAtLeast(0)},
                        "iframe_url":"https://media.invalid/$id${if (downloadable) ".m3u8" else ""}","data":{"player":"$player","dubbing":"$voice"}}"""
                }
            }
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = when (request.url.encodedPath) {
                "/anime" -> {
                    catalogLanguage(request.header("Lang"))
                    beforeCatalog()
                    val query = request.url.queryParameter("q").orEmpty()
                    if (request.url.queryParameter("sort") == "random") {
                        assertEquals("1", request.url.queryParameter("limit"))
                        if (++randomRequests == 1) "[]" else "[${rows.first()}]"
                    } else if (library && request.url.queryParameter("ids") != null) {
                        request.url.queryParameterValues("ids").joinToString(prefix = "[", postfix = "]") {
                            rows[it!!.toInt() - 1]
                        }
                    } else rows.filterIndexed { index, _ -> titles[index].contains(query, ignoreCase = true) }
                        .joinToString(prefix = "[", postfix = "]")
                }
                "/video/watch-history" -> {
                    assertEquals("GET", request.method)
                    historyGets++
                    "[]"
                }
                "/comments/anime/1", "/comments/anime/2", "/comments/anime/5",
                "/comments/anime/$denseTitleId", "/comments/anime/$longTitleId" -> """{"comments":[]}"""
                "/anime/1/recommendations", "/anime/2/recommendations", "/anime/3/recommendations",
                "/anime/5/recommendations", "/anime/$denseTitleId/recommendations",
                "/anime/$longTitleId/recommendations" -> rows.joinToString(prefix = "[", postfix = "]")
                "/feed" -> {
                    val second = if (++feedRequests == 1) rows[2] else rows[3]
                    """{"recommends":[${rows[1]},$second]}"""
                }
                "/anime/schedule" -> {
                    val today = java.time.LocalDate.now()
                    val firstDay = if (sameDayBroadcasts) today else today.plusDays(1)
                    val previous = today.atTime(9, 15).atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
                    (1..7).joinToString(prefix = "[", postfix = "]") { id ->
                        val time = firstDay.plusDays(if (id > 3) 1 else 0)
                            .atTime(12 + id, 30).atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
                        """{"anime_id":$id,"title":"${titles[id - 1]}","poster":{"fullsize":"${artwork.url(id)}"},
                            "episodes":{"aired":$id,"count":12,"prev_date":$previous,"next_date":$time}}"""
                    }
                }
                "/comments/anime/3" -> """{"comments":[{"id":91,"user_id":7,"name":"Мика","children_count":1,
                    "text":"Особенно понравился эпизод у пристани.","created_at":1735689600}]}"""
                "/comments/91/children" -> """{"comments":[{"id":92,"user_id":8,"name":"Рен",
                    "text":"[spoiler]Последний паром вернётся в город.[/spoiler]","created_at":1735693200}]}"""
                "/posts", "/posts/7", "/posts/7/vote", "/posts/8", "/posts/61", "/posts/categories" -> posts.response(request)
                "/bloggers/videos/9/vote" -> throw java.io.IOException("Test connection unavailable")
                "/users/id42", "/users/42/reviews", "/reviews", "/reviews/21",
                "/comments/post/7", "/comments/review/7" -> reviews.response(request)
                "/anime/3/reviews" -> if (reviews.enabled) reviews.response(request) else """{"reviews":[{"review_id":7,"anime_id":3,"type":"approved",
                    "author":{"id":12,"nickname":"Лена"},"rating":{"average":8.5},"text_preview":"История маленького города"}]}"""
                "/reviews/7" -> if (longReview) {
                    assertNull(request.header("Authorization"))
                    val middle = (1..18).joinToString("") {
                        "<p>Кадр $it. Каждый раз, когда герои идут к пристани, улица выглядит иначе. По свету в окнах можно догадаться, сколько времени прошло между сценами.</p>"
                    }
                    """{"review_id":7,"anime_id":3,"type":"approved","text_html":"<h2>Впечатления от фильма</h2>$middle<h3>Последний кадр</h3>",
                        "likes":{"likes":4,"dislikes":2}}"""
                } else """{"review_id":7,"anime_id":3,"type":"approved","author":{"id":12,"nickname":"Лена"},
                    "text_html":"<p>В первой серии набережная пуста. К финалу уже знаешь по имени каждого, кто выходит сюда встречать паром.</p>",
                    "likes":{"likes":4,"dislikes":2,"vote":1}}"""
                "/reviews/7/vote" -> {
                    assertEquals("DELETE", request.method)
                    assertEquals("Bearer offline-session", request.header("Authorization"))
                    """{"likes":3,"dislikes":2,"success":true}"""
                }
                "/bloggers" -> """{"bloggers":[
                    {"id":7,"nickname":"Мария","about":"Обзоры аниме","subscriptions":31,"videos_count":3,"is_subscribed":true},
                    {"id":8,"nickname":"Орбита","avatars":{"small":"${artwork.url(4)}"},"subscriptions":2,"videos_count":10}
                ]}"""
                "/bloggers/videos", "/anime/3/bloggervideos" -> if (request.url.queryParameter("blogger_id") == "8") {
                    """[{"id":10,"title":"Первый взгляд","creator":{"nickname":"Орбита"},
                        "previews":{"full":"${artwork.url(3, wide = true)}"},"views":42}]"""
                } else """[{"id":9,"title":"Первый взгляд","creator":{"nickname":"Мария"},"iframe_url":"//www.youtube.com/embed/abcdefghijk","likes":{"likes":11,"dislikes":2,"vote":1},"views":42}]"""
                "/collection", "/collection/7", "/collection/8", "/collection/9" -> collections.response(request, rows)
                "/profile/notifications" -> if (populatedInbox) """[
                    {"id":8,"date":1798500000,"type":"anime_episode","title_html":"Тихий город","text_html":"Вышла новая серия"},
                    {"id":7,"date":1798400000,"viewed":true,"title_html":"Сад воспоминаний","text_html":"Доступна третья серия"}
                ]""" else "[]"
                "/users/42/friends/friends" -> """[{"id":7,"nickname":"Мика"},{"id":8,"nickname":"Рен"}]"""
                "/users/42/friends/requests" -> """[{"id":9,"nickname":"Алиса"}]"""
                "/profile" -> if (request.header("Authorization") == "Bearer offline-session-71") {
                    """{"id":71,"nickname":"Рен","notifications":{"count":0}}"""
                } else """{"id":42,"nickname":"Юки","notifications":{"count":${if (populatedInbox) 1 else 0}}}"""
                "/dialogs" -> """{"dialogs":[{"user_id":7,"nickname":"Мика","banned":false,"text":"Как тебе финал?"}]}"""
                "/dialogs/7/messages" -> """[{"id":11,"from_id":7,"text":"Как тебе финал?","read":true}]"""
                "/users/id7" -> """{"id":7,"nickname":"Мика","about":"Люблю старую анимацию и истории о космосе."}"""
                "/users/42/friends/7" -> """{"status":"friends"}"""
                "/users/42/lists" -> {
                    beforeLists()
                    if (library) """[
                    {"anime_id":1,"user":{"list":{"list":{"id":0}}}},
                    {"anime_id":2,"user":{"list":{"list":{"id":1},"is_fav":true}}},
                    {"anime_id":3,"user":{"list":{"list":{"id":2}}}},
                    {"anime_id":4,"user":{"list":{"list":{"id":3}}}},
                    {"anime_id":5,"user":{"list":{"list":{"id":5}}}}
                ]""" else """[{"anime_id":2,"user":{"list":{"is_fav":true}}}]"""
                }
                "/users/42/lists/6" -> """[{"anime_id":2,"title":"Только подписка","subs":[
                    {"subscription_id":11,"player":"Kodik","dubbing":"Studio"}]}]"""
                "/anime/1/list", "/anime/2/list", "/anime/3/list", "/anime/$denseTitleId/list", "/anime/$longTitleId/list" -> """{"list":1}"""
                "/anime/$denseTitleId" -> denseTitleDetails(stills, videos(12))
                "/anime/$longTitleId" -> """{"anime_id":$longTitleId,"title":"За горизонтом",
                    "episodes":{"aired":1181,"count":1181},"videos":[${videos(1181).joinToString()}]}"""
                "/anime/1", "/anime/2", "/anime/3", "/anime/5" -> {
                    val index = request.url.pathSegments.last().toInt() - 1
                    val screenshots = (listOf(stills[index]) + stills).distinct()
                    """${rows[index].replace("Выходит", "Онгоинг").dropLast(1)},
                        "description":"После долгой разлуки друзья возвращаются в приморский город.",
                        "genres":[{"id":1,"title":"Приключения"},{"id":2,"title":"Фэнтези"}],
                        "random_screenshots":[${screenshots.joinToString()}],
                        "videos":[${videos(when (index) { 2 -> 5; 4 -> 1; else -> 12 }).joinToString()}]}"""
                }
                else -> throw AssertionError("Unexpected request: ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$response}""".toResponseBody()).build()
        }.build()
        return DesktopCatalog(YummyAnimeApi(client))
    }
}
