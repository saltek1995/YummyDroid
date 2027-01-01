package me.yummydroid.app.ui

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.ContentContext
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w390dp-h844dp-mdpi")
class MobileDetailsRenderingTest {
    @get:Rule val compose = createComposeRule()
    private val layout = MobileDetailsAssertions(compose)

    @Test fun portraitCardRendersGalleryBackdropAndPoster() = captureGallery(AppAppearance.Classic)

    @Test fun lightCardKeepsThePosterAndFadesTowardLightPaper() = captureGallery(AppAppearance.Light)

    private fun captureGallery(appearance: AppAppearance) {
        val base = model(1, "Однажды на крыше старой обсерватории Мио замечает необычную звезду. " +
            "Каждую ночь она становится немного ближе. Вместе с друзьями Мио отправляется в горы, " +
            "чтобы найти следы экспедиции, пропавшей много лет назад.")
        val details = base.details.copy(
            title = "По ту сторону неба", otherTitles = listOf("Beyond the Sky"),
            posterUrl = "fixture:poster", screenshots = listOf("fixture:still", "fixture:dusk"),
            status = "Онгоинг", minAge = "12+", views = 154000, listsCount = 5200,
            genreTags = listOf("Приключения", "Фэнтези", "Драма").map { FilterOption(it, it) },
            studios = listOf(FilterOption("Horizon", "1")), creators = listOf(FilterOption("Мика Хоси", "2")),
            episodeCount = 12, episodeAired = 6, durationSeconds = 1440,
        )
        val card = base.copy(
            details = details, episodeSummary = "Вышло 6 из 12", apiEpisodeCount = 12,
            animeMark = LoadState.Ready(UserAnimeMark(UserAnimeListMark.Watching, isFavorite = true)),
            downloadVideos = listOf(checkNotNull(base.watchVideo)), canDownload = true,
        )
        MobileDetailsGallery(compose, card, actions).capture(appearance)
    }

