package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.formatRating
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.*
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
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
    @Test fun cancelledResetKeepsResetActionFocused() = checkReset(hasVideo = true, confirm = false)

    @Test fun longTitleDoesNotPushThePosterDownOrLeaveEmptySpaceAboveIt() {
        val title = "Вайолет Эвергарден: Вечность и призрак пера"
        var width by mutableIntStateOf(480)
        var cutout by mutableStateOf<TopCutout?>(null)
        lateinit var choose: String
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    val base = model(true, false)
                    choose = uiText(me.yummydroid.app.R.string.ux_choose_status)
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
            val name = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
            val cover = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
            val mark = action(choose).getUnclippedBoundsInRoot()
            if (size == 320) {
                org.junit.Assert.assertTrue(name.bottom <= cover.top && name.right > cover.left)
            } else {
                assertEquals(name.top.value, cover.top.value, 0.6f)
                org.junit.Assert.assertTrue(name.right <= cover.left)
            }
            assertEquals(8f, (mark.top - cover.bottom).value, 0.6f)
            if (camera != null) {
                val fragments = compose.onAllNodes(
                    hasAnyAncestor(hasText(title)) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
                    useUnmergedTree = true,
                ).assertCountEquals(2)
                val layout = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                fragments[0].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
                assertEquals(1, layout.single().lineCount)
                val first = fragments[0].getUnclippedBoundsInRoot()
                val rest = fragments[1].getUnclippedBoundsInRoot()
                val origin = cover.right + 16.dp - size.dp
                org.junit.Assert.assertTrue(first.right <= origin + camera.left || first.left >= origin + camera.right)
                org.junit.Assert.assertTrue(rest.top >= camera.bottom - 0.6.dp)
                assertEquals(16f, (rest.left - origin).value, 0.6f)
                assertEquals(8f, (cover.left - rest.right).value, 0.6f)
                assertEquals(title, fragments.fetchSemanticsNodes().joinToString("") {
                    it.config[SemanticsProperties.Text].single().text
                })
            }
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
        lateinit var labels: List<String>
        lateinit var favorite: String
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    labels = listOf(UiStringKey.Continue, UiStringKey.Episodes, UiStringKey.Download,
                        UiStringKey.ResetWatchProgress, UiStringKey.ShareAnimeLink).map { uiText(it) }
                    favorite = uiText(UiStringKey.Favorites)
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
            val bounds = labels.map { action(it).getUnclippedBoundsInRoot() }
            val cover = compose.onNodeWithContentDescription(titles[i].first).getUnclippedBoundsInRoot()
            val heart = action(favorite).getUnclippedBoundsInRoot()
            org.junit.Assert.assertTrue("width=$size title=$i, marks=$heart, buttons=$bounds",
                bounds.first().top >= heart.bottom + 7.4.dp)
            org.junit.Assert.assertTrue(bounds.last().right <= cover.right + 0.6.dp)
            if (size == 475) action(labels.first()).assert(hasText(labels.first()))
            bounds.zipWithNext { previous, next ->
                assertEquals(previous.top.value, next.top.value, 0.6f)
                assertEquals("width=$size title=$i, buttons=$bounds", 8f, (next.left - previous.right).value, 0.6f)
                assertEquals(48f, (next.right - next.left).value, 0.6f)
            }
        }
    }

    @Test fun markAndFavoriteStayAlignedWithPosterAtEveryBreakpoint() {
        var width by mutableIntStateOf(390)
        var status by mutableStateOf<UserAnimeListMark?>(null)
        lateinit var choose: String
        lateinit var favorite: String
        lateinit var share: String
        lateinit var watch: String
        lateinit var selectedLabel: String
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    choose = uiText(me.yummydroid.app.R.string.ux_choose_status)
                    favorite = uiText(UiStringKey.Favorites)
                    share = uiText(UiStringKey.ShareAnimeLink)
                    watch = uiText(UiStringKey.Watch5af041)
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
                val mark = action(choose).getUnclippedBoundsInRoot()
                val heart = action(favorite).getUnclippedBoundsInRoot()
                action(choose).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, selectedLabel))
                assertEquals(poster.left.value, mark.left.value, 0.6f)
                assertEquals(poster.right.value, heart.right.value, 0.6f)
                assertEquals(8f, (mark.top - poster.bottom).value, 0.6f)
                assertEquals(8f, (heart.left - mark.right).value, 0.6f)
                assertEquals(48f, (heart.right - heart.left).value, 0.6f)
                org.junit.Assert.assertTrue(mark.right - mark.left >= 47.4.dp)
                assertEquals(heart.top.value, mark.top.value, 0.6f)
                val lastAction = action(share).getUnclippedBoundsInRoot()
                org.junit.Assert.assertTrue(lastAction.right + 7.4.dp <= mark.left || lastAction.top >= mark.bottom + 7.4.dp)
                if (size == 480) {
                    // This column fits all five icons but not a labelled primary action.
                    val play = action(watch).getUnclippedBoundsInRoot()
                    org.junit.Assert.assertTrue(play.top < mark.top)
                    assertEquals(play.top.value, lastAction.top.value, 0.6f)
                    assertEquals(48f, (play.right - play.left).value, 0.6f)
                }
                assertEquals(48f, (lastAction.right - lastAction.left).value, 0.6f)
                assertEquals(48f, (lastAction.bottom - lastAction.top).value, 0.6f)
            }
        }
    }

    @Test fun wideOverviewGroupsStatsAndKeepsShortAndLongDescriptionsBelowActions() {
        var description by mutableStateOf("Short synopsis")
        lateinit var share: String
        lateinit var views: String
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    val base = model(true, true)
                    share = uiText(UiStringKey.ShareAnimeLink)
                    views = localizedViews(17_000_000L)
                    Box(Modifier.requiredWidth(900.dp)) {
                        DetailsHeroLayout(
                            model = base.copy(
                                details = base.details.copy(
                                    description = description, year = 2025, rating = 8.2, views = 17_000_000L,
                                    otherTitles = listOf("Alternative title"),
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
        val line = listOf(views, "Вышло 3 из 12", "Доступно 80").map {
            compose.onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot()
        }
        org.junit.Assert.assertTrue(line.maxOf { it.top } < line.minOf { it.bottom })
        val controls = action(share).getUnclippedBoundsInRoot()
        val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        org.junit.Assert.assertTrue(controls.top > line.maxOf { it.bottom } && controls.top - line.maxOf { it.bottom } <= 16.dp)
        assertEquals(8f, (year.top - controls.bottom).value, 0.6f)
        val longText = (1..150).joinToString(" ") { "Word$it" } + "\n\nLast paragraph."
        for (text in listOf(description, longText)) {
            compose.runOnIdle { description = text }
            val bounds = compose.onNodeWithText(text).getUnclippedBoundsInRoot()
            val gap = bounds.top - year.bottom
            org.junit.Assert.assertTrue("Description gap = $gap", gap in 7.dp..13.dp)
            assertEquals(controls, action(share).getUnclippedBoundsInRoot())
        }
        val fragments = compose.onAllNodes(
            hasAnyAncestor(hasText(longText)) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true,
        ).assertCountEquals(2)
        val beside = fragments[0].getUnclippedBoundsInRoot()
        val below = fragments[1].getUnclippedBoundsInRoot()
        val poster = compose.onNodeWithContentDescription("Fixture").getUnclippedBoundsInRoot()
        org.junit.Assert.assertTrue(beside.right < poster.left)
        org.junit.Assert.assertTrue(below.top >= poster.bottom + 56.dp)
        assertEquals(beside.bottom.value, below.top.value, 0.5f)
        assertEquals(poster.right.value, below.right.value, 0.5f)
        val combined = fragments.fetchSemanticsNodes().joinToString("") {
            it.config[SemanticsProperties.Text].single().text
        }
        assertEquals(longText, combined)
    }

    @Test fun resumeAndAllFourActionsStayGroupedAcrossWindowSizes() {
        var width by mutableStateOf(380.dp)
        lateinit var labels: List<String>
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    labels = listOf(
                        UiStringKey.Continue, UiStringKey.Episodes, UiStringKey.Download,
                        UiStringKey.ResetWatchProgress, UiStringKey.ShareAnimeLink,
                    ).map { uiText(it) }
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
            val bounds = labels.map { action(it).getUnclippedBoundsInRoot() }
            val icons = bounds.drop(1)
            icons.forEach {
                assertEquals(icons.first().top.value, it.top.value, 0.5f)
                assertEquals(48f, (it.right - it.left).value, 0.5f)
            }
            if (size >= 272) {
                assertEquals(bounds.first().top.value, icons.first().top.value, 0.5f)
            } else {
                org.junit.Assert.assertTrue(bounds.first().bottom <= icons.first().top)
            }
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
        val reset = compose.onNodeWithContentDescription(resetText)
        reset.performSemanticsAction(SemanticsActions.RequestFocus)
        reset.assertIsFocused().performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
        val dialogAction = compose.onNodeWithText(if (confirm) confirmText else cancelText)
        dialogAction.performSemanticsAction(SemanticsActions.RequestFocus)
        dialogAction.performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
        compose.runOnIdle { assertEquals(if (confirm) 1 else 0, resetCalls) }
        if (confirm) {
            // Repository progress emission occurs after modal dismissal, not in the click callback.
            compose.runOnIdle { progress.value = false }
            reset.assertDoesNotExist()
            val restored = action(if (hasVideo) watchText else shareText)
            restored.assertIsFocused()
            restored.performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
            compose.onNodeWithTag("poster").assertIsFocused()
        } else {
            reset.assertIsFocused()
            reset.performKeyInput { keyDown(Key.DirectionLeft); keyUp(Key.DirectionLeft) }
            action(watchText).assertIsFocused()
        }
    }

    @Test fun emptyDownloadsReceivesFocusAndDpadUpReturnsToNavigation() = checkDownloadsTabs(false)

    @Test fun emptyDownloadsReleasesInterruptedPagerTransition() = checkDownloadsTabs(true)

    private fun checkDownloadsTabs(interruptedTransition: Boolean) {
        var emptyText = ""
        var downloadsText = ""
        var scheduleText = ""
        var selected: BrowseSection? = null
        val entries = mutableStateOf<LoadState<List<OfflineAnimeEntry>>>(LoadState.Loading)
        val nonce = mutableLongStateOf(1L)
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    emptyText = uiText(me.yummydroid.app.R.string.ux_open_catalog)
                    downloadsText = uiText(me.yummydroid.app.R.string.ui_downloads)
                    scheduleText = uiText(me.yummydroid.app.R.string.preview_schedule)
                    val sections = resolveBrowsePagerSections(isAuthorized = false, forcedOfflineMode = false)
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
            val stats = compose.onNodeWithContentDescription(ratingAccessibilityDescription(formatRating(9.2), null))
                .fetchSemanticsNode().boundsInRoot
            assertEquals(mark.center.x, favorite.center.x, 1f)
            assertEquals(card.right - mark.right, mark.top - card.top, 2f)
            org.junit.Assert.assertTrue(mark.left > stats.right && mark.bottom <= favorite.top)
        }
    }

    @Test fun favoriteKeepsAllFourRoundedCornersWhenSelectedAndFocused() {
        val favorite = mutableStateOf(false)
        val backdrop = Color(0xFF102030)
        var label = ""
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    label = uiText(UiStringKey.Favorites)
                    Box(Modifier.width(220.dp).background(backdrop)) {
                        AnimeMarkSegmentedControl(
                            mark = UserAnimeMark(isFavorite = favorite.value),
                            onSelectListMark = {},
                            onToggleFavorite = { favorite.value = !favorite.value },
                        )
                    }
                }
            }
        }
        val button = action(label)
        fun checkCorners() {
            val image = button.captureToImage().toPixelMap()
            for (x in listOf(0, image.width - 1)) {
                for (y in listOf(0, image.height - 1)) {
                    val corner = image[x, y]
                    // The emulator compositor can shift RGB values by a few levels.
                    assertEquals(backdrop.red, corner.red, 0.02f)
                    assertEquals(backdrop.green, corner.green, 0.02f)
                    assertEquals(backdrop.blue, corner.blue, 0.02f)
                }
            }
            val fill = image[image.width / 2, image.height / 6]
            if (!button.fetchSemanticsNode().config[SemanticsProperties.Focused]) {
                assertEquals(favorite.value, fill.red > 0.7f && fill.green > 0.45f && fill.blue < 0.65f)
            }
        }
        button.assertIsNotSelected()
        checkCorners()
        button.performClick().assertIsSelected()
        checkCorners()
        button.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        checkCorners()
        button.performClick().assertIsNotSelected()
        checkCorners()
    }

    @Test fun statusButtonShowsIconBeforeLabelEvenWhenUnset() {
        val status = mutableStateOf<UserAnimeListMark?>(null)
        val width = mutableStateOf(296.dp)
        var choose = ""
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    choose = uiText(me.yummydroid.app.R.string.ux_choose_status)
                    Box(Modifier.width(width.value)) {
                        AnimeMarkSegmentedControl(
                            mark = UserAnimeMark(list = status.value),
                            onSelectListMark = {}, onToggleFavorite = {},
                        )
                    }
                }
            }
        }
        val button = action(choose)
        fun checkIcon(selected: Boolean) {
            val image = button.assertIsDisplayed().captureToImage().toPixelMap()
            val end = with(compose.density) { (if (selected) 24.dp else 30.dp).roundToPx() }
            val brightPixels = (0 until end).sumOf { x ->
                (image.height / 3 until image.height * 2 / 3).count { y ->
                    val pixel = image[x, y]
                    if (selected) pixel.red > 0.8f && pixel.green < 0.5f && pixel.blue < 0.5f
                    else pixel.red > 0.5f && pixel.green > 0.5f && pixel.blue > 0.5f
                }
            }
            org.junit.Assert.assertTrue("Missing leading status icon", brightPixels > 10)
        }
        checkIcon(false)
        val unset = button.getUnclippedBoundsInRoot()
        org.junit.Assert.assertTrue(unset.right - unset.left < 220.dp)
        org.junit.Assert.assertTrue(unset.bottom - unset.top >= 47.5.dp)
        compose.runOnIdle {
            width.value = 168.dp
            status.value = UserAnimeListMark.Watching
        }
        checkIcon(true)
    }

    @Test fun posterHasSpaceBeforeStatusAndPickerChangesTheMark() {
        val selected = mutableStateOf(UserAnimeListMark.Watching)
        var choose = ""
        var watched = ""
        val wide = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    choose = uiText(me.yummydroid.app.R.string.ux_choose_status)
                    watched = UserAnimeListMark.Watched.localizedTitle()
                    DetailsHeroLayout(
                        model = model(true, false).copy(
                            showMarkPanel = true,
                            auth = AuthUiState(profile = UserProfile(1, "Local", "")),
                            animeMark = LoadState.Ready(UserAnimeMark(list = selected.value)),
                        ),
                        actions = actions {}.copy(onSelectListMark = { selected.value = it }),
                        focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                        geometry = if (wide.value) {
                            resolveDetailsHeroLayoutGeometry(760.dp, 600.dp).copy(posterWidth = 168.dp)
                        } else resolveDetailsHeroLayoutGeometry(360.dp, 800.dp),
                    )
                }
            }
        }
        val poster = compose.onNodeWithContentDescription("Fixture").fetchSemanticsNode().boundsInRoot
        val button = compose.onNodeWithContentDescription(choose)
        val gap = button.fetchSemanticsNode().boundsInRoot.top - poster.bottom
        assertEquals(with(compose.density) { 8.dp.toPx() }, gap, 2f)
        button.performClick()
        compose.onNodeWithText(watched).assertIsDisplayed()
        compose.runOnIdle { wide.value = false }
        compose.onNodeWithText(watched).assertIsDisplayed()
        compose.runOnIdle { wide.value = true }
        compose.onNodeWithText(watched).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(UserAnimeListMark.Watched, selected.value) }
    }

    private fun actions(reset: () -> Unit) = DetailsHeroActions(
        onOpenLogin = {}, onGenreFilterSelected = { _, _ -> }, onYearFilterSelected = { _, _ -> },
        onStudioFilterSelected = { _, _ -> }, onCreatorFilterSelected = { _, _ -> },
        onSelectListMark = {}, onToggleFavorite = {}, onRetry = {}, onSetAnimeRating = {},
        onPlayVideo = {}, onPlayVideoAt = { _, _ -> }, onResolveSampledDownloadQualities = { _, _ -> emptyMap() },
        onDownloadAllVideos = {}, onRegisterModalInputActionHandler = {}, onResetWatchProgress = reset,
    )

    private fun model(hasVideo: Boolean, progress: Boolean) = DetailsHeroModel(
        details = AnimeDetails(
            id = 1, title = "Fixture", otherTitles = emptyList(), description = "", posterUrl = "",
            backdropUrl = null, year = null, rating = null, views = 0, status = "", type = "", minAge = "",
            genreTags = emptyList(), genres = emptyList(), episodeSummary = "", episodeAired = 1,
            episodeCount = 1, nextEpisodeText = "", durationSeconds = 0, ratingDetails = RatingDetails(),
            studios = emptyList(), creators = emptyList(), original = "", commentsCount = 0, listsCount = 0,
            translations = emptyList(), relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = emptyList(),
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
}
