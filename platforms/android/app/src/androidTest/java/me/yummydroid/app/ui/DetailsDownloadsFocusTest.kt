package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.R
import me.yummydroid.app.formatRating
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.*
import me.yummydroid.app.ui.theme.YummyColors
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class DetailsDownloadsFocusTest {
    @get:Rule val compose = createComposeRule()

    private fun action(label: String) =
        compose.onNode((hasText(label) or hasContentDescription(label)) and hasClickAction())

    @Test fun confirmedResetRestoresWatchAndDpadNavigation() = checkReset(hasVideo = true, confirm = true)
    @Test fun confirmedResetWithoutVideoRestoresRemainingHeroTarget() = checkReset(hasVideo = false, confirm = true)
    @Test fun cancelledResetRestoresFocusToReset() = checkReset(hasVideo = true, confirm = false)

    @Test fun longTitlesExpandAboveThePosterAndBothClearTheCamera() {
        val title = "Вайолет Эвергарден: Вечность и призрак пера"
        var width by mutableIntStateOf(480)
        var cutout by mutableStateOf<TopCutout?>(null)
        lateinit var watch: String
        lateinit var expand: String
        lateinit var collapse: String
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    val base = model(true, false)
                    watch = uiText(UiStringKey.Watch5af041)
                    expand = uiText(R.string.mobile_titles_expand)
                    collapse = uiText(R.string.mobile_titles_collapse)
                    Box(Modifier.requiredWidth(width.dp)) {
                        DetailsHeroLayout(
                            model = base.copy(
                                details = base.details.copy(
                                    title = title, rating = 8.9, views = 211_000L,
                                    otherTitles = listOf("Violet Evergarden Gaiden: Eien to Jidou Shuki Ningyou",
                                        "Violet Evergarden I: Eternity and the Auto Memory Doll"),
                                ),
                                episodeSummary = "Вышло 1 из 1", showMarkPanel = true,
                                auth = AuthUiState(profile = UserProfile(1, "Local", "")),
                                animeMark = LoadState.Ready(UserAnimeMark(list = UserAnimeListMark.Watched)),
                            ),
                            actions = actions {}.copy(onJumpEpisodes = {}),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(width.dp, 800.dp, cutout = cutout),
                        )
                    }
                }
            }
        }
        for (size in listOf(480, 390, 320, 411, 410)) {
            val camera = when (size) {
                411 -> TopCutout(187.dp, 232.dp, 49.dp)
                410 -> TopCutout(0.dp, 65.dp, 35.dp)
                else -> null
            }
            compose.runOnIdle {
                width = size
                cutout = camera
            }
            checkTitleExpansion(title, camera, watch, expand, collapse)
        }
    }

    private fun checkTitleExpansion(title: String, camera: TopCutout?, watch: String, expand: String, collapse: String) {
        val name = compose.onNodeWithText(title).assertHasClickAction().getUnclippedBoundsInRoot()
        val cover = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
        val play = action(watch).getUnclippedBoundsInRoot()
        assertEquals(cover.top.value, name.top.value, 0.6f)
        assertTrue(name.left >= cover.right + 7.4.dp)
        assertEquals(cover.left.value, play.left.value, 0.6f)
        assertTrue(play.top >= maxOf(cover.bottom, name.bottom) + 7.4.dp)
        if (camera != null) assertTrue(minOf(cover.top, name.top) >= camera.bottom - 0.6.dp)

        action(expand).performSemanticsAction(SemanticsActions.OnClick)
        val expanded = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
        val alternate = compose.onNodeWithText("Violet Evergarden Gaiden:", substring = true, useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val lines = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNode(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(lines) }
        assertTrue(!lines.single().hasVisualOverflow)
        assertEquals(title, lines.single().layoutInput.text.text)
        val moved = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
        assertEquals(name.top, expanded.top)
        assertEquals(cover.left, expanded.left)
        assertEquals(name.right, expanded.right)
        assertEquals(expanded.left, alternate.left)
        assertTrue(alternate.right <= expanded.right && alternate.bottom <= expanded.bottom)
        assertEquals(cover.left, moved.left)
        assertEquals(cover.right, moved.right)
        assertEquals((cover.bottom - cover.top).value, (moved.bottom - moved.top).value, 0.6f)
        assertTrue(moved.top >= expanded.bottom + 11.4.dp)
        val expandedPlay = action(watch).getUnclippedBoundsInRoot()
        assertTrue(expandedPlay.top >= moved.bottom + 15.4.dp && expandedPlay.top > play.top)
        action(collapse).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(cover, compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot())
        assertEquals(name, compose.onNodeWithText(title).getUnclippedBoundsInRoot())
        assertEquals(play, action(watch).getUnclippedBoundsInRoot())
    }

    @Composable
    private fun progressStripLabels() = listOf(
        uiText(R.string.ux_choose_status), uiText(R.string.title_add_favorite),
        uiText(UiStringKey.Download), uiText(UiStringKey.ShareAnimeLink), uiText(UiStringKey.ResetWatchProgress),
    )

    private fun assertActionRows(
        panelWidth: Int,
        playback: String,
        episodes: String,
        stripLabels: List<String>,
    ): Pair<DpRect, DpRect> {
        val play = compose.onNodeWithText(playback).assertHasClickAction().getUnclippedBoundsInRoot()
        val shortcut = compose.onNodeWithContentDescription(episodes).assertHasClickAction().getUnclippedBoundsInRoot()
        val strip = stripLabels.map {
            compose.onNodeWithContentDescription(it).assertHasClickAction().getUnclippedBoundsInRoot()
        }
        assertEquals(panelWidth.toFloat(), (shortcut.right - play.left).value, 1.2f)
        assertEquals(8f, (shortcut.left - play.right).value, 0.6f)
        assertEquals((play.top + play.bottom).value / 2, (shortcut.top + shortcut.bottom).value / 2, 0.6f)
        assertTrue(play.right - play.left > shortcut.right - shortcut.left)
        for (target in listOf(play, shortcut) + strip) {
            assertTrue("width=$panelWidth target=$target",
                target.right - target.left >= 47.4.dp && target.bottom - target.top >= 47.4.dp)
        }
        val gap = strip.minOf { it.top } - maxOf(play.bottom, shortcut.bottom)
        assertEquals("play=$play strip=$strip", 8f, gap.value, 0.6f)
        val columns = 1 + strip.drop(1).takeWhile { it.left > strip.first().left }.size
        val rows = strip.chunked(columns)
        if (panelWidth >= 88 * strip.size) assertEquals(1, rows.size)
        for (row in rows) {
            assertEquals(play.left.value, row.first().left.value, 0.6f)
            assertEquals(shortcut.right.value, row.last().right.value, 0.6f)
            row.zipWithNext { previous, next ->
                assertEquals("width=$panelWidth buttons=$strip", 1f, (next.left - previous.right).value, 0.6f)
                assertEquals((previous.top + previous.bottom).value / 2, (next.top + next.bottom).value / 2, 0.6f)
                assertEquals((previous.right - previous.left).value, (next.right - next.left).value, 1f)
            }
        }
        rows.zipWithNext { first, second ->
            assertEquals(1f, (second.minOf { it.top } - first.maxOf { it.bottom }).value, 0.6f)
        }
        return play to shortcut
    }

    private fun assertHeroActions(
        size: Int,
        poster: DpRect,
        heading: DpRect,
        playback: String,
        episodes: String,
        stripLabels: List<String>,
    ) {
        val phone = size < 600
        val content = size - (if (size < 340) 24 else 32)
        val layout = resolveDetailsHeroLayoutGeometry(size.dp, 760.dp)
        val available = layout.contentWidth - minOf(layout.posterWidth, 212.dp) - layout.gap
        val panelWidth = if (phone) content else minOf(88 * stripLabels.size, available.value.toInt())
        val (play, shortcut) = assertActionRows(panelWidth, playback, episodes, stripLabels)
        assertEquals(poster.top.value, heading.top.value, 0.6f)
        if (phone) {
            assertTrue(heading.left >= poster.right + 7.4.dp)
            assertTrue("width=$size poster=$poster play=$play", play.top >= maxOf(poster.bottom, heading.bottom) + 7.4.dp)
            assertEquals(poster.left.value, play.left.value, 0.6f)
            if (size == 480) assertTrue(play.right - play.left >= 220.dp)
        } else {
            val lastActionBottom = (stripLabels.map {
                compose.onNodeWithContentDescription(it).getUnclippedBoundsInRoot().bottom
            } + listOf(play.bottom, shortcut.bottom)).max()
            // A forced test width can extend past the host's window on either side.
            assertEquals(content.toFloat(), (poster.right - heading.left).value, 1.2f)
            assertEquals(heading.left.value, play.left.value, 0.6f)
            assertTrue("width=$size poster=$poster controls=$play/$shortcut",
                poster.left >= shortcut.right + 7.4.dp)
            assertTrue("poster=$poster lastActionBottom=$lastActionBottom", poster.bottom <= lastActionBottom + 0.6.dp)
        }
    }

    @Test fun actionsUseTheWholeRowOnceTheTitleAndRatingsExtendBelowThePoster() {
        val titles = listOf(
            "Re:Zero. Жизнь с нуля в альтернативном мире 4" to
                listOf("Re: Life in a different world from zero", "Re:ZERO -Starting Life in Another World- Season 4"),
            "Реинкарнация безработного: История о приключениях в другом мире 3" to
                listOf("Mushoku Tensei III: Isekai Ittara Honki Dasu", "Mushoku Tensei: Jobless Reincarnation Season 3"),
        )
        var index by mutableIntStateOf(0)
        var width by mutableIntStateOf(475)
        lateinit var resume: String
        lateinit var episodes: String
        lateinit var stripLabels: List<String>
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    resume = uiText(UiStringKey.Continue)
                    episodes = uiText(UiStringKey.Episodes)
                    stripLabels = progressStripLabels()
                    val base = model(true, true)
                    val video = checkNotNull(base.watchVideo)
                    val (title, alternatives) = titles[index]
                    Box(Modifier.requiredWidth(width.dp)) {
                        DetailsHeroLayout(
                            model = base.copy(
                                details = base.details.copy(
                                    title = title, otherTitles = alternatives, rating = 9.1, views = 10_000_000L,
                                    listsCount = 39_500, ratingDetails = RatingDetails(kinopoisk = 8.1, shikimori = 8.6, myAnimeList = 9.0),
                                ),
                                episodeSummary = "Вышло 19 из 19", showMarkPanel = true, showHeroRating = true,
                                auth = AuthUiState(profile = UserProfile(1, "Local", "")),
                                animeMark = LoadState.Ready(UserAnimeMark(list = UserAnimeListMark.Planned)),
                                resumeTarget = HeroResumeTarget(video, 12_000), canDownload = true, downloadVideos = listOf(video),
                            ),
                            actions = actions {}.copy(onJumpEpisodes = {}),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(width.dp, 800.dp, cutout = TopCutout(218.dp, 257.dp, 46.dp)),
                        )
                    }
                }
            }
        }
        for (size in listOf(475, 390, 360)) for (i in titles.indices) {
            compose.runOnIdle { width = size; index = i }
            val cover = compose.onNodeWithContentDescription(titles[i].first).getUnclippedBoundsInRoot()
            val heading = compose.onNodeWithText(titles[i].first).getUnclippedBoundsInRoot()
            assertHeroActions(size, cover, heading, resume, episodes, stripLabels)
        }
    }

    @Test fun markAndFavoriteFollowPlaybackAtEveryBreakpoint() {
        var width by mutableIntStateOf(390)
        var status by mutableStateOf<UserAnimeListMark?>(null)
        lateinit var choose: String
        lateinit var watch: String
        lateinit var episodes: String
        lateinit var stripLabels: List<String>
        lateinit var selectedLabel: String
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    choose = uiText(R.string.ux_choose_status)
                    watch = uiText(UiStringKey.Watch5af041)
                    episodes = uiText(UiStringKey.Episodes)
                    stripLabels = progressStripLabels()
                    selectedLabel = status?.localizedTitle() ?: uiText(me.yummydroid.app.R.string.ux_no_status)
                    val base = model(true, true)
                    Box(Modifier.requiredWidth(width.dp)) {
                        DetailsHeroLayout(
                            model = base.copy(
                                showMarkPanel = true,
                                auth = AuthUiState(profile = UserProfile(1, "Local", "")),
                                animeMark = LoadState.Ready(UserAnimeMark(list = status)),
                                canDownload = true,
                                downloadVideos = listOf(checkNotNull(base.watchVideo)),
                            ),
                            actions = actions {}.copy(onJumpEpisodes = {}),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(width.dp, 760.dp),
                        )
                    }
                }
            }
        }
        val choices = listOf(null) + UserAnimeListMark.displayOrder
        for (size in listOf(240, 280, 320, 359, 360, 390, 480, 599, 600, 840, 1200)) {
            for (choice in if (size == 390) choices else listOf(UserAnimeListMark.Watched)) {
                compose.runOnIdle {
                    width = size
                    status = choice
                }
                val poster = compose.onNodeWithContentDescription("Fixture").getUnclippedBoundsInRoot()
                val heading = compose.onNodeWithText("Fixture").getUnclippedBoundsInRoot()
                action(choose).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, selectedLabel))
                assertHeroActions(size, poster, heading, watch, episodes, stripLabels)
            }
        }
    }

    @Test fun wideOverviewSpansBothColumnsForShortAndLongDescriptions() {
        var description by mutableStateOf("Short synopsis")
        lateinit var watch: String
        lateinit var reset: String
        lateinit var views: String
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    val base = model(true, true)
                    watch = uiText(UiStringKey.Watch5af041)
                    reset = uiText(UiStringKey.ResetWatchProgress)
                    views = localizedViews(17_000_000L)
                    Box(Modifier.requiredWidth(900.dp).verticalScroll(rememberScrollState())) {
                        DetailsHeroLayout(
                            model = base.copy(
                                details = base.details.copy(
                                    description = description, year = 2025, rating = 8.2, views = 17_000_000L,
                                    otherTitles = listOf("Alternative title"),
                                    genreTags = listOf(FilterOption("Фэнтези", "fantasy")),
                                    studios = listOf(FilterOption("Horizon", "1")),
                                    creators = listOf(FilterOption("Мика Хоси", "2")),
                                ),
                                showMarkPanel = true, episodeSummary = "Вышло 3 из 12",
                                episodeAvailabilitySummary = "Доступно 80",
                            ),
                            actions = actions {}.copy(onJumpEpisodes = {}),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(900.dp, 540.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        verifyWideOverview(watch, reset, views, description) { description = it }
    }

    private fun verifyWideOverview(
        watch: String, reset: String, views: String, shortText: String, setDescription: (String) -> Unit,
    ) {
        val line = listOf(views, "Вышло 3 из 12", "Доступно 80").map {
            compose.onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot()
        }
        org.junit.Assert.assertTrue(line.maxOf { it.top } < line.minOf { it.bottom })
        val play = action(watch).getUnclippedBoundsInRoot()
        val controls = action(reset).getUnclippedBoundsInRoot()
        val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        val title = compose.onNodeWithText("Fixture").getUnclippedBoundsInRoot()
        val alternate = compose.onNodeWithText("Alternative title").getUnclippedBoundsInRoot()
        val poster = compose.onNodeWithContentDescription("Fixture").getUnclippedBoundsInRoot()
        assertEquals(poster.top.value, title.top.value, 0.6f)
        assertEquals(868f, (poster.right - title.left).value, 1.2f)
        assertTrue(poster.left >= controls.right + 7.4.dp && alternate.top >= title.bottom)
        listOf(alternate, year, play).forEach { assertEquals(title.left.value, it.left.value, 0.6f) }
        assertTrue(line.all { it.left >= title.left && it.right < poster.left && it.top >= alternate.bottom })
        assertTrue(line.zipWithNext().all { (a, b) -> a.right < b.left })
        assertTrue(year.top >= line.maxOf { it.bottom })
        assertTrue(play.top - year.bottom in 7.4.dp..18.6.dp)
        assertEquals(8f, (controls.top - play.bottom).value, 0.6f)
        val headerBottom = maxOf(controls.bottom, poster.bottom)
        val longText = (1..150).joinToString(" ") { "Word$it" } + "\n\nLast paragraph."
        for (text in listOf(shortText, longText)) {
            compose.runOnIdle { setDescription(text) }
            val overview = compose.onNodeWithText("Об аниме").getUnclippedBoundsInRoot()
            val genre = action("Фэнтези").getUnclippedBoundsInRoot()
            val studio = action("Horizon").getUnclippedBoundsInRoot()
            val director = action("Мика Хоси").getUnclippedBoundsInRoot()
            val bounds = compose.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(overview.top >= headerBottom)
            assertEquals(title.left.value, overview.left.value, 0.6f)
            assertTrue(minOf(studio.top, director.top) >= overview.bottom)
            assertTrue(genre.top >= maxOf(studio.bottom, director.bottom) && bounds.top >= genre.bottom)
            assertEquals(title.left.value, genre.left.value, 0.6f)
            assertEquals(title.left.value, bounds.left.value, 0.6f)
            assertEquals(868f, (bounds.right - bounds.left).value, 1.2f)
            assertEquals(play, action(watch).getUnclippedBoundsInRoot())
            assertEquals(controls, action(reset).getUnclippedBoundsInRoot())
            assertEquals(poster, compose.onNodeWithContentDescription("Fixture").getUnclippedBoundsInRoot())
        }
        verifySynopsisExpansion(longText)
    }

    private fun verifySynopsisExpansion(longText: String) {
        compose.onAllNodes(
            hasText(longText) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        val body = compose.onNodeWithText(longText, useUnmergedTree = true)
        val collapsed = body.getUnclippedBoundsInRoot()
        assertEquals(action("Читать полностью").fetchSemanticsNode().id, action(longText).fetchSemanticsNode().id)
        action(longText).performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText(longText).assertHasNoClickAction()
        val expanded = body.getUnclippedBoundsInRoot()
        assertTrue(expanded.bottom - expanded.top > collapsed.bottom - collapsed.top)
        action("Свернуть").performSemanticsAction(SemanticsActions.OnClick)
        val restored = body.getUnclippedBoundsInRoot()
        assertEquals(collapsed.bottom - collapsed.top, restored.bottom - restored.top)
    }

    @Test fun resumeAndEpisodesStayAboveDownloadShareAndResetWhenAccountActionsAreHidden() {
        var width by mutableStateOf(380.dp)
        lateinit var resume: String
        lateinit var episodes: String
        lateinit var stripLabels: List<String>
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    resume = uiText(UiStringKey.Continue)
                    episodes = uiText(UiStringKey.Episodes)
                    stripLabels = listOf(
                        uiText(UiStringKey.Download), uiText(UiStringKey.ShareAnimeLink), uiText(UiStringKey.ResetWatchProgress),
                    )
                    val base = model(true, true)
                    val video = checkNotNull(base.watchVideo)
                    Box(Modifier.requiredWidth(width)) {
                        DetailsHeroActionPanel(
                            model = base.copy(
                                resumeTarget = HeroResumeTarget(video, 12_000L),
                                canDownload = true, downloadVideos = listOf(video),
                            ),
                            actions = actions {}.copy(onJumpEpisodes = {}),
                        )
                    }
                }
            }
        }
        for (size in listOf(216, 248, 271, 272, 296, 328, 372, 380, 420, 540, 800)) {
            compose.runOnIdle { width = size.dp }
            assertActionRows(minOf(size, 300), resume, episodes, stripLabels)
        }
    }

    @Test fun watchIsClickableBeforeHistoryArrivesAndContinueUsesArrivingProgress() {
        val resume = mutableStateOf<HeroResumeTarget?>(null)
        var watchCalls = 0
        var continuedAt: Long? = null
        var watchText = ""
        var continueText = ""
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    watchText = uiText(UiStringKey.Watch5af041)
                    continueText = uiText(UiStringKey.Continue)
                    DetailsHeroActionPanel(
                        model = model(hasVideo = true, progress = false).copy(resumeTarget = resume.value),
                        actions = actions {}.copy(
                            onPlayVideo = { watchCalls++ },
                            onPlayVideoAt = { _, position -> continuedAt = position },
                        ),
                    )
                }
            }
        }
        action(watchText).assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, watchCalls)
            resume.value = HeroResumeTarget(model(true, false).watchVideo!!, 12_000L)
        }
        action(continueText).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(12_000L, continuedAt) }
    }

    private fun checkReset(hasVideo: Boolean, confirm: Boolean) {
        val progress = mutableStateOf(true)
        var resetCalls = 0
        var watchText = ""
        var resetText = ""
        var shareText = ""
        var confirmText = ""
        var cancelText = ""
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    watchText = uiText(UiStringKey.Watch5af041)
                    resetText = uiText(UiStringKey.ResetWatchProgress)
                    shareText = uiText(UiStringKey.ShareAnimeLink)
                    confirmText = uiText(UiStringKey.Reset)
                    cancelText = uiText(UiStringKey.Cancel)
                    val grid = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE)
                    Column {
                        DetailsHeroActionPanel(
                            model = model(hasVideo, progress.value),
                            actions = actions { resetCalls++ },
                            heroFocusGridState = grid,
                        )
                        DialogActionButton(
                            text = "Poster", onClick = {},
                            modifier = Modifier.testTag("poster").visualFocusGridItem(
                                state = grid, index = DetailsHeroFocusIndex.Poster, vertical = true,
                            ),
                        )
                    }
                }
            }
        }
        action(shareText).assertIsDisplayed().performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        val reset = action(resetText)
        reset.assertIsFocused().performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
        val dialogAction = compose.onNode(hasText(if (confirm) confirmText else cancelText) and hasAnyAncestor(isDialog()))
        dialogAction.performSemanticsAction(SemanticsActions.RequestFocus)
        dialogAction.performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
        compose.runOnIdle { assertEquals(if (confirm) 1 else 0, resetCalls) }
        if (confirm) {
            // Repository progress emission occurs after modal dismissal, not in the click callback.
            compose.runOnIdle { progress.value = false }
            reset.assertDoesNotExist()
            if (hasVideo) {
                action(watchText).assertIsFocused().performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
            }
            action(shareText).assertIsFocused().performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
            compose.onNodeWithTag("poster").assertIsFocused()
        } else {
            reset.assertIsFocused().performKeyInput { keyDown(Key.DirectionUp); keyUp(Key.DirectionUp) }
            action(watchText).assertIsFocused()
        }
    }

    @Test fun emptyDownloadsReceivesFocusAndDpadUpReturnsToNavigation() = checkDownloadsTabs(false)

    @Test fun emptyDownloadsReleasesInterruptedPagerTransition() = checkDownloadsTabs(true)

    private fun checkDownloadsTabs(interruptedTransition: Boolean) {
        val fixture = DownloadsTabs()
        compose.setContent { fixture.Content(interruptedTransition) }
        with(fixture) {
            compose.runOnIdle { entries.value = LoadState.Ready(emptyList()) }
            val empty = compose.onNode(isFocused() and hasText(emptyText))
            empty.assertExists().performKeyInput { keyDown(Key.DirectionUp); keyUp(Key.DirectionUp) }
            compose.onNodeWithContentDescription(downloadsText).assertIsFocused()
            compose.onNodeWithContentDescription(downloadsText).performKeyInput { keyDown(Key.DirectionLeft); keyUp(Key.DirectionLeft) }
            compose.onNodeWithContentDescription(scheduleText).assertIsFocused()
            compose.onNodeWithContentDescription(scheduleText).performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
            compose.runOnIdle { assertEquals(BrowseSection.Schedule, selected) }
            compose.onNodeWithTag("settings").performSemanticsAction(SemanticsActions.RequestFocus)
            compose.onNodeWithTag("settings").performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
            compose.onNodeWithContentDescription(downloadsText).assertIsFocused()
            compose.runOnIdle { nonce.longValue++ }
            empty.assertExists()
        }
    }

    private class DownloadsTabs {
        var emptyText = ""
        var downloadsText = ""
        var scheduleText = ""
        var selected: BrowseSection? = null
        val entries = mutableStateOf<LoadState<List<OfflineAnimeEntry>>>(LoadState.Loading)
        val nonce = mutableLongStateOf(1L)

        @Composable
        fun Content(interruptedTransition: Boolean) {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    emptyText = uiText(me.yummydroid.app.R.string.ux_open_catalog)
                    downloadsText = uiText(me.yummydroid.app.R.string.ui_downloads)
                    scheduleText = uiText(me.yummydroid.app.R.string.preview_schedule)
                    val sections = homeSectionOrder(null)
                    val binding = rememberBrowseFocusBinding(sections)
                    val pager = rememberBrowsePagerRuntime(sections.lastIndex, BrowseSection.Downloads) { sections.size }
                    LaunchedEffect(Unit) {
                        if (interruptedTransition) {
                            pager.transitionFocusSourcePage = 0
                            pager.programmaticScrollTarget = 1
                        }
                    }
                    val requestTabs = {
                        binding.runtime.requestSectionTabsFocus(
                            BrowseSection.Downloads, true, true, false,
                            binding.sectionFocusRequesters, pager,
                        )
                    }
                    Column {
                        DialogActionButton("Settings", {}, Modifier.testTag("settings").navigationKeyPolicy { event ->
                            event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown && requestTabs()
                        })
                        androidx.compose.foundation.layout.Row {
                            ShelfSectionActions(
                                sections, BrowseSection.Downloads, binding.sectionFocusRequesters, 0,
                                Modifier.weight(1f), { nonce.longValue++ }, { selected = it },
                            )
                        }
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(300.dp)) {
                            DownloadsSection(
                                state = YummyDroidUiState(offlineEntries = entries.value),
                                focusCurrentRequestNonce = nonce.longValue,
                                onClearHistory = {}, onCancelDownload = {}, onPauseDownload = {},
                                onResumeDownload = {}, onOpenAnime = {}, onRetry = {},
                                onRequestSectionTabsFocus = requestTabs,
                            )
                        }
                    }
                }
            }
        }
    }

    @Test fun swipeFromScheduleToDownloadsAndBack() {
        val section = mutableStateOf(BrowseSection.Schedule)
        val settled = mutableStateOf<HomeBrowseBackState?>(null)
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    BrowseScreen(
                        state = YummyDroidUiState(
                            homeSection = section.value,
                            schedule = LoadState.Ready(emptyList()),
                            offlineEntries = LoadState.Ready(emptyList()),
                        ),
                        browseCoordinator = rememberBrowseRootUiCoordinator(
                            rememberLazyGridState(), rememberLazyGridState(), rememberLazyGridState(),
                        ),
                        activeFocusRequestNonce = 0L,
                        onRegisterHomeBackToTopHandler = { _, _ -> },
                        onHomeBrowseBackStateChange = { settled.value = it },
                        onRegisterModalInputActionHandler = {}, onQueryChange = {}, onSearchSubmitted = {},
                        onSearchHistorySelected = {}, onRefresh = {}, onRefreshFilterCatalog = {},
                        onLoadMoreAnime = {}, onBrowseSectionChange = { section.value = it },
                        onFiltersChange = {}, onResetFilters = {}, onOpenSettings = {}, onOpenDownloads = {},
                        onClearDownloadHistory = {}, onCancelDownload = {}, onPauseDownload = {},
                        onResumeDownload = {}, onOpenLogin = {}, onOpenProfile = {},
                        onResumeFromShelf = {}, onOpenAnime = {},
                    )
                }
            }
        }
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(BrowseSection.Downloads, section.value)
            assertEquals(HomeBrowseBackState(BrowseSection.Downloads, true), settled.value)
        }
        compose.onRoot().performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(BrowseSection.Schedule, section.value)
            assertEquals(HomeBrowseBackState(BrowseSection.Schedule, true), settled.value)
        }
    }

    @Test fun yummyIsWatchableButDoesNotOccupyADownloadSlotForTheSameVoice() {
        val hero = model(hasVideo = true, progress = false)
        val frame = checkNotNull(hero.watchVideo).copy(player = "Плеер Yummy", url = "https://yummyplayer.me/player/1/1")
        val alternate = frame.copy(id = 2L, player = "CVH", url = "https://example.test/1.mp4")
        var videos by mutableStateOf(listOf(frame))
        lateinit var result: DetailsContentPresentation
        compose.setContent {
            YummyDroidTheme {
                result = rememberDetailsContentPresentation(DetailsContentModel(
                    details = hero.details, screenUiState = remember { DetailsScreenUiState() },
                    interactive = true, activeFocusRequestNonce = 0, retainedFocusRequestNonce = 0,
                    settings = YummyDroidUiState().settings, videos = LoadState.Ready(videos),
                    selectedGroup = frame.groupKey, auth = AuthUiState(), animeMark = LoadState.Ready(null),
                    detailsExtras = LoadState.Loading, forcedOfflineMode = false, playbackProgress = null,
                    playbackHistory = emptyList(),
                ))
            }
        }
        compose.runOnIdle {
            assertEquals(frame.id, result.watchVideo?.id)
            assertTrue(result.downloadVideos.isEmpty())
            videos = listOf(frame, alternate)
        }
        compose.runOnIdle {
            assertEquals(setOf(frame.id, alternate.id), result.playableVideos.map { it.id }.toSet())
            assertEquals(listOf(alternate.id), result.downloadVideos.map { it.id })
        }
    }

    @Test fun availabilityUsesAllPlayableVoicesAndHidesWhenEveryAiredEpisodeIsPresent() {
        val hero = model(hasVideo = true, progress = false)
        val first = checkNotNull(hero.watchVideo).copy(localPlaybackUrl = "file:///1.mp4")
        val second = first.copy(id = 2L, dubbing = "Other", episode = "2", localPlaybackUrl = "file:///2.mp4")
        val third = first.copy(id = 3L, episode = "3", localPlaybackUrl = "")
        val extra = first.copy(id = 4L, episode = "2.5", localPlaybackUrl = "file:///extra.mp4")
        val videos = LoadState.Ready(listOf(first, second, third, extra))
        var offline by mutableStateOf(false)
        var selected by mutableStateOf(first.groupKey)
        var summary: String? = null
        lateinit var expectedOffline: String
        compose.setContent {
            YummyDroidTheme {
                val content = DetailsContentModel(
                    details = hero.details.copy(episodeAired = 3, episodeCount = 3),
                    screenUiState = remember { DetailsScreenUiState() },
                    interactive = true, activeFocusRequestNonce = 0, retainedFocusRequestNonce = 0,
                    settings = YummyDroidUiState().settings, videos = videos,
                    selectedGroup = selected, auth = AuthUiState(), animeMark = LoadState.Ready(null),
                    detailsExtras = LoadState.Loading, forcedOfflineMode = offline, playbackProgress = null,
                    playbackHistory = emptyList(),
                )
                expectedOffline = uiText(UiStringKey.OfflineEpisodeAvailability, 2)
                summary = rememberDetailsContentPresentation(content).episodeAvailabilitySummary
            }
        }
        compose.runOnIdle {
            assertEquals(null, summary)
            offline = true
        }
        compose.runOnIdle {
            assertEquals(expectedOffline, summary)
            selected = second.groupKey
        }
        compose.runOnIdle { assertEquals(expectedOffline, summary) }
    }

    @Test fun switchingVoiceRefreshesDownloadedSummary() {
        val hero = model(hasVideo = true, progress = false)
        val downloaded = checkNotNull(hero.watchVideo).copy(dubbing = "AniLibria", localPlaybackUrl = "file:///1.mp4")
        val online = downloaded.copy(dubbing = "AniDub", id = 2L, localPlaybackUrl = "")
        val selected = mutableStateOf(downloaded.groupKey)
        var summary: String? = null
        compose.setContent {
            YummyDroidTheme {
                val content = DetailsContentModel(
                    details = hero.details, screenUiState = remember { DetailsScreenUiState() },
                    interactive = true, activeFocusRequestNonce = 0, retainedFocusRequestNonce = 0,
                    settings = YummyDroidUiState().settings, videos = LoadState.Ready(listOf(downloaded, online)),
                    selectedGroup = selected.value, auth = AuthUiState(), animeMark = LoadState.Ready(null),
                    detailsExtras = LoadState.Loading, forcedOfflineMode = false, playbackProgress = null,
                    playbackHistory = emptyList(),
                )
                summary = rememberDetailsContentPresentation(content).downloadedSummary
            }
        }
        compose.runOnIdle {
            assertEquals(true, summary?.endsWith("1"))
            selected.value = online.groupKey
        }
        compose.runOnIdle {
            assertEquals(null, summary)
            selected.value = downloaded.groupKey
        }
        compose.runOnIdle { assertEquals(true, summary?.endsWith("1")) }
    }

    @Test fun marksStayTopRightAndClearOfStatisticsOnCompactAndWidePosters() {
        val width = mutableStateOf(112.dp)
        val anime = Anime(
            id = 1, title = "Fixture", description = "", posterUrl = "", animeUrl = "", year = 2026,
            rating = 9.2, views = 12_500_000, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
        )
        var status = ""
        var favorites = ""
        compose.setContent {
            CompositionLocalProvider(
                LocalAnimeCardMarks provides mapOf(1L to UserAnimeMark(UserAnimeListMark.Watching, true)),
            ) {
                YummyDroidTheme {
                    status = UserAnimeListMark.Watching.localizedTitle()
                    favorites = uiText(UiStringKey.Favorites)
                    Box(Modifier.width(width.value).testTag("card")) {
                        AdaptiveAnimeCard(anime, "2026", null, focused = false, expanded = false)
                    }
                }
            }
        }
        for (size in listOf(112.dp, 136.dp, 194.dp, 240.dp)) {
            compose.runOnIdle { width.value = size }
            val card = compose.onNodeWithTag("card").fetchSemanticsNode().boundsInRoot
            val mark = compose.onNodeWithContentDescription(status).fetchSemanticsNode().boundsInRoot
            val favorite = compose.onNodeWithContentDescription(favorites).fetchSemanticsNode().boundsInRoot
            val stats = compose.onNodeWithContentDescription("Общая оценка: 9.2. Вы ещё не оценили")
                .fetchSemanticsNode().boundsInRoot
            assertEquals(mark.center.x, favorite.center.x, 1f)
            assertEquals(card.right - mark.right, mark.top - card.top, 2f)
            org.junit.Assert.assertTrue(mark.left > stats.right && mark.bottom <= favorite.top)
        }
    }

    @Test fun favoriteKeepsAllFourRoundedCornersWhenSelectedAndFocused() {
        val favorite = mutableStateOf(false)
        var label = ""
        var tint = Color.Transparent
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    label = uiText(R.string.ui_favorites)
                    val colors = MaterialTheme.colorScheme
                    tint = if (favorite.value) colors.primary else colors.onSurface
                    Box(Modifier.width(220.dp)) {
                        TestTitleMarkControls(
                            mark = UserAnimeMark(isFavorite = favorite.value),
                            onSelectListMark = {},
                            onToggleFavorite = { favorite.value = !favorite.value },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        val button = action(label)
        // The shared strip paints a continuous background behind the individual focus rings.
        val resting = button.captureToImage().toPixelMap()
        fun checkCorners(focused: Boolean = false) {
            val image = button.captureToImage().toPixelMap()
            assertEquals(resting.width, image.width)
            assertEquals(resting.height, image.height)
            for (x in listOf(0, image.width - 1)) {
                for (y in listOf(0, image.height - 1)) {
                    val corner = image[x, y]
                    val expected = resting[x, y]
                    assertEquals(expected.red, corner.red, 0.02f)
                    assertEquals(expected.green, corner.green, 0.02f)
                    assertEquals(expected.blue, corner.blue, 0.02f)
                }
            }
            // Android's focusRing draws its highlight over both the icon and the label.
            val iconTint = if (focused) YummyColors.focusOverlay.copy(alpha = 0.22f).compositeOver(tint) else tint
            assertIconBeforeLabel(button, label, iconTint)
        }
        button.assertIsNotSelected()
        checkCorners()
        button.performClick().assertIsSelected()
        checkCorners()
        button.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        checkCorners(focused = true)
        button.performClick().assertIsNotSelected().assertIsFocused()
        checkCorners(focused = true)
    }

    @Test fun statusButtonShowsIconBeforeLabelEvenWhenUnset() {
        val status = mutableStateOf<UserAnimeListMark?>(null)
        val width = mutableStateOf(296.dp)
        var choose = ""
        var label = ""
        var tint = Color.Transparent
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    choose = uiText(R.string.ux_choose_status)
                    label = status.value?.localizedTitle() ?: uiText(R.string.ui_status)
                    val colors = MaterialTheme.colorScheme
                    tint = if (status.value != null) colors.primary else colors.onSurface
                    Box(Modifier.width(width.value)) {
                        TestTitleMarkControls(
                            mark = UserAnimeMark(list = status.value),
                            onSelectListMark = {}, onToggleFavorite = {},
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        val button = action(choose)
        assertIconBeforeLabel(button, label, tint)
        val unset = button.getUnclippedBoundsInRoot()
        assertTrue(unset.right - unset.left < 220.dp)
        assertTrue(unset.bottom - unset.top >= 47.5.dp)
        compose.runOnIdle {
            width.value = 168.dp
            status.value = UserAnimeListMark.Watching
        }
        compose.waitForIdle()
        assertIconBeforeLabel(button, label, tint)
    }

    private fun assertIconBeforeLabel(button: SemanticsNodeInteraction, label: String, tint: Color) {
        val image = button.assertIsDisplayed().captureToImage().toPixelMap()
        val bounds = button.fetchSemanticsNode().boundsInRoot
        val text = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        // The responsive strip places the icon to the left of the text or above it.
        val inset = with(compose.density) { 4.dp.roundToPx() }
        val pixels = (inset until image.width - inset).sumOf { x ->
            (inset until image.height - inset).count { y ->
                if (x + bounds.left >= text.left - 1f && y + bounds.top >= text.top - 1f) return@count false
                val color = image[x, y]
                kotlin.math.abs(color.red - tint.red) < 0.05f &&
                    kotlin.math.abs(color.green - tint.green) < 0.05f &&
                    kotlin.math.abs(color.blue - tint.blue) < 0.05f
            }
        }
        assertTrue("Missing icon before $label", pixels > 10)
    }

    @Test fun widePosterRoutesLeftToPrimaryAndBlocksRight() {
        var watch = ""
        compose.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    watch = uiText(UiStringKey.Watch5af041)
                    Box(Modifier.requiredWidth(900.dp)) {
                        DetailsHeroLayout(
                            model = model(true, false),
                            actions = actions {}.copy(onJumpEpisodes = {}),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(900.dp, 600.dp),
                        )
                    }
                }
            }
        }
        val poster = compose.onNodeWithContentDescription("Fixture")
        poster.performSemanticsAction(SemanticsActions.RequestFocus)
        poster.assertIsFocused().performKeyInput { keyDown(Key.DirectionLeft); keyUp(Key.DirectionLeft) }
        action(watch).assertIsFocused()
        poster.performSemanticsAction(SemanticsActions.RequestFocus)
        poster.assertIsFocused().performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
        poster.assertIsFocused()
    }

    @Test fun wideStatusFollowsPlaybackAndItsPickerStaysOpenAcrossResizes() {
        val selected = mutableStateOf<UserAnimeListMark?>(UserAnimeListMark.Watching)
        var choose = ""
        var watch = ""
        var watched = ""
        val wide = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    choose = uiText(R.string.ux_choose_status)
                    watch = uiText(UiStringKey.Watch5af041)
                    watched = UserAnimeListMark.Watched.localizedTitle()
                    val width = if (wide.value) 760.dp else 360.dp
                    Box(Modifier.requiredWidth(width)) {
                        DetailsHeroLayout(
                            model = model(true, false).copy(
                                showMarkPanel = true,
                                auth = AuthUiState(profile = UserProfile(1, "Local", "")),
                                animeMark = LoadState.Ready(UserAnimeMark(list = selected.value)),
                            ),
                            actions = actions {}.copy(onSelectListMark = { selected.value = it }),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(width, if (wide.value) 600.dp else 800.dp),
                        )
                    }
                }
            }
        }
        val poster = compose.onNodeWithContentDescription("Fixture").getUnclippedBoundsInRoot()
        val play = action(watch).getUnclippedBoundsInRoot()
        val button = compose.onNodeWithContentDescription(choose)
        val mark = button.getUnclippedBoundsInRoot()
        assertEquals(728f, (poster.right - play.left).value, 1.2f)
        assertTrue(poster.left >= mark.right + 7.4.dp)
        assertEquals(play.left.value, mark.left.value, 0.6f)
        assertEquals(8f, (mark.top - play.bottom).value, 0.6f)
        button.performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText(watched).assertIsDisplayed()
        compose.runOnIdle { wide.value = false }
        compose.onNodeWithText(watched).assertIsDisplayed()
        compose.runOnIdle { wide.value = true }
        compose.onNodeWithText(watched).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(UserAnimeListMark.Watched, selected.value) }
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, watched))
    }
}

