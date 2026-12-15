package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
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
                            resolveDetailsHeroLayoutGeometry(760.dp, 600.dp).copy(posterWidth = 168.dp, markMaxWidth = 168.dp)
                        } else resolveDetailsHeroLayoutGeometry(360.dp, 800.dp),
                    )
                }
            }
        }
        val poster = compose.onNodeWithContentDescription("Fixture").fetchSemanticsNode().boundsInRoot
        val button = compose.onNodeWithContentDescription(choose)
        val gap = button.fetchSemanticsNode().boundsInRoot.top - poster.bottom
        assertEquals(with(compose.density) { 12.dp.toPx() }, gap, 2f)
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