    @Test fun compactCardKeepsTheWholeRowForLabelledPlaybackWithOrWithoutAPoster() {
        val base = model(1, "Short")
        val posterUrl = mutableStateOf("")
        val card = base.copy(
            details = base.details.copy(episodeCount = 12, status = "ongoing"),
            showMarkPanel = false, episodeSummary = "Вышло 3 из 12", episodeAvailabilitySummary = "Доступно 1181",
            apiEpisodeCount = 12, downloadVideos = listOf(checkNotNull(base.watchVideo)), canDownload = true,
        )
        lateinit var labels: List<String>
        lateinit var status: String
        lateinit var count: String
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    labels = listOf(UiStringKey.Watch5af041, UiStringKey.Episodes, UiStringKey.Download,
                        UiStringKey.ShareAnimeLink).map { uiText(it) }
                    status = uiText(UiStringKey.Ongoing)
                    count = uiText(UiStringKey.EpisodeCount) + " 12"
                    Column(Modifier.requiredWidth(360.dp).verticalScroll(rememberScrollState())) {
                        DetailsHeroLayout(
                            model = card.copy(details = card.details.copy(posterUrl = posterUrl.value)),
                            actions = actions.copy(onJumpEpisodes = {}),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(360.dp, 800.dp),
                        )
                    }
                }
            }
        }
        compose.onNodeWithContentDescription(card.details.title).assertDoesNotExist()
        compose.onNodeWithContentDescription(count).assertDoesNotExist()
        val progress = compose.onNodeWithText(checkNotNull(card.episodeAvailabilitySummary)).getUnclippedBoundsInRoot()
        val play = compose.onNodeWithText(labels.first()).assertHasClickAction().getUnclippedBoundsInRoot()
        val (episodes, download, share) = labels.drop(1).map { layout.control(it).getUnclippedBoundsInRoot() }
        val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        val release = compose.onNodeWithText(status, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(play.left, compose.onNodeWithText(card.details.title).getUnclippedBoundsInRoot().left)
        assertTrue(year.top >= progress.bottom && release.bottom <= play.top)
        assertTrue(play.top >= year.bottom + 8.dp)
        assertEquals(year.left, play.left)
        layout.assertPlaybackRow(play, episodes, 328)
        layout.assertStripBelowPlayback(play, listOf(download, share), episodes)

        compose.runOnIdle { posterUrl.value = "fixture:poster" }
        val poster = compose.onNodeWithContentDescription(card.details.title).getUnclippedBoundsInRoot()
        val heading = layout.assertTitleBesidePoster(card.details.title, poster)
        val metadata = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        val watch = compose.onNodeWithText(labels.first()).getUnclippedBoundsInRoot()
        val shortcut = layout.control(labels[1]).getUnclippedBoundsInRoot()
        val last = layout.control(labels.last()).getUnclippedBoundsInRoot()
        assertTrue(watch.top >= maxOf(poster.bottom, metadata.bottom) + 8.dp)
        assertEquals(heading.left, metadata.left)
        assertEquals(play.left, watch.left)
        assertEquals(play.right, watch.right)
        layout.assertPlaybackRow(watch, shortcut, 328)
        assertEquals(poster.left, watch.left)
        assertEquals(share.left, last.left)
        assertEquals(share.right, last.right)
        layout.assertStripBelowPlayback(watch, listOf(layout.control(labels[2]).getUnclippedBoundsInRoot(), last), shortcut)
    }

    @Test fun narrowPhoneKeepsEpisodesBesideLargeResumeAndWrapsTheStripIntoEvenRows() {
        val base = model(1, "Short")
        val video = checkNotNull(base.watchVideo)
        val title = "Заголовок в несколько строк на узком экране с полным названием последней главы"
        val card = base.copy(
            details = base.details.copy(title = title, posterUrl = "fixture:poster"),
            resumeTarget = HeroResumeTarget(video, 42_000L),
            downloadVideos = listOf(video), canDownload = true, hasWatchProgress = true,
        )
        var playback: Long? = null
        var jumped = false
        lateinit var resume: String
        lateinit var episodes: String
        lateinit var stripLabels: List<String>
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f),
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                ShelfTheme {
                    resume = uiText(UiStringKey.Continue)
                    episodes = uiText(UiStringKey.Episodes)
                    stripLabels = listOf(
                        uiText(R.string.ux_choose_status), uiText(R.string.title_add_favorite),
                        uiText(UiStringKey.Download), uiText(R.string.title_community_directory),
                        uiText(UiStringKey.ShareAnimeLink), uiText(UiStringKey.ResetWatchProgress),
                    )
                    Column(Modifier.requiredWidth(320.dp).verticalScroll(rememberScrollState())) {
                        DetailsHeroLayout(
                            model = card,
                            actions = actions.copy(
                                onPlayVideoAt = { _, position -> playback = position },
                                onJumpEpisodes = { jumped = true },
                                onOpenMaterials = {},
                            ),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(320.dp, 844.dp, fontScale = 1.6f),
                        )
                    }
                }
            }
        }
        val poster = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
        val heading = layout.assertTitleBesidePoster(title, poster)
        val play = compose.onNodeWithText(resume).assertHasClickAction().getUnclippedBoundsInRoot()
        val shortcut = layout.control(episodes).getUnclippedBoundsInRoot()
        val strip = stripLabels.map { layout.control(it).getUnclippedBoundsInRoot() }
        val metadata = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        assertEquals(poster.left, metadata.left)
        assertTrue(metadata.top >= maxOf(poster.bottom, heading.bottom))
        assertTrue(play.top - metadata.bottom in 8.dp..18.dp)
        assertEquals(poster.left, play.left)
        layout.assertPlaybackRow(play, shortcut, 296)
        layout.assertStripBelowPlayback(play, strip, shortcut, rows = 3)
        layout.checkNarrowTitle(title, resume, poster, heading, play, shortcut)
        compose.onNodeWithText(resume).performScrollTo().performClick()
        layout.control(episodes).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(42_000L, playback)
            assertTrue(jumped)
        }
    }

    @Test @Config(qualifiers = "w960dp-h720dp-land-mdpi")
    fun wideLayoutsKeepTheActionPanelOnTheLeftAndAlignThePosterToItsRows() {
        val windows = listOf(
            DetailsTestWindow(760, 600), DetailsTestWindow(640, 360), DetailsTestWindow(960, 540, tv = true),
            DetailsTestWindow(360, 800), DetailsTestWindow(360, 800, scale = 1.4f),
        )
        val current = mutableStateOf(windows.first())
        val base = model(1, "Short")
        val video = checkNotNull(base.watchVideo)
        val card = base.copy(
            details = base.details.copy(posterUrl = "fixture:poster"),
            downloadVideos = listOf(video), canDownload = true,
        )
        compose.setContent {
            val window = current.value
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = window.scale),
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                ShelfTheme {
                    Column(Modifier.requiredWidth(window.width.dp).verticalScroll(rememberScrollState())) {
                        DetailsHeroLayout(
                            model = card,
                            actions = actions.copy(onJumpEpisodes = {}),
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(
                                window.width.dp, window.height.dp, fontScale = window.scale, television = window.tv,
                            ),
                        )
                    }
                }
            }
        }
        for (window in windows) {
            compose.runOnIdle { current.value = window }
            layout.checkWindow(window, card)
        }
    }

    @Test @Config(qualifiers = "w760dp-h600dp-land-mdpi")
    fun widePosterBlocksRightAndReturnsThroughTheActionRow() {
        val base = model(1, "Short")
        val card = base.copy(details = base.details.copy(posterUrl = "fixture:poster"))
        compose.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    DetailsHeroLayout(
                        model = card,
                        actions = actions.copy(onJumpEpisodes = {}),
                        focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                        geometry = resolveDetailsHeroLayoutGeometry(760.dp, 600.dp, television = true),
                    )
                }
            }
        }
        val poster = layout.control(card.details.title)
        val play = compose.onNodeWithText("Смотреть").assertHasClickAction()
        val episodes = layout.control("Серии")
        assertTrue(poster.getUnclippedBoundsInRoot().left > play.getUnclippedBoundsInRoot().right)
        poster.performSemanticsAction(SemanticsActions.RequestFocus)
        poster.assertIsFocused().performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
        poster.assertIsFocused().performKeyInput { keyDown(Key.DirectionLeft); keyUp(Key.DirectionLeft) }
        play.assertIsFocused().performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
        episodes.assertIsFocused().performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
        poster.assertIsFocused()
    }

    @Test @Config(qualifiers = "w900dp-h600dp-land-mdpi")
    fun remoteMovesFromPreviewToReadingAndBackWithoutAnExtraStop() {
        val text = (1..5).joinToString("\n") { "Line $it" }
        val base = model(1, text)
        val card = base.copy(details = base.details.copy(genreTags = listOf(FilterOption("Фэнтези", "1"))))
        compose.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        DetailsHeroLayout(
                            model = card,
                            actions = actions,
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(900.dp, 600.dp, television = true),
                        )
                    }
                }
            }
        }
        val heading = compose.onNodeWithText("Об аниме").getUnclippedBoundsInRoot()
        val genre = compose.onNodeWithText("Фэнтези").getUnclippedBoundsInRoot()
        assertTrue(genre.left >= heading.right && genre.top < heading.bottom)
        val synopsis = compose.onNodeWithText(text)
        synopsis.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        synopsis.assertIsFocused().assertHasNoClickAction().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Свернуть").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        synopsis.assertIsFocused().assertHasClickAction()
    }

    @Test fun phoneStripShowsShareWithProgressAndConfirmsResetSeparately() {
        val base = model(1, "Short")
        val mark = mutableStateOf(UserAnimeMark())
        val progress = mutableStateOf(true)
        val mode = mutableStateOf(SiteHistoryMode.Receive)
        var resets = 0
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ClientApp(AppSettings(), ContentContext(base.auth.profile?.id), emptyMap(), base.details, mode.value, { _, _ -> }) {
                    DetailsHeroLayout(
                        model = base.copy(
                            animeMark = LoadState.Ready(mark.value), hasWatchProgress = progress.value,
                            canDownload = true,
                            downloadVideos = listOf(checkNotNull(base.watchVideo).copy(url = "https://example.test/1.mp4")),
                        ),
                        actions = actions.copy(
                            onOpenMaterials = {},
                            onSelectListMark = { mark.value = mark.value.copy(list = it) },
                            onToggleFavorite = { mark.value = mark.value.copy(isFavorite = !mark.value.isFavorite) },
                            onResetWatchProgress = { resets++; progress.value = false },
                        ),
                        focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                        geometry = resolveDetailsHeroLayoutGeometry(390.dp, 844.dp),
                    )
                }
            }
        }
        layout.control("Статус просмотра").performClick()
        compose.onNodeWithText("Просмотрено").performClick()
        compose.runOnIdle { assertEquals(UserAnimeListMark.Watched, mark.value.list) }
        val status = layout.control("Статус просмотра").fetchSemanticsNode().config
        assertEquals("Просмотрено", status[SemanticsProperties.StateDescription])
        layout.control("Добавить в любимые на сайте").assertIsNotSelected().performClick()
        layout.control("Убрать из любимых на сайте").assertIsSelected()
        compose.runOnIdle { assertTrue(mark.value.isFavorite) }
        layout.control("Скачать").performClick()
        compose.onNode(hasDialogTitle("План загрузки")).assertExists()
        compose.onNode(hasText("Серия 1") and hasAnyAncestor(isDialog())).assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("Выбрано 1 из 1", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNode(hasDialogTitle("План загрузки")).assertDoesNotExist()
        compose.onNodeWithContentDescription("Ещё").assertDoesNotExist()
        layout.control("Материалы и обсуждения").assertIsDisplayed()
        layout.control("Сбросить просмотр").assertIsDisplayed()
        fun checkShareChooser() {
            val chooser = checkNotNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals("https://ru.yummyani.me/catalog/item/${base.details.id}", send.getStringExtra(Intent.EXTRA_TEXT))
        }
        layout.control("Поделиться").assertIsDisplayed().performTouchInput { click() }
        checkShareChooser()
        layout.control("Сбросить просмотр").performClick()
        compose.onNode(hasDialogTitle("Сбросить просмотр")).assertExists()
        compose.onNodeWithText("Удалить прогресс всех серий этого аниме на устройстве и на сайте?").assertExists()
        compose.onNodeWithText("Отмена").performClick()
        compose.runOnIdle {
            assertEquals(0, resets)
            mode.value = SiteHistoryMode.Disabled
        }
        layout.control("Сбросить просмотр").performClick()
        compose.onNodeWithText("Удалить прогресс всех серий этого аниме на этом устройстве?").assertExists()
        compose.onNode(hasText("Сбросить") and hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle { assertEquals(1, resets) }
        compose.onNodeWithContentDescription("Сбросить просмотр").assertDoesNotExist()
        layout.control("Поделиться").performClick()
        checkShareChooser()
        layout.control("Убрать из любимых на сайте").assertIsSelected()
    }

    @Test fun playbackSpansTheRowAboveMarksAndSynopsisExpandsPerAnime() {
        val long = (1..9).joinToString("\n") { "Line $it" }
        val description = mutableStateOf(long)
        val anime = mutableStateOf(1L)
        lateinit var more: String
        lateinit var less: String
        lateinit var status: String
        lateinit var favorite: String
        lateinit var share: String
        lateinit var watch: String
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    more = uiText(R.string.mobile_synopsis_expand)
                    less = uiText(R.string.mobile_synopsis_collapse)
                    status = uiText(R.string.ux_choose_status)
                    favorite = uiText(R.string.title_add_favorite)
                    share = uiText(UiStringKey.ShareAnimeLink)
                    watch = uiText(UiStringKey.Watch5af041)
                    Column(Modifier.requiredWidth(390.dp).verticalScroll(rememberScrollState())) {
                        DetailsHeroLayout(
                            model = model(anime.value, description.value),
                            actions = actions,
                            focusGridState = rememberVisualFocusGridState(DETAILS_HERO_FOCUS_GRAPH_SIZE),
                            geometry = resolveDetailsHeroLayoutGeometry(390.dp, 844.dp, hasArtwork = true),
                        )
                    }
                }
            }
        }
        val first = layout.control(status).getUnclippedBoundsInRoot()
        val mark = layout.control(favorite).getUnclippedBoundsInRoot()
        val play = compose.onNodeWithText(watch).assertHasClickAction().getUnclippedBoundsInRoot()
        val last = layout.control(share).getUnclippedBoundsInRoot()
        assertEquals(16.dp, play.left)
        assertEquals(374.dp, play.right)
        layout.assertStripBelowPlayback(play, listOf(first, mark, last))
        val collapsed = layout.checkSynopsisExpansion(long, more, less, watch, play, last)
        compose.runOnIdle { anime.value = 2L }
        assertEquals(collapsed, compose.onNodeWithText(long, useUnmergedTree = true).getUnclippedBoundsInRoot())
        compose.onNodeWithText(more).assertHasClickAction()
        compose.runOnIdle { description.value = "Short" }
        compose.onNodeWithText("Short").assertHasNoClickAction()
        compose.onNodeWithText(more).assertDoesNotExist()
        compose.onNodeWithText(less).assertDoesNotExist()
        compose.onNodeWithText("Об аниме").assertExists()
    }

    private val actions = DetailsHeroActions(
        onOpenLogin = {}, onTitleCatalog = { _, _ -> },
        onSelectListMark = {}, onToggleFavorite = {}, onRetry = {}, onSetAnimeRating = {},
        onPlayVideo = {}, onPlayVideoAt = { _, _ -> }, onResolveSampledDownloadQualities = { _, _ -> emptyMap() },
        onDownloadAllVideos = {}, onRegisterModalInputActionHandler = {}, onResetWatchProgress = {},
    )

    private fun model(id: Long, description: String) = DetailsHeroModel(
        details = AnimeDetails(
            id = id, title = "Fixture", otherTitles = emptyList(), description = description, posterUrl = "",
            backdropUrl = null, year = 2025, rating = 8.5, views = 100, status = "", type = "TV", minAge = "",
            genreTags = emptyList(), genres = emptyList(), episodeSummary = "", episodeAired = 1,
            episodeCount = 1, nextEpisodeText = "", durationSeconds = 0, ratingDetails = RatingDetails(),
            studios = emptyList(), creators = emptyList(), original = "", commentsCount = 0, listsCount = 0,
            translations = emptyList(), relatedAnime = emptyList(), screenshots = emptyList(), blockedIn = emptyList(),
        ),
        interactive = true, activeFocusRequestNonce = 0L,
        watchVideo = VideoVariant(
            id = 1, animeId = id, player = "Fixture", dubbing = "Voice", episode = "1",
            url = "", index = 1, durationSeconds = null, views = 0,
        ),
        resumeTarget = null, downloadVideos = emptyList(), downloadedSummary = null, episodeSummary = "",
        apiEpisodeCount = 1, auth = AuthUiState(profile = UserProfile(1, "Local", "")), animeMark = LoadState.Ready(null),
        detailsExtras = LoadState.Loading, showMarkPanel = true, showHeroRating = false,
        defaultDownloadQuality = PreferredQuality.Auto, canDownload = false, hasWatchProgress = false,
    )
}
