package me.yummydroid.app.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Rect
import android.view.DisplayCutout
import android.view.View
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.runtime.LaunchedEffect
import me.yummydroid.app.InputAction
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.MainActivityInputRouter
import me.yummydroid.app.watchHistoryProgress
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import java.io.File
import me.yummydroid.app.AppRoute
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.DownloadQueueSnapshot
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadTaskUi
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Offline visual audit only: no action can start an app runtime or provider request. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class GuiAuditRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun phone_catalog_ready() = phone("phone-catalog-ready", catalog(), "Fixture Anime 1")
    @Test fun phone_catalog_error() = phone("phone-catalog-error", catalog().copy(featured = LoadState.Error("Offline fixture error")), "Offline fixture error")
    @Test fun phone_catalog_empty() = phone("phone-catalog-empty", catalog().copy(featured = LoadState.Ready(emptyList())))
    @Test fun phone_history_empty() = phone("phone-history-empty", catalog().copy(homeSection = BrowseSection.History))
    @Test fun phone_downloads_queue() = phone("phone-downloads-queue", catalog().copy(
        homeSection = BrowseSection.Downloads, offlineEntries = LoadState.Ready(emptyList()),
        downloadQueue = DownloadQueueSnapshot(listOf(downloadTask())),
    ), "Episode 1")

    @Test @Config(qualifiers = "ru-rRU-w320dp-h568dp-mdpi")
    fun narrowDownloadPlanKeepsShortLabelsOnOneLine() {
        val plan = downloadTask().copy(isBatchSummary = true, state = DownloadTaskState.Completed, progress = 1f)
        val state = catalog().copy(
            homeSection = BrowseSection.Downloads, offlineEntries = LoadState.Ready(emptyList()),
            downloadQueue = DownloadQueueSnapshot(listOf(plan)),
        )
        auditScenes(listOf(Scene("320x568-download-plan", state, 320, 568)))
        fun checkRow(left: String, right: String) {
            val label = compose.onNodeWithText(left, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val action = compose.onNodeWithText(right, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue("$label and $action", label.right < action.left &&
                label.top < action.bottom && action.top < label.bottom)
        }
        checkRow(compose.activity.getString(UiStringKey.DownloadPlans.resId), compose.activity.getString(UiStringKey.Clear.resId))
        checkRow(plan.title, compose.activity.getString(plan.state.titleRes))
    }

    @Test fun phone_details_video_error() {
        phone("phone-details-video-error", catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(details()),
            videos = LoadState.Error("Offline video error"),
        ))
        compose.onNodeWithText("Offline video error").assertIsDisplayed().assertHeightIsAtLeast(16.dp)
    }

    @Test fun phone_details_extras_error() {
        phone("phone-details-extras-error", catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(details()),
            videos = LoadState.Ready(emptyList()), detailsExtras = LoadState.Error("Offline extras error"),
        ))
        compose.onNodeWithText("Offline extras error").assertIsDisplayed().assertHeightIsAtLeast(16.dp)
    }

    @Test fun phone_details_large_title() {
        phone("phone-details-1181-variants", catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(details()),
            videos = LoadState.Ready((1..1181).map(::video)), selectedVideoGroup = video(1).groupKey,
        ), "Fixture Anime")
        val poster = compose.onNodeWithContentDescription("Fixture Anime").getUnclippedBoundsInRoot()
        val progress = compose.onNodeWithText("Доступно 1181").getUnclippedBoundsInRoot()
        val controls = compose.onNodeWithContentDescription("Поделиться").getUnclippedBoundsInRoot()
        val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        val duration = compose.onNodeWithText("23:20").getUnclippedBoundsInRoot()
        assertEquals(8.dp, controls.top - progress.bottom)
        assertTrue(controls.right + 8.dp <= poster.left && year.top >= controls.bottom + 8.dp)
        assertTrue(duration.top >= poster.bottom || duration.right + 8.dp <= poster.left)
    }

    @Test @Config(qualifiers = "w600dp-h700dp-mdpi")
    fun detailsGenresWidenMidGroupBelowPoster() {
        val genres = listOf("Сёнэн", "Комедия", "Приключения", "Фэнтези", "Повседневность",
            "Психология", "Сверхъестественное", "Романтика").map { FilterOption(it, it) }
        val anime = details().copy(
            otherTitles = listOf("The alternate title of this series is long enough to span two lines"),
            genreTags = genres, studios = listOf(FilterOption("Studio Bind", "1")),
            creators = listOf(FilterOption("Сибуя Рёсукэ", "2")),
            description = "Сюжет сериала. ".repeat(20),
        )
        val state = catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(anime),
            videos = LoadState.Ready((1..24).map(::video)), selectedVideoGroup = video(1).groupKey,
        )
        auditScenes(listOf(Scene("details-genres-wrap", state, 600, 700)))
        val poster = compose.onNodeWithContentDescription(anime.title).getUnclippedBoundsInRoot()
        val chips = genres.map { compose.onNodeWithText(it.title).getUnclippedBoundsInRoot() }
        assertTrue("Poster $poster, genres $chips", chips.first().top < poster.bottom &&
            chips.any { it.top >= poster.bottom && it.right > poster.left })
        assertTrue(chips.all { it.right <= poster.right && (it.top >= poster.bottom || it.right < poster.left) })
        val studio = compose.onNodeWithText("Studio Bind").getUnclippedBoundsInRoot()
        assertTrue(studio.top >= chips.last().bottom && studio.bottom <=
            compose.onNodeWithText(anime.description.trim()).getUnclippedBoundsInRoot().top)
    }

    @Test @Config(qualifiers = "w476dp-h900dp-port-420dpi")
    fun phoneTitlesAndRatingsUseSpaceBelowPosterAndMarks() {
        val title = "Забота об одарённой девушке: В престижной школе, полной высококлассных учеников, " +
            "я буду тайно заботиться о самой красивой девушке (не имеющей никаких жизненных навыков)"
        val names = listOf(
            "Rich Girl Caretaker: I'm Secretly the Caregiver of the Most Popular Girl in This Rich Kid School",
            "Saijo no Osewa: Takane no Hana darake na Meimonkou de, Gakuin Ichi no Ojousama " +
                "(Seikatsu Nouryoku Kaimu) wo Kagenagara Osewa suru Koto ni Narimashita",
        )
        val anime = details().copy(
            title = title, otherTitles = names, rating = 7.3, views = 2_500_000L, listsCount = 19_700,
            ratingDetails = RatingDetails(shikimori = 6.7, myAnimeList = 6.9),
            episodeCount = 12, episodeAired = 12, episodeSummary = "12 / 12",
        )
        val state = mutableStateOf(catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(anime),
            auth = me.yummydroid.app.AuthUiState(profile = me.yummydroid.app.data.UserProfile(1, "Fixture", "")),
            cardAnimeMarksReady = true, animeMark = LoadState.Ready(null),
            videos = LoadState.Ready((1..12).map(::video)), selectedVideoGroup = video(1).groupKey,
        ))
        lateinit var window: View
        compose.setContent {
            YummyDroidTheme {
                window = LocalView.current
                androidx.compose.material3.Surface(
                    modifier = Modifier.requiredSize(with(compose.density) { 1248.toDp() }, 900.dp),
                    color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                ) {
                    YummyDroidApp(state.value, false, false, 0, noOpActions())
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        val alternate = names.joinToString("  ·  ")
        capture("phone-long-title-ratings", 1250, 2363, setOf(title, alternate))
        fun checkWrap(posterName: String, text: String, cameraLeft: Int? = null) {
            val poster = compose.onNodeWithContentDescription(posterName).getUnclippedBoundsInRoot()
            val heart = compose.onNodeWithContentDescription("Любимые").getUnclippedBoundsInRoot()
            val fragments = compose.onAllNodes(
                hasAnyAncestor(hasText(text)) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            assertTrue("Expected a narrow and a wide part of $text", fragments.size >= 2)
            assertEquals(text, fragments.joinToString("") {
                it.config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
            })
            if (cameraLeft != null) {
                assertEquals(3, fragments.size)
                assertTrue(fragments.first().boundsInRoot.right <= cameraLeft)
            }
            with(compose.density) {
                assertTrue(fragments.dropLast(1).all { it.boundsInRoot.right.toDp() < poster.left })
                assertTrue(fragments.last().boundsInRoot.top.toDp() >= heart.bottom)
                assertEquals(poster.right.value, fragments.last().boundsInRoot.right.toDp().value, 0.6f)
            }
        }
        checkWrap(title, alternate)
        val ratings = listOf("7.3", "6.7", "6.9").map {
            compose.onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot()
        }
        assertTrue("Ratings $ratings", ratings.maxOf { it.top } < ratings.minOf { it.bottom })
        try {
            setTopCamera(window, Rect(589, 0, 659, 104))
            capture("phone-long-title-camera", 1250, 2363, setOf(title, alternate))
            val longer = "$title $title"
            compose.runOnIdle {
                state.value = state.value.copy(details = LoadState.Ready(anime.copy(title = longer, otherTitles = emptyList())))
            }
            compose.mainClock.advanceTimeBy(300)
            checkWrap(longer, longer, cameraLeft = 589)
        } finally {
            setTopCamera(window, null)
        }
    }

    @Test @Config(qualifiers = "w933dp-h704dp-land-420dpi")
    fun wideTitleReclaimsFirstLineWhenCameraMovesToPoster() {
        val title = "О моём перерождении в слизь 4"
        val anime = details().copy(
            title = title, rating = 8.9, views = 14_000_000L, listsCount = 46_200,
            episodeCount = 24, episodeAired = 24, episodeSummary = "24 / 24",
            otherTitles = listOf("Tensei shitara Slime Datta Ken 4th Season", "Tensura 4",
                "That Time I Got Reincarnated as a Slime Season 4"),
            genreTags = listOf("Сёнэн", "Комедия", "Приключения", "Фэнтези", "Экшен", "Исекай").map { FilterOption(it, it) },
            studios = listOf(FilterOption("8bit", "1")), creators = listOf(FilterOption("Цуда Наокацу", "2")),
            description = "Offline synopsis. ".repeat(48),
        )
        val state = catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(anime),
            auth = me.yummydroid.app.AuthUiState(profile = me.yummydroid.app.data.UserProfile(1, "Fixture", "")),
            cardAnimeMarksReady = true, animeMark = LoadState.Ready(null),
            videos = LoadState.Ready((1..24).map(::video)), selectedVideoGroup = video(1).groupKey,
        )
        lateinit var window: View
        compose.setContent {
            YummyDroidTheme {
                window = LocalView.current
                androidx.compose.material3.Surface(
                    modifier = Modifier.requiredSize(with(compose.density) { 2448.toDp() }, 704.dp),
                    color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                ) {
                    YummyDroidApp(state, false, false, 0, noOpActions())
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        fun heading() = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
        try {
            // A re-centred cover outline truncates the first line at the middle of the inner screen.
            setTopCamera(window, Rect(1189, 0, 1259, 104))
            capture("wide-title-centred-camera", 2449, 1848, setOf(title))
            val wrapped = heading()
            assertTrue("Centre camera must force a wrap: $wrapped", wrapped.bottom - wrapped.top >= 70.dp)
            setTopCamera(window, Rect(1823, 18, 1901, 96))
            val single = heading()
            val poster = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            compose.onNodeWithText(title).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(1, layouts.single().lineCount)
            assertEquals(title.length, layouts.single().getLineEnd(0))
            assertTrue("Title $single, poster $poster", single.right < poster.left &&
                single.right <= with(compose.density) { 1823.toDp() } &&
                poster.top >= with(compose.density) { 96.toDp() })
            val play = compose.onNodeWithText("Смотреть").getUnclippedBoundsInRoot()
            val rating = compose.onNodeWithText("8.9", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
            assertEquals(8f, (play.top - rating.bottom).value, 0.6f)
            assertEquals(8f, (year.top - play.bottom).value, 0.6f)
            capture("wide-title-inner-camera", 2449, 1848, setOf(title))
        } finally {
            setTopCamera(window, null)
        }
    }

    @Test fun phone_settings() = dialog(DialogScene.Settings)
    @Test fun phone_search() = dialog(DialogScene.Search)
    @Test fun phone_next_title() = dialog(DialogScene.NextTitle)

    @Test @Config(qualifiers = "w640dp-h280dp-land-mdpi")
    fun shortSettings() = dialog(DialogScene.Settings, 640, 280)

    @Test @Config(qualifiers = "w320dp-h568dp-mdpi")
    fun narrowSearch() = dialog(DialogScene.Search, 320, 568)

    @Test fun phone_rating_styles() {
        compose.setContent {
            YummyDroidTheme {
                androidx.compose.material3.Surface(Modifier.requiredSize(360.dp, 800.dp)) {
                    androidx.compose.foundation.layout.Column(
                        Modifier.padding(20.dp),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(20.dp),
                    ) {
                        androidx.compose.material3.Text("Без оценки / Оценено")
                        for (rating in listOf(4.8, 6.4, 8.2)) {
                            androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(24.dp)) {
                                HeroRatingBadge(rating, enabled = false, onClick = {}, heroFocusGridState = null)
                                HeroRatingBadge(rating, userRating = 8, enabled = false, onClick = {}, heroFocusGridState = null)
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        capture("phone-rating-styles", 360, 800, setOf("Ваша оценка: 8"))
    }

    @Test fun phone_history_rated() = phone("phone-history-rated", catalog().copy(
        homeSection = BrowseSection.History, historyAnime = LoadState.Ready(listOf(anime(1))),
        auth = me.yummydroid.app.AuthUiState(profile = me.yummydroid.app.data.UserProfile(1, "Fixture", "")),
        cardAnimeMarksReady = true, cardAnimeRatings = mapOf(1L to 8),
    ), "Ваша оценка: 8")

    @Test fun phone_schedule_rated_without_general_score() = phone("phone-schedule-rated", catalog().copy(
        homeSection = BrowseSection.Schedule,
        schedule = LoadState.Ready(listOf(me.yummydroid.app.data.ScheduleAnime(
            anime(1).copy(rating = null), 3, 12,
            java.time.Instant.now().epochSecond - 60L, java.time.Instant.now().epochSecond + 3600L,
        ))),
        auth = me.yummydroid.app.AuthUiState(profile = me.yummydroid.app.data.UserProfile(1, "Fixture", "")),
        cardAnimeMarksReady = true, cardAnimeRatings = mapOf(1L to 8),
    ), "Ваша оценка: 8")

    @OptIn(ExperimentalTestApi::class)
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun episodePickerKeepsHorizontalFocusOnVisiblePagerControls() {
        val state = catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(details()),
            videos = LoadState.Ready((1..41).map(::video)), selectedVideoGroup = video(1).groupKey,
        )
        val actions = noOpActions()
        lateinit var jump: String
        lateinit var previous: String
        lateinit var next: String
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            YummyDroidTheme {
                jump = uiText(me.yummydroid.app.R.string.ux_jump_episode)
                previous = uiText(UiStringKey.Previous)
                next = uiText(UiStringKey.Next6ff11d)
                YummyDroidApp(state, false, false, 0, actions)
            }
        }
        compose.mainClock.advanceTimeBy(600)
        fun press(key: Key, expected: String) {
            compose.onNode(isFocused()).performKeyInput { pressKey(key) }
            compose.mainClock.advanceTimeBy(600)
            compose.onNodeWithContentDescription(expected).assertIsFocused().assertIsDisplayed()
        }
        compose.onNodeWithContentDescription(jump).performScrollTo()
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        press(Key.DirectionRight, next)
        press(Key.DirectionLeft, jump)
        press(Key.DirectionLeft, jump)
        press(Key.DirectionRight, next)
        press(Key.Enter, next)
        press(Key.DirectionLeft, jump)
        press(Key.DirectionLeft, previous)
        press(Key.DirectionRight, jump)
        press(Key.DirectionRight, next)
        press(Key.Enter, previous)
        press(Key.DirectionRight, jump)
        press(Key.DirectionRight, jump)
        press(Key.DirectionLeft, previous)
    }

    @Test fun phone_episode_grid_large_title() {
        val videos = (1..1181).map(::video)
        lateinit var labels: List<String>
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    labels = listOf(uiText(UiStringKey.Previous), uiText(me.yummydroid.app.R.string.ux_jump_episode),
                        uiText(UiStringKey.Next6ff11d))
                    androidx.compose.material3.Surface(Modifier.requiredSize(360.dp, 800.dp)) {
                        androidx.compose.foundation.layout.Column {
                            EpisodeGrid(videos, videos, emptyMap(), emptyList(), "audit", false,
                                {}, { _, _ -> }, null, 0, null)
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        capture("phone-episode-grid-1181", 360, 800, setOf("1181"))
        val buttons = labels.map { compose.onNodeWithContentDescription(it).getUnclippedBoundsInRoot() }
        buttons.forEach {
            assertTrue(it.bottom - it.top >= 48.dp && it.right - it.left >= 48.dp)
            assertEquals(buttons.first().top, it.top)
        }
        assertEquals(360f, (buttons.first().left + buttons.last().right).value, 1f)
        buttons.zipWithNext().forEach { (left, right) -> assertEquals(1.dp, right.left - left.right) }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-mdpi")
    fun tv_downloads_empty() = television("tv-downloads-empty", catalog().copy(
        homeSection = BrowseSection.Downloads, offlineEntries = LoadState.Ready(emptyList()),
    ))
    @Test @Config(qualifiers = "w960dp-h540dp-mdpi")
    fun tv_player_loading() = television("tv-player-loading", playerState(LoadState.Loading))
    @Test @Config(qualifiers = "w960dp-h540dp-mdpi")
    fun tv_player_error() = television("tv-player-error", playerState(LoadState.Error("Offline stream unavailable")), "Offline stream unavailable")

    @OptIn(ExperimentalTestApi::class)
    @Test @Config(qualifiers = "w960dp-h540dp-mdpi")
    fun retryCanBeReachedAgainFromToolbarAfterLongError() {
        var label = ""
        var attempts = 0
        val actions = noOpActions(refresh = { attempts++ })
        val state = catalog().copy(featured = LoadState.Error("Network error\n".repeat(80)))
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            YummyDroidTheme {
                label = uiText(UiStringKey.Retry)
                YummyDroidApp(state, false, false, 0, actions)
            }
        }
        compose.mainClock.advanceTimeBy(600)
        val retry = compose.onNodeWithText(label)
        repeat(2) {
            retry.assertIsDisplayed().assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
            retry.assertIsNotFocused()
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
        }
        retry.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals(1, attempts) }
    }

    @Test @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    fun topTabsAndToolsStayInTwoGroupsWithMatchingSpacing() {
        val width = mutableStateOf(456.dp)
        val state = catalog()
        val actions = noOpActions()
        lateinit var labels: List<String>
        compose.setContent {
            YummyDroidTheme {
                labels = listOf(
                    uiText(me.yummydroid.app.R.string.preview_catalog),
                    uiText(me.yummydroid.app.R.string.preview_history),
                    uiText(me.yummydroid.app.R.string.preview_schedule),
                    uiText(me.yummydroid.app.R.string.ui_downloads),
                    uiText(UiStringKey.Search), uiText(UiStringKey.Filters),
                    uiText(UiStringKey.Settings), uiText(UiStringKey.SignIn),
                )
                Column(Modifier.requiredSize(width.value, 360.dp).testTag("toolbarWindow")) {
                    YummyDroidApp(state, false, false, 0, actions)
                }
            }
        }
        for (size in listOf(456, 560, 600, 771, 772, 960, 1280)) {
            compose.runOnIdle { width.value = size.dp }
            val buttons = labels.map { compose.onNodeWithContentDescription(it).getUnclippedBoundsInRoot() }
            val expected = if (size >= 772) 62f else 52f
            buttons.forEach {
                assertEquals(buttons.first().top.value, it.top.value, 0.6f)
                assertEquals(48f, (it.right - it.left).value, 0.6f)
            }
            val (sections, tools) = buttons.chunked(4)
            for (group in listOf(sections, tools)) {
                group.zipWithNext().forEach { (a, b) ->
                    assertEquals("Toolbar step at ${size}dp", expected, (b.left - a.left).value, 0.6f)
                }
            }
            val gap = tools.first().left - sections.last().right
            assertTrue("Groups at ${size}dp", gap.value >= expected - 48f + 7f)
            val window = compose.onNodeWithTag("toolbarWindow").getUnclippedBoundsInRoot()
            val margin = 16f + (expected - 48f) / 2f
            assertEquals(margin, (window.right - tools.last().right).value, 0.6f)
            val logo = if (size - 32 >= 528) ((size - 32) * 0.165f).coerceAtMost(190f) else 0f
            assertEquals(margin + logo, (sections.first().left - window.left).value, 0.6f)
        }
    }

    @Test @Config(qualifiers = "w840dp-h720dp-land-mdpi")
    fun toolbarTracksLateInnerCameraBoundsEvenWhenSafeInsetDoesNotChange() {
        val packageManager = org.robolectric.Shadows.shadowOf(compose.activity.packageManager)
        val hinge = android.content.pm.PackageManager.FEATURE_SENSOR_HINGE_ANGLE
        packageManager.setSystemFeature(hinge, true)
        fun camera(left: Int) = WindowInsets.Builder().setDisplayCutout(
            DisplayCutout(Insets.of(0, 48, 0, 0), null, Rect(left, 4, left + 40, 48), null, null),
        ).build()
        val noCamera = WindowInsets.Builder()
            .setInsetsIgnoringVisibility(WindowInsets.Type.statusBars(), Insets.of(0, 34, 0, 0))
            .setVisible(WindowInsets.Type.statusBars(), false).build()
        val topEdge = WindowInsets.Builder(noCamera).setInsetsIgnoringVisibility(
            WindowInsets.Type.displayCutout(), Insets.of(0, 44, 0, 0)).build()
        // A platform update must reach the toolbar without an unrelated Compose state change.
        val window = object : View(compose.activity) {
            var insets: WindowInsets = noCamera
            override fun getRootWindowInsets(): WindowInsets = insets
            override fun onDraw(canvas: Canvas) {
                val camera = insets.displayCutout?.boundingRectTop ?: return
                canvas.drawCircle(camera.exactCenterX(), camera.exactCenterY(), 16f, android.graphics.Paint())
            }
        }
        val width = mutableStateOf(840.dp)
        val state = catalog()
        val actions = noOpActions()
        lateinit var labels: List<String>
        lateinit var names: List<String>
        compose.setContent {
            androidx.compose.foundation.layout.Box {
                CompositionLocalProvider(LocalView provides window) {
                    YummyDroidTheme {
                        names = listOf(
                            uiText(me.yummydroid.app.R.string.preview_catalog),
                            uiText(me.yummydroid.app.R.string.preview_history),
                            uiText(me.yummydroid.app.R.string.preview_schedule),
                            uiText(me.yummydroid.app.R.string.ui_downloads),
                        )
                        labels = listOf(uiText(UiStringKey.Search), uiText(UiStringKey.Filters),
                            uiText(UiStringKey.Settings), uiText(UiStringKey.SignIn))
                        Column(Modifier.requiredSize(width.value, 720.dp)) {
                            YummyDroidApp(state, false, false, 0, actions)
                        }
                    }
                }
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { window }, modifier = Modifier.requiredSize(width.value, 64.dp),
                )
            }
        }
        fun buttons() = labels.map { compose.onNodeWithContentDescription(it).getUnclippedBoundsInRoot() }
        fun dispatch(insets: WindowInsets) {
            compose.runOnIdle {
                window.insets = insets
                window.invalidate()
                window.viewTreeObserver.dispatchOnPreDraw()
            }
            compose.mainClock.advanceTimeBy(300)
        }
        compose.mainClock.advanceTimeBy(600)
        assertTrue("Cold start: ${buttons()}", buttons().all { it.top == 8.dp })
        val normal = buttons()
        dispatch(topEdge)
        assertEquals(normal, buttons())
        compose.runOnIdle { width.value = 411.dp }
        dispatch(camera(185))
        val folded = buttons()
        assertTrue(folded.first().right <= 185.dp && folded[1].left >= 225.dp)
        compose.runOnIdle { width.value = 616.dp }
        compose.mainClock.advanceTimeBy(300)
        for (left in listOf(16, 94, 139, 200, 220, 284, 340, 403, 456, 525, 558)) {
            dispatch(camera(left))
            val all = names.map { compose.onNodeWithContentDescription(it).getUnclippedBoundsInRoot() } + buttons()
            assertTrue("Cutout $left: $all", all.all { it.top == 8.dp && it.right - it.left == 48.dp &&
                (it.right <= left.dp || it.left >= (left + 40).dp) })
            assertTrue("Order at $left: $all", all.zipWithNext().all { (a, b) -> a.right <= b.left })
            if (left == 200) capture("fold-section-gap", 840, 720)
        }
        compose.runOnIdle { width.value = 840.dp }
        compose.mainClock.advanceTimeBy(300)
        for (left in listOf(601, 690)) {
            dispatch(camera(left))
            val tools = buttons()
            tools.forEach { button ->
                assertTrue("Camera at $left, tools $tools", button.right <= left.dp || button.left >= (left + 40).dp)
                assertEquals(48.dp, button.right - button.left)
                assertEquals(8.dp, button.top)
            }
            assertEquals(817.dp, tools.last().right)
            assertTrue(tools.zipWithNext().all { (a, b) -> a.right < b.left })
            if (left == 601) {
                assertTrue(tools[1].left >= 645.dp)
                capture("fold-inner-toolbar", 840, 720)
            }
        }
        val measured = buttons()
        dispatch(WindowInsets.Builder().build())
        assertEquals(measured, buttons())
        dispatch(noCamera)
        assertEquals(measured, buttons())
        dispatch(topEdge)
        assertEquals(measured, buttons())
        val path = android.graphics.Path().apply { addCircle(620f, 24f, 20f, android.graphics.Path.Direction.CW) }
        val outline = DisplayCutout.Builder().setSafeInsets(Insets.of(0, 44, 0, 0))
            .setBoundingRectTop(Rect(0, 0, 840, 44)).setCutoutPath(path).build()
        dispatch(WindowInsets.Builder(noCamera).setDisplayCutout(outline).build())
        assertTrue("Path only: ${buttons()}", buttons().all { it.top == 8.dp && (it.left >= 640.dp || it.right <= 600.dp) })
        dispatch(camera(601))
        assertTrue(buttons().all { it.top == 8.dp && (it.left >= 641.dp || it.right <= 601.dp) })
        packageManager.setSystemFeature(hinge, false)
        compose.runOnIdle { width.value = 411.dp }
        dispatch(camera(185))
        assertEquals(folded, buttons())
    }

    @Test @Config(qualifiers = "w840dp-h720dp-land-mdpi")
    fun toolbarRereadsDelayedDisplayBoundsWithoutAnotherInsetsOrDisplayEvent() {
        val view = compose.activity.window.decorView
        val display = checkNotNull(view.display)
        val shadow = org.robolectric.Shadows.shadowOf(display)
        val manager = org.robolectric.Shadows.shadowOf(compose.activity.packageManager)
        val hinge = android.content.pm.PackageManager.FEATURE_SENSOR_HINGE_ANGLE
        manager.setSystemFeature(hinge, true)
        val observer = WindowCutouts(view)
        try {
            // Deliberately leave this observer unregistered and the root insets
            // unchanged. Only its scheduled recheck can see the final position.
            compose.runOnIdle {
                observer.refresh()
                observer.onDisplayChanged(display.displayId)
                observer.refresh()
                shadow.setDisplayCutout(DisplayCutout(Insets.of(0, 44, 0, 0), null,
                    Rect(610, 4, 650, 44), null, null))
                assertTrue(observer.snapshot.bounds.isEmpty())
            }
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(120))
            assertEquals(listOf(IntRect(610, 4, 650, 44)), observer.snapshot.bounds)
        } finally {
            observer.onViewDetachedFromWindow(view)
            shadow.setDisplayCutout(null)
            manager.setSystemFeature(hinge, false)
        }
    }

    @Test @Config(qualifiers = "w840dp-h720dp-land-mdpi")
    fun previousPanelCoordinatesAreNotUsedIfBothSourcesStillReportTheCover() {
        val history = CutoutPanelHistory()
        val cover = IntRect(0, 0, 410, 720)
        val inner = IntRect(0, 0, 840, 720)
        val stale = IntRect(185, 0, 225, 44)
        val previous = CutoutSnapshot(cover, bounds = listOf(stale), precise = true)
        assertEquals(null, history.previousBounds(IntSize(410, 720), previous))
        val blocked = history.previousBounds(IntSize(840, 720), previous)
        assertEquals(listOf(stale), blocked)
        assertEquals(IntSize(410, 720), history.previousNativeSize)
        val view = compose.activity.window.decorView
        fun camera(x: Int) = DisplayCutout(Insets.of(0, 44, 0, 0), null, Rect(x, 0, x + 40, 44), null, null)
        fun root(x: Int) = WindowInsets.Builder().setDisplayCutout(camera(x)).build()
        compose.runOnIdle {
            val shadow = org.robolectric.Shadows.shadowOf(checkNotNull(view.display))
            shadow.setDisplayCutout(camera(185))
            val waiting = view.readCutouts(inner, root(185), blocked)
            assertTrue(!waiting.precise && waiting.bounds.none { it == stale })
            assertEquals(blocked, history.previousBounds(IntSize(840, 720), waiting))
            assertEquals(listOf(IntRect(662, 0, 702, 44)), view.readCutouts(inner, root(662), blocked).bounds)
            // The old display bounding box may be rounded differently from
            // the window's or may include only the path and no safe margin.
            shadow.setDisplayCutout(DisplayCutout(Insets.of(0, 44, 0, 0), null,
                Rect(187, 4, 223, 40), null, null))
            assertEquals(listOf(IntRect(662, 0, 702, 44)), view.readCutouts(inner, root(662), blocked).bounds)
            assertEquals(null, history.previousBounds(IntSize(840, 720), waiting, android.view.Surface.ROTATION_90))
            assertEquals(null, history.previousNativeSize)
            shadow.setDisplayCutout(null)
        }
    }

    private fun setTopCamera(window: View, bounds: Rect?) {
        val display = org.robolectric.Shadows.shadowOf(checkNotNull(window.display))
        compose.runOnIdle {
            display.setDisplayCutout(bounds?.let {
                DisplayCutout(Insets.of(0, it.bottom, 0, 0), null, it, null, null)
            })
        }
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle { window.viewTreeObserver.dispatchOnPreDraw() }
        compose.mainClock.advanceTimeBy(300)
    }

    @Test @Config(qualifiers = "w840dp-h720dp-land-mdpi")
    fun toolbarUsesActiveDisplayWhenWindowCutoutsAreMissing() {
        val state = mutableStateOf(catalog())
        val actions = noOpActions()
        lateinit var settings: String
        lateinit var window: View
        compose.setContent {
            YummyDroidTheme {
                window = LocalView.current
                settings = uiText(UiStringKey.Settings)
                YummyDroidApp(state.value, false, false, 0, actions)
            }
        }
        compose.mainClock.advanceTimeBy(600)
        fun settingsBounds() = compose.onNodeWithContentDescription(settings).getUnclippedBoundsInRoot()
        fun camera(left: Int?) = setTopCamera(window, left?.let { Rect(it, 4, it + 40, 44) })
        val original = settingsBounds()
        val left = original.left.value.toInt()
        camera(left)
        assertTrue("Display camera at $left, settings ${settingsBounds()}", settingsBounds().right <= left.dp ||
            settingsBounds().left >= (left + 40).dp)
        camera(null)
        assertEquals(original, settingsBounds())
        compose.runOnIdle {
            state.value = state.value.copy(forcedOfflineMode = true, offlineEntries = LoadState.Ready(emptyList()))
        }
        compose.mainClock.advanceTimeBy(400)
        val offline = settingsBounds()
        assertEquals(769.dp, offline.left)
        camera(732)
        val moved = settingsBounds()
        assertTrue("Offline settings $moved", moved.right <= 732.dp || moved.left >= 772.dp)
        assertEquals(48.dp, moved.right - moved.left)
        camera(null)
        assertEquals(offline, settingsBounds())
    }

    @Test
    fun lastCatalogRowUsesExtraSpaceOnlyAfterSwitchingToKeyboard() {
        val state = longSection(BrowseSection.Catalog, shelf = false, offline = false)
            .copy(featuredPaging = PagingUiState(canLoadMore = false))
        lateinit var mode: androidx.compose.ui.input.InputModeManager
        compose.setContent {
            mode = LocalInputModeManager.current
            YummyDroidTheme { YummyDroidApp(state, false, false, 0, noOpActions()) }
        }
        compose.mainClock.advanceTimeBy(600)
        val grid = compose.onNode(hasScrollToIndexAction() and
            SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
        val last = compose.onNodeWithText("Fixture Anime 96")
        grid.performScrollToIndex(95)
        compose.mainClock.advanceTimeBy(600)
        val touchBottom = last.assertIsDisplayed().getUnclippedBoundsInRoot().bottom
        assertTrue("Unexpected space below the last card: $touchBottom", touchBottom in 660.dp..732.dp)
        compose.runOnIdle { mode.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.advanceTimeBy(100)
        grid.performScrollToIndex(95)
        last.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.mainClock.advanceTimeBy(800)
        val focused = last.assertIsDisplayed().assertIsFocused().getUnclippedBoundsInRoot()
        assertTrue("Last row did not center: $focused", focused.bottom < touchBottom - 120.dp)
    }

    @Test
    fun lateShelfIsVisibleAtCatalogStart() = checkLateShelf()

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun lateShelfIsVisibleAtCatalogStartWithDpad() = checkLateShelf(keyboard = true)

    @Test
    fun lateShelfPreservesFirstRowOffset() = checkLateShelf(scrollToIndex = 0)

    @Test
    fun lateShelfPreservesScrolledCatalog() = checkLateShelf(scrollToIndex = 48)

    private fun checkLateShelf(keyboard: Boolean = false, scrollToIndex: Int? = null) {
        val progress = watchHistoryProgress(99, 2, updatedAtMs = 10)
        val state = mutableStateOf(catalog().copy(featured = LoadState.Ready((1L..80L).map(::anime))))
        val actions = noOpActions()
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { if (keyboard) mode.requestInputMode(InputMode.Keyboard) }
            YummyDroidTheme { YummyDroidApp(state.value, false, false, 0, actions) }
        }
        compose.onNodeWithText("Fixture Anime 1").assertIsDisplayed()
        if (scrollToIndex != null) {
            catalogGrid().performScrollToIndex(scrollToIndex)
                .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 32f) }
        }
        val card = compose.onNodeWithText("Fixture Anime ${(scrollToIndex ?: 0) + 1}")
        val before = card.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { state.value = state.value.copy(shelfResume = progress) }
        val shelf = compose.onNodeWithText(progress.animeTitle)
        if (scrollToIndex != null) {
            assertEquals(before, card.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
            if (scrollToIndex == 0) {
                // The grid now extends behind the floating toolbar. A late shelf can
                // peek through that region but must not enter the unobstructed area.
                val gridTop = catalogGrid().fetchSemanticsNode().boundsInRoot.top
                val toolbar = shelfInsets(topTabs = false, showSections = true, hasQuery = false)
                val toolbarHeight = with(compose.density) { toolbar.calculateTopPadding().toPx() }
                compose.onAllNodesWithText(progress.animeTitle).fetchSemanticsNodes().forEach {
                    assertTrue(it.boundsInRoot.bottom <= gridTop + toolbarHeight)
                }
                catalogGrid().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, toolbarHeight) }
            }
            shelf.assertIsNotDisplayed()
        } else {
            shelf.assertIsDisplayed()
            assertTrue(card.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top > before)
        }
    }

    @Test
    fun shelfIgnoresCatalogFiltersButHidesDuringSearch() {
        val progress = watchHistoryProgress(9, 2, updatedAtMs = 10)
        val filtered = catalog().copy(shelfResume = progress, filters = BrowseFilters(genres = setOf("1")))
        val state = mutableStateOf(filtered)
        val opened = mutableListOf<Long>()
        val actions = noOpActions(resume = { opened.add(it) })
        compose.setContent {
            YummyDroidTheme { YummyDroidApp(state.value, false, false, 0, actions) }
        }
        val shelf = compose.onNodeWithText(progress.animeTitle)
        shelf.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(progress.animeId), opened)
            state.value = filtered.copy(searchQuery = "Fixture", searchResults = filtered.featured)
        }
        shelf.assertDoesNotExist()
        compose.runOnIdle { state.value = filtered }
        shelf.assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w480dp-h240dp-land-mdpi")
    fun shelfSurvivesLoadingFailureAndEmptyCatalog() {
        val progress = watchHistoryProgress(9, 2, updatedAtMs = 10)
        val state = mutableStateOf(catalog().copy(shelfResume = progress))
        val opened = mutableListOf<Long>()
        val actions = noOpActions(resume = { opened.add(it) })
        var retry = ""
        compose.setContent {
            YummyDroidTheme {
                retry = uiText(UiStringKey.Retry)
                YummyDroidApp(state.value, false, false, 0, actions)
            }
        }
        for (result in listOf(LoadState.Loading, LoadState.Error("Unavailable"), LoadState.Ready(emptyList()), catalog().featured)) {
            compose.runOnIdle { state.value = state.value.copy(featured = result) }
            compose.mainClock.advanceTimeBy(450)
            compose.onNodeWithText(progress.animeTitle).performScrollTo().assertIsDisplayed().performClick()
            if (result is LoadState.Error) {
                compose.onNodeWithText(retry).performScrollTo().assertIsDisplayed()
            }
        }
        compose.runOnIdle { assertEquals(List(4) { 9L }, opened) }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun dpadBackCatalog() = checkBack(BrowseSection.Catalog)

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun dpadBackWithShelf() = checkBack(BrowseSection.Catalog, shelf = true)

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun dpadBackAsNextPageArrives() = checkBack(BrowseSection.Catalog, appendPage = true)

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun dpadBackHistory() = checkBack(BrowseSection.History)

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun dpadBackSchedule() = checkBack(BrowseSection.Schedule)

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun dpadBackDownloads() = checkBack(BrowseSection.Downloads)

    @Test @Config(qualifiers = "w640dp-h360dp-land-television-xxhdpi")
    fun dpadBackDownloadsAtLargeTvScale() = checkBack(BrowseSection.Downloads)

    @Test fun touchBackCatalog() = checkBack(BrowseSection.Catalog, shelf = true, touch = true)
    @Test fun touchBackHistory() = checkBack(BrowseSection.History, touch = true)
    @Test fun touchBackSchedule() = checkBack(BrowseSection.Schedule, touch = true)
    @Test fun touchBackDownloads() = checkBack(BrowseSection.Downloads, touch = true)
    @Test fun touchBackOfflineDownloads() = checkBack(BrowseSection.Downloads, touch = true, offline = true)

    private fun longSection(section: BrowseSection, shelf: Boolean, offline: Boolean): YummyDroidUiState {
        val cards = (1L..96L).map(::anime)
        val root = catalog().copy(homeSection = section, featured = LoadState.Ready(emptyList()))
        return when (section) {
            BrowseSection.Catalog -> root.copy(
                featured = LoadState.Ready(cards),
                shelfResume = if (shelf) watchHistoryProgress(99, 2, updatedAtMs = 10) else null,
            )
            BrowseSection.History -> root.copy(historyAnime = LoadState.Ready(cards))
            BrowseSection.Schedule -> {
                val noon = java.time.LocalDate.now().atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
                root.copy(schedule = LoadState.Ready(cards.map {
                    me.yummydroid.app.data.ScheduleAnime(it, 3, 12, noon - 60, noon + it.id)
                }))
            }
            BrowseSection.Downloads -> root.copy(
                forcedOfflineMode = offline,
                offlineEntries = LoadState.Ready(emptyList()),
                downloadQueue = DownloadQueueSnapshot(cards.map {
                    downloadTask().copy(id = it.id, animeId = it.id, videoId = it.id, title = it.title)
                }),
            )
        }
    }

    private fun checkBack(
        section: BrowseSection,
        shelf: Boolean = false,
        touch: Boolean = false,
        offline: Boolean = false,
        appendPage: Boolean = false,
    ) {
        val state = mutableStateOf(longSection(section, shelf, offline))
        var handler: ((InputActionEvent) -> Boolean)? = null
        var exits = 0
        var navigations = 0
        val actions = noOpActions(register = { handler = it }, exit = { exits++ }, back = { navigations++ })
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { if (!touch) mode.requestInputMode(InputMode.Keyboard) }
            YummyDroidTheme { YummyDroidApp(state.value, false, false, 0, actions) }
        }
        compose.mainClock.advanceTimeBy(600)
        val first = compose.onNodeWithText("Fixture Anime 1")
        val initial = first.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        if (touch) {
            compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("Fixture Anime 1")) and
                SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
                .performScrollToIndex(48)
        } else {
            repeat(if (section == BrowseSection.Downloads) 14 else 8) {
                compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
            }
        }
        first.assertIsNotDisplayed()
        val back = InputActionEvent(InputAction.Back, followsPointerInput = touch)
        compose.runOnIdle {
            if (touch) {
                assertTrue(checkNotNull(handler)(back))
            } else {
                val router = MainActivityInputRouter().apply { setHandler(checkNotNull(handler)) }
                val down = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK)
                val up = android.view.KeyEvent.changeAction(down, android.view.KeyEvent.ACTION_UP)
                assertEquals(true, router.interceptKeyEvent(down, tvNavigation = true))
                assertEquals(true, router.interceptKeyEvent(up, tvNavigation = true))
            }
            if (appendPage) state.value = state.value.copy(featured = LoadState.Ready((1L..128L).map(::anime)))
        }
        compose.mainClock.advanceTimeBy(800)
        assertEquals(0, exits + navigations)
        assertEquals(initial, first.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
        if (shelf) compose.onNodeWithText("Anime 99").assertIsDisplayed()
        if (touch) {
            first.assertIsNotFocused()
        } else {
            first.assertIsFocused()
            first.performKeyInput { pressKey(Key.DirectionDown) }
            compose.onNode(isFocused()).assertIsDisplayed()
            first.assertIsNotFocused()
            return
        }
        compose.runOnIdle { checkNotNull(handler)(back) }
        val shouldExit = section == BrowseSection.Catalog || offline
        assertEquals(if (shouldExit) 1 else 0, exits)
        assertEquals(if (shouldExit) 0 else 1, navigations)
    }

    private fun catalogGrid() = compose.onNode(
        hasScrollToIndexAction() and
            SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange),
    )

    @Test
    fun backCanExitAfterScrolledCatalogIsReplacedByError() {
        val state = mutableStateOf(catalog().copy(featured = LoadState.Ready((1L..80L).map(::anime))))
        var handler: ((InputActionEvent) -> Boolean)? = null
        var exits = 0
        val actions = noOpActions(register = { handler = it }, exit = { exits++ })
        compose.setContent { YummyDroidTheme { YummyDroidApp(state.value, false, false, 0, actions) } }
        compose.mainClock.advanceTimeBy(500)
        val grid = catalogGrid()
        grid.performScrollToIndex(48)
        compose.runOnIdle { checkNotNull(handler)(InputActionEvent(InputAction.Back, followsPointerInput = true)) }
        compose.mainClock.advanceTimeBy(1200)
        compose.runOnIdle { assertEquals(0, exits) }
        compose.onNodeWithText("Fixture Anime 1").assertIsDisplayed()
        grid.performScrollToIndex(48)
        compose.runOnIdle { state.value = state.value.copy(featured = LoadState.Error("Connection lost")) }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { checkNotNull(handler)(InputActionEvent(InputAction.Back, followsPointerInput = true)) }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { assertEquals(1, exits) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun horizontalArrowsLeaveFilterSearchForApplyWithKeyboardHidden() {
        compose.setContent {
            val mode = LocalInputModeManager.current
            val apply = remember { FocusRequester() }
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    Column {
                        FilterAccordionSection(
                            "genres", "Genres", listOf(me.yummydroid.app.data.FilterOption("Comedy", "1")),
                            emptySet(), "genres", {}, {}, { apply.requestFocusSafely() }, searchable = true,
                        )
                        DialogActionButton("Apply", {}, Modifier.focusRequester(apply))
                    }
                }
            }
        }
        for (key in listOf(Key.DirectionLeft, Key.DirectionRight)) {
            compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused().performKeyInput { pressKey(key) }
            compose.onNodeWithText("Apply").assertIsFocused()
        }
    }

    private fun catalog() = YummyDroidUiState(
        featured = LoadState.Ready(listOf(anime(1), anime(2))), searchResults = LoadState.Ready(emptyList()),
        filterCatalog = LoadState.Ready(me.yummydroid.app.data.FilterCatalog()),
    )
    private fun playerState(stream: LoadState<me.yummydroid.app.data.ResolvedVideoStream>) = catalog().copy(
        route = AppRoute.Player(video(1), "Fixture Anime"), playerStream = stream,
        details = LoadState.Ready(details()), videos = LoadState.Ready((1..8).map(::video)), selectedVideoGroup = video(1).groupKey,
    )
    private fun phone(name: String, state: YummyDroidUiState, expected: String? = null) =
        auditScenes(listOf(Scene(name, state, 360, 800, setOfNotNull(expected))))
    private fun television(name: String, state: YummyDroidUiState, expected: String? = null) =
        auditScenes(listOf(Scene(name, state, 960, 540, setOfNotNull(expected))))

    private fun dialog(scene: DialogScene, width: Int = 360, height: Int = 800) {
        compose.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    androidx.compose.material3.Surface(
                        modifier = Modifier.requiredSize(width.dp, height.dp),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onBackground,
                    ) {
                        when (scene) {
                            DialogScene.Settings -> SettingsDialog(
                                me.yummydroid.app.data.AppSettings(), LoadState.Ready(emptyList()), 42_000_000L,
                                LoadState.Ready(null), {}, { _, _, _ -> }, {}, {}, {}, {}, {}, {},
                            )
                            DialogScene.Search -> SearchDialog(query = "Fixture search", onQueryChange = {}, onDismiss = {})
                            DialogScene.NextTitle -> PlayerNextTitleDialog(me.yummydroid.app.NextTitleSuggestion(1, 1, 2, "Next fixture"), {}, {})
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        val device = if (width == 360) "phone" else "${width}x$height"
        capture("$device-dialog-${scene.name.lowercase()}", width, height, setOf(scene.fixtureText))
    }

    private fun auditScenes(scenes: List<Scene>) {
        val scene = mutableStateOf(scenes.first())
        compose.mainClock.autoAdvance = true
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                screenWidthDp = scene.value.width
                screenHeightDp = scene.value.height
            }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                YummyDroidTheme {
                    androidx.compose.material3.Surface(
                        modifier = Modifier.requiredSize(scene.value.width.dp, scene.value.height.dp),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onBackground,
                    ) {
                        YummyDroidApp(scene.value.state, false, false, 0, noOpActions())
                    }
                }
            }
        }
        scenes.forEach { next ->
            compose.runOnIdle { scene.value = next }
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()
            capture(next.name, next.width, next.height, next.expectedText)
        }
    }

    private fun capture(name: String, width: Int, height: Int, expectedText: Set<String> = emptySet()) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(48))
        compose.waitForIdle()
        val roots = compose.onAllNodes(isRoot()).fetchSemanticsNodes()
        assertTrue("$name must have a rendered semantics root", roots.isNotEmpty())
        val semanticsRoot = roots.last()
        assertTrue("$name root must stay within the requested viewport", semanticsRoot.boundsInRoot.left >= 0f &&
            semanticsRoot.boundsInRoot.top >= 0f && semanticsRoot.boundsInRoot.right <= width.toFloat() &&
                semanticsRoot.boundsInRoot.bottom <= height.toFloat())
        val semantics = roots.joinToString("\n--- WINDOW ---\n") { semanticsDump(it) }
        File("build/reports/gui-audit").mkdirs()
        File("build/reports/gui-audit/$name.txt").writeText(semantics)
        expectedText.forEach { text ->
            assertTrue("$name semantics must include fixture text '$text'", semantics.contains(text))
        }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(48))
        val image = compose.runOnIdle {
            val content = android.view.inspector.WindowInspector.getGlobalWindowViews()
                .lastOrNull { it.isShown && it.width > 0 && it.height > 0 }
                ?: compose.activity.findViewById<View>(android.R.id.content)
            Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888).also { bitmap ->
                content.draw(Canvas(bitmap))
            }
        }
        assertTrue("$name window must fit the mdpi viewport", image.width in 1..width && image.height in 1..height)
        assertTrue("$name must paint a non-blank frame", (0 until image.width step 8).any { x ->
            (0 until image.height step 8).any { y -> image.getPixel(x, y) != 0 }
        })
        val output = File("build/reports/gui-audit").apply { mkdirs() }
        File(output, "$name.txt").writeText(semantics)
        File(output, "$name.png").outputStream().use { stream ->
            assertTrue("$name screenshot must be written", image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream))
        }
    }

    private fun semanticsDump(node: SemanticsNode, depth: Int = 0): String = buildString {
        append("  ".repeat(depth)).append(node.config).append(" bounds=").append(node.boundsInRoot).appendLine()
        node.children.forEach { child -> append(semanticsDump(child, depth + 1)) }
    }

    private data class Scene(
        val name: String,
        val state: YummyDroidUiState,
        val width: Int,
        val height: Int,
        val expectedText: Set<String> = emptySet(),
    )

    private enum class DialogScene(val fixtureText: String) {
        Settings("42"),
        Search("Fixture search"),
        NextTitle("Next fixture"),
    }

    private fun anime(id: Long) = Anime(
        id = id, title = "Fixture Anime $id", description = "Offline render fixture", posterUrl = "", animeUrl = "",
        year = 2025, rating = 8.2, views = 42, status = "ongoing", type = "TV", genres = listOf("Action"), blockedIn = emptyList(),
        episodeAired = 3, episodeCount = 12,
    )

    private fun details() = AnimeDetails(
        id = 1, title = "Fixture Anime", otherTitles = emptyList(), description = "Offline render fixture", posterUrl = "",
        backdropUrl = null, year = 2025, rating = 8.2, views = 42, status = "ongoing", type = "TV", minAge = "16+",
        genreTags = emptyList(), genres = listOf("Action"), episodeSummary = "3 / 12", episodeAired = 3, episodeCount = 12,
        nextEpisodeText = "", durationSeconds = 1_400, ratingDetails = RatingDetails(), studios = emptyList(), creators = emptyList(),
        original = "", commentsCount = 0, listsCount = 0, translations = emptyList(), relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = emptyList(),
    )

    private fun video(id: Int) = VideoVariant(
        id = id.toLong(), animeId = 1, player = "Fixture Player", dubbing = "Fixture Voice", episode = id.toString(),
        url = "", index = id, durationSeconds = 1_400, views = 0,
    )

    private fun downloadTask() = DownloadTaskUi(
        id = 1, animeId = 1, videoId = 1, title = "Fixture Anime", episodeTitle = "Episode 1", progress = .42f,
        state = DownloadTaskState.Running,
    )

    private fun noOpActions(
        refresh: () -> Unit = {},
        resume: (Long) -> Unit = {},
        register: (((InputActionEvent) -> Boolean)?) -> Unit = {},
        exit: () -> Unit = {},
        back: () -> Unit = {},
    ) = YummyDroidAppActions(
        onQueryChange = {}, onSearchSubmitted = {}, onSearchHistorySelected = {}, onRefresh = refresh, onResumeFromShelf = resume, onRefreshFilterCatalog = {}, onLoadMoreAnime = {},
        onBrowseSectionChange = {}, onFiltersChange = {}, onResetFilters = {}, onSettingsChange = {}, onOpenAnime = {}, onOpenAnimeTarget = {},
        onFilterByGenre = { _, _ -> }, onFilterByYear = { _, _ -> }, onFilterByStudio = { _, _ -> }, onFilterByCreator = { _, _ -> },
        onSelectVideoGroup = {}, onPlayVideo = {}, onPlayVideoWithResumeChoice = { _, _ -> }, onPlayVideoAt = { _, _ -> },
        onPlayVideoAtQuality = { _, _, _ -> }, onSelectPlaybackSource = { _, _ -> }, onChoosePlayerResumePosition = {}, onRetryVideo = {},
        onPlaybackFailed = { _, _, _ -> }, onPlaybackStarted = {}, onPlaybackEnded = {}, onPlaybackProgress = { _, _, _ -> },
        onResetAnimeWatchProgress = {}, onEnterPictureInPicture = {}, onLogin = { _, _, _ -> }, onCaptchaSolved = {}, onCaptchaCanceled = {},
        onLogout = {}, onConfirmLocalWatchHistoryMerge = {}, onDismissLocalWatchHistoryMerge = {}, onOpenLibraryFilter = {}, onSelectAnimeListMark = {},
        onToggleFavorite = {}, onSetAnimeRating = {}, onAddAnimeComment = {}, onLoadMoreAnimeComments = {}, onToggleVideoSubscription = {},
        onTogglePlayerVideoSubscription = {}, onUnsubscribeVideoSubscription = {}, onRefreshVideoSubscriptions = {}, onRefreshProfileNotifications = {},
        onMarkProfileNotificationRead = {}, onMarkAllProfileNotificationsRead = {}, onDeleteProfileNotification = {},
        onResolveSampledDownloadQualities = { _, _ -> emptyMap() }, onDownloadAllVideos = {}, onDeleteOfflineVideo = { _, _, _ -> },
        onDeleteOfflineAnime = {}, onClearAppContentCache = {}, onRefreshAppContentCacheSize = {}, onRefreshOfflineDownloads = {},
        onClearDownloadHistory = {}, onCancelDownload = {}, onPauseDownload = {}, onResumeDownload = {}, onCheckForUpdates = {},
        onConsumePlayerNotice = {}, onBack = back, onExitApp = exit, onProfileNotificationsRequestConsumed = {}, registerInputActionHandler = register,
    )
}