@Composable
internal fun TestTitleMarkControls(
    mark: UserAnimeMark,
    onSelectListMark: (UserAnimeListMark?) -> Unit,
    onToggleFavorite: () -> Unit,
) {
    DetailsHeroActionPanel(
        model = model(hasVideo = false, progress = false).copy(
            auth = AuthUiState(profile = UserProfile(1, "Local", "")),
            animeMark = LoadState.Ready(mark),
            showMarkPanel = true,
        ),
        actions = actions {}.copy(onSelectListMark = onSelectListMark, onToggleFavorite = onToggleFavorite),
        heroFocusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
    )
}

private fun actions(reset: () -> Unit) = DetailsHeroActions(
    onOpenLogin = {}, onTitleCatalog = { _, _ -> },
    onSelectListMark = {}, onToggleFavorite = {}, onRetry = {}, onSetAnimeRating = {},
    onPlayVideo = {}, onPlayVideoAt = { _, _ -> }, onResolveSampledDownloadQualities = { _, _ -> emptyMap() },
    onDownloadAllVideos = {}, onRegisterModalInputActionHandler = {}, onResetWatchProgress = reset,
)

private fun model(hasVideo: Boolean, progress: Boolean) = DetailsHeroModel(
    details = focusTestDetails(1).copy(
        title = "Fixture", posterUrl = "fixture:poster", episodeAired = 1, episodeCount = 1,
    ),
    interactive = true, activeFocusRequestNonce = 0L,
    watchVideo = if (hasVideo) VideoVariant(
        id = 1, animeId = 1, player = "Fixture", dubbing = "Voice", episode = "1",
        url = "https://example.test/1", index = 1, durationSeconds = null, views = 0,
    ) else null,
    resumeTarget = null, downloadVideos = emptyList(), downloadedSummary = null, episodeSummary = "",
    apiEpisodeCount = 1, auth = AuthUiState(), animeMark = LoadState.Ready(null),
    detailsExtras = LoadState.Loading, showMarkPanel = false, showHeroRating = false,
    defaultDownloadQuality = PreferredQuality.Auto, canDownload = false, hasWatchProgress = progress,
)
