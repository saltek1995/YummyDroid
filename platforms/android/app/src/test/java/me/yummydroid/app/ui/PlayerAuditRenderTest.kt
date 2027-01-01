package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.*
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Use the shared player, including the real popup and dialog windows, without a media provider. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerAuditRenderTest : ClientPlayerFixture() {
    private val title = "Необыкновенное путешествие на край света и обратно"
    private val studio = "Многоголосая озвучка студии Северного сияния"
    private val play = "Воспроизвести или поставить на паузу"
    private val transport = listOf("Предыдущая серия", "-10 с", play, "10 с", "Следующая серия")
    private val tools = listOf("Серии", "Качество", "Источник", "Озвучка", "Субтитры", "Скорость", "PiP")
    private val subtitles = SubtitleToolsSession<String>()
    private var retries = 0
    private var subtitlesOff by mutableStateOf(false)
    private var errorMessage by mutableStateOf<String?>(null)
    private var remote: PlayerRemote? = null

    private fun player(offline: Boolean = false) {
        val selected = (if (offline) local else current).copy(dubbing = studio)
        val variants = listOf(first, selected, next, mirror).map { it.copy(dubbing = studio) } + voice
        val input = VideoInput("video:2", startMs = 32_000L)
        val segments = listOf(
            VideoSkipSegment(VideoSkipKind.Opening, 10_000, 45_000),
            VideoSkipSegment(VideoSkipKind.Ending, 95_000, 115_000),
        )
        snapshot.value = snapshot.value.copy(bufferedPositionMs = 74_000L, canSetVolume = false)
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.Russian,
            ) {
                ClassicAuditTheme {
                    val popup = remember { ShelfPopupAnchor() }.takeIf { subtitles.open }
                    val openSubtitles = rememberPlayerSubtitles(
                        subtitles, selected, title, ContentLanguage.Russian, offline,
                        tracks = listOf(
                            SubtitleRow("Русские субтитры", "ru", !subtitlesOff) { subtitlesOff = false },
                            SubtitleRow("Сетевая дорожка", "ru", false, requiresNetwork = true) { error("Network") },
                        ),
                        popup = popup, off = subtitlesOff, disable = { subtitlesOff = true },
                        search = { error("Unexpected subtitle search") },
                        decode = { _, _ -> error("Unexpected subtitle import") },
                        pick = { error("Unexpected file picker") }, applyFile = { error("Unexpected file") },
                    )
                    ClientVideoPlayer(
                        PlayerItem(
                            title, selected, variants, input, playWhenReady = false, autoSkip = true,
                            skipSegments = segments, error = errorMessage, offlineOnly = offline,
                            preferredQuality = PreferredQuality.P1080, resolvedHeight = 1080,
                            qualities = listOf(SourceQuality(height = 720), SourceQuality(height = 1080)),
                        ),
                        PlayerEvents(
                            back = { back++ }, bindControls = { remote = it }, retry = { retries++ },
                            select = { selections += it.video to it.positionMs },
                            progress = { position, duration -> positions += position to duration },
                            ended = { error("Unexpected end") }, openBrowser = { error("Browser must stay closed") },
                            pictureInPicture = { pip.value = true }, subtitles = openSubtitles, subtitlePopup = popup,
                        ),
                        create = { engineCount++; engine }, surface = { _, modifier -> Box(modifier) },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test @Config(qualifiers = "ru-rRU-w320dp-h568dp-port-mdpi", fontScale = 1.6f)
    fun phoneWithLargeTextOffersEveryToolAndReturnsToMore() {
        player()
        checkControls(320, 568, listOf("Ещё"))
        button("Ещё").performClick()
        capture("320x568-more", button("Серии"))
        for (label in tools) {
            button(label).performScrollTo().assertIsDisplayed().assertIsEnabled().assertHasClickAction()
                .assertHeightIsAtLeast(48.dp)
        }
        button("Озвучка").performScrollTo().performClick()
        compose.onNodeWithText(studio).assertIsDisplayed()
        capture("320x568-voice", compose.onNode(isPopup()))
        compose.onNodeWithText(studio).performClick()
        compose.onNode(isPopup()).assertDoesNotExist()
        button("Ещё").assertIsFocused()
        assertTrue(selections.isEmpty())
        assertEquals(0, back)
        checkError("320x568")
    }

    @Test @Config(qualifiers = "ru-rRU-w640dp-h300dp-land-mdpi", fontScale = 1.35f)
    fun shortLandscapeLeavesRoomForBothPromptsAndErrorRecovery() {
        player()
        checkControls(640, 300, tools)
        compose.onNodeWithText("Смотреть").performClick()
        compose.onNodeWithText("Пропустить 8").assertDoesNotExist()
        assertTrue(seeks.isEmpty())
        compose.runOnIdle {
            snapshot.value = snapshot.value.copy(positionMs = 100_000L)
            checkNotNull(remote).hide()
        }
        button(play).assertDoesNotExist()
        capture("640x300-ending", compose.onNodeWithText("Смотреть"))
        compose.onNodeWithText("Пропустить 8").assertIsDisplayed().performClick()
        assertEquals(listOf(115_000L), seeks)
        button(play).assertIsDisplayed()
        checkError("640x300")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test @Config(qualifiers = "ru-rRU-w840dp-h720dp-land-mdpi")
    fun tabletKeepsTheWholeRowAndRestoresTheSourceButton() {
        player()
        checkControls(840, 720, tools)
        button("Источник").performClick()
        compose.onNodeWithText("Mirror").assertIsDisplayed()
        capture("840x720-sources", compose.onNode(isPopup()))
        compose.onNodeWithText("Primary").performClick()
        assertTrue(selections.isEmpty())
        button("Источник").assertIsFocused().performKeyInput { pressKey(Key.Back) }
        assertEquals(1, back)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test @Config(qualifiers = "ru-rRU-w960dp-h540dp-land-television-mdpi")
    fun escapeHidesPlayingControlsBeforeLeavingTheOfflinePlayer() {
        player(offline = true)
        compose.runOnIdle { snapshot.value = snapshot.value.copy(positionMs = 60_000L) }
        button(play).performClick()
        button(play).assertIsFocused().performKeyInput { pressKey(Key.Escape) }
        button(play).assertDoesNotExist()
        assertEquals(0, back)
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.Escape) }
        assertEquals(1, back)
    }

    @Test @Config(qualifiers = "ru-rRU-w960dp-h540dp-land-television-mdpi")
    fun televisionKeepsThePlayerVisibleAcrossBufferingAndFailure() {
        player()
        checkControls(960, 540, tools)
        compose.runOnIdle {
            snapshot.value = snapshot.value.copy(phase = VideoPhase.Buffering, bufferingPercent = 45)
        }
        capture("960x540-buffering", button(play), 960, 540)
        checkError("960x540")
    }

    @Test @Config(qualifiers = "ru-rRU-w320dp-h568dp-port-mdpi", fontScale = 1.6f)
    fun localPlaybackRetainsSubtitleControlsWithoutOnlineActions() {
        player(offline = true)
        button("Ещё").performClick()
        button("Озвучка").assertDoesNotExist()
        button("Источник").assertDoesNotExist()
        button("Субтитры").performScrollTo().performClick()
        compose.onNodeWithText("Найти на OpenSubtitles").assertDoesNotExist()
        compose.onNodeWithText("Сетевая дорожка").assertDoesNotExist()
        compose.onNodeWithText("Русские субтитры").performScrollTo().assertIsDisplayed()
        capture("320x568-subtitles", compose.onNode(isPopup()))
            .assertClassicSecondaryButton(compose.onNodeWithText("Раньше"))
        val delayActions = listOf("Раньше", "Сбросить", "Позже")
        for (label in delayActions + "Открыть файл субтитров") {
            compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().assertIsEnabled().assertHasClickAction()
        }
        val delayFrame = capture("320x568-delay", compose.onNode(isPopup()))
        delayActions.forEach { delayFrame.assertClassicSecondaryButton(compose.onNodeWithText(it)) }
        compose.onNodeWithText("Позже").performScrollTo().performClick()
        assertEquals(SUBTITLE_DELAY_STEP_MS, subtitles.delayMs)
        compose.onNodeWithText("Сбросить").performScrollTo().performClick()
        assertEquals(0, subtitles.delayMs)
        compose.onNodeWithText("Выкл.").performScrollTo().performClick()
        compose.onNode(isPopup()).assertDoesNotExist()
        assertTrue(subtitlesOff)
        checkError("320x568-offline", offline = true)
    }

    private fun checkControls(width: Int, height: Int, inline: List<String>) {
        val frame = capture("${width}x$height-opening", button(play), width, height)
        val bar = checkControlBar(width, height, inline)
        val (header, metadata) = checkPlayerHeader(width)
        val timeline = checkTimeline(frame, header, metadata, bar)
        checkPrompts(width, metadata, timeline)
        if ("Качество" in inline) visibleLabel("1080p")
        assertEquals(1, engineCount)
    }

    private fun checkControlBar(width: Int, height: Int, inline: List<String>): List<Rect> {
        val bar = (transport + inline).map { label ->
            button(label).assertIsDisplayed().assertIsEnabled().assertHasClickAction()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        }
        assertTrue(bar.first().left >= 0 && bar.last().right <= width && bar.last().bottom <= height)
        assertTrue(bar.zipWithNext().all { (left, right) -> left.right <= right.left && left.top == right.top }, "$bar")
        if (inline == tools) button("Ещё").assertDoesNotExist()
        else tools.forEach { button(it).assertDoesNotExist() }
        return bar
    }

    private fun checkPlayerHeader(width: Int): Pair<Rect, Rect> {
        val header = compose.onNodeWithText(title).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val metadata = compose.onNodeWithText("$studio • Primary • Серия 2 из 3")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val episode = visibleLabel(" • Серия 2 из 3")
        if (width == 320) {
            val voice = compose.onNodeWithText(studio, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val source = visibleLabel("Primary")
            assertTrue(voice.bottom <= source.top && source.right <= episode.left)
        }
        button("Назад").assertDoesNotExist()
        assertTrue(header.bottom <= metadata.top)
        return header to metadata
    }

    private fun checkTimeline(frame: Bitmap, header: Rect, metadata: Rect, bar: List<Rect>): Rect {
        val timeline = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
        val elapsed = visibleLabel("00:32")
        assertEquals(elapsed.left, header.left)
        assertEquals(header.left, metadata.left)
        val duration = visibleLabel("02:00")
        assertTrue(timeline.bottom <= bar.first().top, "Timeline $timeline overlaps controls $bar")
        // Material expands slider semantics into the padding for accessibility. Check the actual
        // pixels on both sides of the painted track, including its rounded caps.
        val y = timeline.center.y.toInt()
        val painted = (elapsed.right.toInt() until duration.left.toInt()).filter { x ->
            frame.getPixel(x, y) != android.graphics.Color.BLACK
        }
        assertTrue(painted.isNotEmpty() && painted.first() >= elapsed.right + 4 && painted.last() <= duration.left - 4,
            "Timeline $timeline between $elapsed and $duration, painted ${painted.firstOrNull()}..${painted.lastOrNull()}")
        // Two separate green spans must survive drawing as well as Compose measurement.
        val green = painted.filter { x -> frame.getPixel(x, y) == 0xff59d98e.toInt() }
        assertTrue(green.any { it < timeline.center.x } && green.any { it > timeline.center.x }, "$timeline $green")
        return timeline
    }

    private fun checkPrompts(width: Int, metadata: Rect, timeline: Rect) {
        val skip = compose.onNodeWithText("Пропустить 8").assertIsDisplayed().assertHasClickAction()
            .assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        val watch = compose.onNodeWithText("Смотреть").assertIsDisplayed().assertHasClickAction()
            .assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        assertTrue(skip.right <= watch.left && watch.right <= width)
        assertEquals(skip.height, watch.height)
        assertTrue(listOf(skip, watch).all { it.top >= metadata.bottom && it.bottom <= timeline.top })
        for (label in listOf("Пропустить 8", "Смотреть")) visibleLabel(label)
    }

    private fun visibleLabel(label: String): Rect {
        val text = compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals(1, layout.lineCount, label)
        assertEquals(label.length, layout.getLineEnd(0, visibleEnd = true), label)
        assertFalse(layout.isLineEllipsized(0), label)
        // Text measures fractional advances but places the line in a whole-pixel box.
        assertTrue(layout.getLineRight(0) <= layout.size.width + 1f && layout.getLineBottom(0) <= layout.size.height + 1f,
            "Clipped '$label' ${layout.getLineRight(0)} × ${layout.getLineBottom(0)} in ${layout.size}")
        return text.fetchSemanticsNode().boundsInRoot
    }

    private fun checkError(viewport: String, offline: Boolean = false) {
        val message = "Не удалось открыть серию. Проверьте подключение и повторите попытку."
        compose.runOnIdle { errorMessage = message }
        val retry = compose.onNodeWithTag(PLAYER_SHELL_ERROR_RETRY_TAG)
        val frame = capture("$viewport-error", retry)
        retry.assertIsDisplayed().assertIsFocused().assertHasClickAction()
        button("Назад").assertDoesNotExist()
        val body = compose.onNodeWithText(message).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val action = retry.fetchSemanticsNode().boundsInRoot
        assertFalse(body.overlaps(action))
        button(play).assertDoesNotExist()
        if (offline) {
            button("Серии").assertDoesNotExist()
            button("Источник").assertDoesNotExist()
            button("Озвучка").assertDoesNotExist()
            button("Открыть в браузере").assertDoesNotExist()
            compose.onNodeWithText("Открыть в браузере").assertDoesNotExist()
        } else {
            val episodes = button("Серии").assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
            assertTrue(action.bottom <= episodes.top)
            button("Источник").assertIsDisplayed().assertIsEnabled()
            button("Озвучка").assertIsDisplayed().assertIsEnabled()
            frame.assertClassicSecondaryButton(
                compose.onNode(hasText("Открыть в браузере") or hasContentDescription("Открыть в браузере")),
            )
        }
        retry.performClick()
        assertEquals(1, retries)
    }

    private fun capture(
        name: String, anchor: SemanticsNodeInteraction, width: Int? = null, height: Int? = null,
    ): Bitmap {
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        // A hover hint is a separate window. Capture the window containing the requested UI.
        val root = anchor.assertIsDisplayed().fetchSemanticsNode().root as ViewRootForTest
        val image = compose.runOnIdle {
            val view = root.view.rootView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        if (width != null) assertEquals(width, image.width)
        if (height != null) assertEquals(height, image.height)
        assertTrue((0 until image.width step 5).any { x ->
            (0 until image.height step 5).any { y -> image.getPixel(x, y) != image.getPixel(0, 0) }
        }, "Blank player frame $name")
        val file = File("build/reports/gui-audit/player-audit-$name.png")
        checkNotNull(file.parentFile).mkdirs()
        file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        return image
    }
}
