package me.yummydroid.app.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.view.DisplayCutout
import android.view.View
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.runtime.LaunchedEffect
import me.yummydroid.app.InputAction
import me.yummydroid.app.R
import me.yummydroid.app.InputActionEvent
import me.yummydroid.app.MainActivityInputRouter
import me.yummydroid.app.watchHistoryProgress
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import coil.ImageLoader
import coil.compose.LocalImageLoader
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.request.SuccessResult
import java.io.File
import kotlin.random.Random
import me.yummydroid.app.AppRoute
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.DownloadQueueSnapshot
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadTaskUi
import me.yummydroid.app.titleRes
import me.yummydroid.app.LoadState
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeCollectionSummary
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.CollectionConflictException
import me.yummydroid.app.data.CollectionDraft
import me.yummydroid.app.data.CollectionEntry
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.ViewedCollection
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl

/** Offline visual audit only: no action can start an app runtime or provider request. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class GuiAuditRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun phone_catalog_ready() = phone("phone-catalog-ready", catalog(), "Fixture Anime 1")

    @Test @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun landscapeCatalogWithLargeText() = checkCatalogViewport(640, 320, 1.4f)

    @Test @Config(qualifiers = "w720dp-h720dp-mdpi")
    fun squareCatalogOnUnfoldedScreen() = checkCatalogViewport(720, 720, 1.2f)

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun largeTabletCatalog() = checkCatalogViewport(1280, 800, 1f)

    private fun checkCatalogViewport(width: Int, height: Int, fontScale: Float) {
        val titles = catalogTitles()
        val state = signedInCatalog(titles, withHistory = false)
        val name = "catalog-${width}x$height"
        auditScenes(listOf(Scene(name, state, width, height, setOf(titles.first().title), fontScale)))
        checkCatalogActions(name, width, height)
        val cards = titles.take(2).map {
            compose.onNodeWithText(it.title).assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
        }
        assertTrue("$name first row: $cards", cards[0].right <= cards[1].left && cards[0].top == cards[1].top)
        assertTrue("$name clipped grid: $cards", cards.first().left >= 0.dp && cards.last().right <= width.dp)
    }

    private fun checkCatalogActions(name: String, width: Int, height: Int) {
        val actions = listOf("Поиск", "Профиль", "Каталог", "История", "Загрузки").map { label ->
            compose.onNodeWithContentDescription(label).assertIsDisplayed()
                .assertHasClickAction().getUnclippedBoundsInRoot()
        }
        actions.forEachIndexed { index, rect ->
            assertTrue("$name action outside viewport: $rect",
                rect.left >= 0.dp && rect.right <= width.dp && rect.top >= 0.dp && rect.bottom <= height.dp)
            assertTrue("$name overlapping controls: $actions", actions.take(index).none {
                it.right > rect.left && it.left < rect.right && it.bottom > rect.top && it.top < rect.bottom
            })
        }
    }

    @Test fun phone_catalog_signed_in() {
        val titles = catalogTitles()
        val name = "phone-catalog-signed-in"
        phone(name, signedInCatalog(titles), titles[1].title)
        val cards = titles.take(4).map {
            compose.onNode(hasText(it.title) and !hasContentDescription("Продолжить воспроизведение"))
                .assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
        }
        assertTrue(cards[0].right <= cards[1].left && cards[0].bottom <= cards[2].top)
        val search = compose.onNodeWithContentDescription("Поиск").getUnclippedBoundsInRoot()
        val profile = compose.onNodeWithContentDescription("Профиль").getUnclippedBoundsInRoot()
        assertEquals(cards.first().left, search.left)
        assertEquals(cards[1].right, profile.right - 3.dp)
        assertPostersPainted(name, cards)
    }

    @Test fun phone_catalog_scrolls_beneath_both_toolbars() {
        val titles = catalogTitles()
        phone("phone-catalog-before-scroll", signedInCatalog(titles, withHistory = false), titles[1].title)
        val grid = compose.onNode(hasScrollToIndexAction() and
            SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
        fun button(label: String) = compose.onNodeWithContentDescription(label).getUnclippedBoundsInRoot()
        val search = button("Поиск")
        val tab = button("Каталог")
        grid.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 130f) }
        compose.mainClock.advanceTimeBy(800)
        capture("phone-catalog-overlay", 360, 800)
        assertEquals(search, button("Поиск"))
        assertEquals(tab, button("Каталог"))
        val before = BitmapFactory.decodeFile("build/reports/gui-audit/phone-catalog-before-scroll.png")
        val after = BitmapFactory.decodeFile("build/reports/gui-audit/phone-catalog-overlay.png")
        for (bar in listOf(search, tab)) {
            val y = ((bar.top + bar.bottom) / 2).value.toInt()
            val visible = (0 until after.width).count { before.getPixel(it, y) != after.getPixel(it, y) }
            assertTrue("Expected content between controls at y=$y, changed pixels: $visible", visible > 42)
        }
        grid.performScrollToIndex(titles.lastIndex)
        compose.mainClock.advanceTimeBy(600)
        assertTrue(compose.onNodeWithText(titles.last().title).getUnclippedBoundsInRoot().bottom <= tab.top)
    }

    @Test fun phone_recommendations_scroll_under_tabs_and_navigation() {
        val titles = catalogTitles()
        val rows = titles.joinToString { item ->
            """{"anime_id":${item.id},"title":"${item.title}","poster":{"fullsize":"${item.posterUrl}"},"year":${item.year}}"""
        }
        val actions = noOpActions(repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            when (request.url.encodedPath) {
                "/feed" -> """{"recommends":[$rows]}"""
                "/anime" -> "[]"
                else -> error("Unexpected request in recommendations")
            }
        }))
        val state = catalog().copy(featured = LoadState.Ready(emptyList()),
            settings = me.yummydroid.app.data.AppSettings(interfaceMode = InterfaceMode.Phone, contentLanguage = ContentLanguage.Russian))
        compose.setContent { AuditTheme { YummyDroidApp(state, false, false, 0, actions) } }
        compose.onNodeWithContentDescription("Меню").performClick()
        compose.onNodeWithText("Рекомендации").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(titles[1].title).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(600)
        val grid = compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText(titles[1].title)))
        val tabs = compose.onNodeWithText("Выбор сайта").getUnclippedBoundsInRoot()
        compose.onNodeWithContentDescription("Назад").assertDoesNotExist()
        val bar = compose.onNodeWithContentDescription("Меню").getUnclippedBoundsInRoot()
        val footer = compose.onNodeWithContentDescription("Каталог").getUnclippedBoundsInRoot()
        capture("phone-recommendations-before-scroll", 360, 800)
        grid.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 170f) }
        compose.mainClock.advanceTimeBy(600)
        capture("phone-recommendations-overlay", 360, 800)
        val before = BitmapFactory.decodeFile("build/reports/gui-audit/phone-recommendations-before-scroll.png")
        val after = BitmapFactory.decodeFile("build/reports/gui-audit/phone-recommendations-overlay.png")
        val label = compose.onNodeWithText("Выбор сайта").getUnclippedBoundsInRoot()
        val ink = (label.top.value.toInt() until label.bottom.value.toInt()).sumOf { y ->
            (label.left.value.toInt() until label.right.value.toInt()).count { x ->
                android.graphics.Color.green(before.getPixel(x, y)) > 150
            }
        }
        assertTrue("The section label must contrast with the toolbar", ink > 24)
        for (bounds in listOf(bar, tabs, footer)) {
            val y = ((bounds.top + bounds.bottom) / 2).value.toInt()
            val visible = (0 until after.width).count { before.getPixel(it, y) != after.getPixel(it, y) }
            assertTrue("No posters behind row at y=$y, changed pixels: $visible", visible > 24)
        }
        grid.performScrollToIndex(titles.lastIndex)
        compose.mainClock.advanceTimeBy(600)
        assertTrue(compose.onNodeWithText(titles.last().title).getUnclippedBoundsInRoot().bottom <= footer.top)
    }

    @Test fun phone_catalog_without_artwork() =
        phone("phone-catalog-without-artwork", signedInCatalog(catalogTitles(withArtwork = false)), "Далёкий маяк")
    @Test fun phone_unavailable_poster_uses_the_same_local_fallback_as_a_blank_url() {
        val titles = catalogTitles().take(2)
        val missing = signedInCatalog(titles.map { it.copy(posterUrl = "") }, withHistory = false)
        val failed = signedInCatalog(titles.map { it.copy(posterUrl = "fixture:unavailable") }, withHistory = false)
        auditScenes(listOf(
            Scene("phone-posters-missing", missing, 360, 800),
            Scene("phone-posters-failed", failed, 360, 800),
        ))
        val cards = titles.map { compose.onNodeWithText(it.title).getUnclippedBoundsInRoot() }
        assertPostersPainted("phone-posters-failed", cards)
        val before = BitmapFactory.decodeFile("build/reports/gui-audit/phone-posters-missing.png")
        val after = BitmapFactory.decodeFile("build/reports/gui-audit/phone-posters-failed.png")
        for (card in cards) {
            val x = card.left.value.toInt() + 20
            val top = card.top.value.toInt() + 40
            repeat(32) { assertEquals(before.getPixel(x, top + it), after.getPixel(x, top + it)) }
        }
    }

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

    @Test fun phone_details_signed_in() = phoneSeries(largeText = false)

    @Test fun phone_details_signed_in_large_font() = atLargeFont { phoneSeries(largeText = true) }

    private fun phoneSeries(largeText: Boolean) {
        val name = if (largeText) "phone-details-signed-in-large-font" else "phone-details-signed-in"
        val titles = catalogTitles()
        val anime = titles.first()
        val series = phoneSeriesDetails(anime, largeText)
        val videos = (1..12).map { video(it).copy(
            dubbing = "Морской бриз", player = "HD", views = 13_420L - it * 307, durationSeconds = 1_392 + it,
        ) }
        val state = signedInSeriesState(titles.drop(1), anime.id, series, videos, InterfaceMode.Phone)
        val expected = setOf(series.title, series.studios.single().title, series.description)
        auditScenes(listOf(Scene(name, state, 360, 800, expected, fontScale = if (largeText) 1.4f else 1f)))
        val title = series.title
        val heading = compose.onNodeWithText(title).assertIsDisplayed().getUnclippedBoundsInRoot()
        val poster = compose.onNodeWithContentDescription(title).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertHeaderColumns(poster, heading)
        if (largeText) checkPhoneTitleExpansion(title, heading, poster)
        assertPostersPainted(name, listOf(poster))
        val play = compose.onNodeWithText("Смотреть").assertHasClickAction().assertIsDisplayed().getUnclippedBoundsInRoot()
        checkSeriesMetadata(largeText, heading, poster, play)
        val episodes = compose.onNodeWithContentDescription("Серии").getUnclippedBoundsInRoot()
        // The large play label can add an odd pixel to its button. The row centres both controls.
        assertEquals((play.top.value + play.bottom.value) / 2, (episodes.top.value + episodes.bottom.value) / 2, 0.6f)
        assertTrue(episodes.left > play.right && episodes.right == 360.dp - poster.left)
        checkSeriesOverview(series, poster, play, episodes)
        auditEpisodeGrid("$name-episodes", 360, 800, "Морской бриз")
    }

    private fun phoneSeriesDetails(anime: Anime, largeText: Boolean): AnimeDetails {
        val title = if (largeText) {
            "Ветер над заливом. Как мы собрали команду из пяти новичков и впервые за десять лет выиграли летнюю регату"
        } else anime.title
        val studio = "Синий парус"
        val synopsis = "Юки возвращается в родной город и узнаёт, что яхт-клуб закрывают. " +
            "Чтобы его спасти, ей нужно собрать команду и выйти на старт летней регаты."
        val genres = listOf("Спорт", "Драма", "Повседневность")
        return details().copy(
            title = title, description = synopsis, posterUrl = anime.posterUrl, backdropUrl = poster(1, wide = true),
            year = anime.year, rating = anime.rating, views = anime.views, type = anime.type, status = anime.status,
            genres = genres, genreTags = genres.mapIndexed { i, label -> FilterOption(label, (i + 1).toString()) },
            studios = listOf(FilterOption(studio, "1")), creators = listOf(FilterOption("Мио Аоки", "2")),
            minAge = "12+", episodeAired = 12, episodeSummary = "12 / 12", listsCount = 8_530, commentsCount = 246,
            ratingDetails = RatingDetails(shikimori = 8.3, myAnimeList = 8.5),
        )
    }

    private fun signedInSeriesState(
        titles: List<Anime>,
        animeId: Long,
        series: AnimeDetails,
        videos: List<VideoVariant>,
        mode: InterfaceMode,
    ): YummyDroidUiState {
        val account = signedInCatalog(titles, withHistory = false)
        return account.copy(
            settings = account.settings.copy(interfaceMode = mode),
            route = AppRoute.Details(animeId), details = LoadState.Ready(series),
            animeMark = LoadState.Ready(UserAnimeMark(UserAnimeListMark.Watching, isFavorite = true)),
            videos = LoadState.Ready(videos), selectedVideoGroup = videos.first().groupKey,
        )
    }

    private fun checkPhoneTitleExpansion(title: String, heading: DpRect, poster: DpRect) {
        assertCollapsedTitle(title, "Полное название", lines = 4)
        compose.onNodeWithText(title).performClick()
        compose.mainClock.advanceTimeBy(300)
        val expanded = compose.onNodeWithText(title).assertContentDescriptionEquals("Свернуть названия")
            .getUnclippedBoundsInRoot()
        val moved = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
        assertEquals(poster.left, expanded.left)
        assertEquals(heading.right, expanded.right)
        assertEquals(heading.top, expanded.top)
        assertTrue(moved.top >= expanded.bottom && moved.left == poster.left && moved.right == poster.right)
        assertTrue(!textLayout(title).hasVisualOverflow)
        compose.onNodeWithText(title).performClick()
        compose.mainClock.advanceTimeBy(300)
        assertEquals(heading, compose.onNodeWithText(title).getUnclippedBoundsInRoot())
        assertEquals(poster, compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot())
        assertCollapsedTitle(title, "Полное название", lines = 4)
    }

    private fun checkSeriesMetadata(largeText: Boolean, heading: DpRect, poster: DpRect, play: DpRect) {
        val duration = compose.onNodeWithContentDescription("Длительность 23:20").getUnclippedBoundsInRoot()
        val release = compose.onNodeWithText("Вышло 12 из 12").getUnclippedBoundsInRoot()
        val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        assertTrue(release.left > poster.right && release.top >= heading.bottom && year.top >= release.bottom)
        if (largeText) {
            assertTrue(year.left == poster.left && year.top >= poster.bottom)
        } else {
            assertTrue(year.left >= heading.left && duration.left > poster.right)
        }
        assertTrue(duration.bottom <= play.top)
        assertTrue(play.top >= poster.bottom && play.left == poster.left)
    }

    private fun checkSeriesOverview(series: AnimeDetails, poster: DpRect, play: DpRect, episodes: DpRect) {
        val overview = compose.onNodeWithText("Об аниме").getUnclippedBoundsInRoot()
        val views = compose.onNodeWithText("152 тыс").getUnclippedBoundsInRoot()
        val lists = compose.onNodeWithText("8.5 тыс").getUnclippedBoundsInRoot()
        assertTrue(overview.top >= play.bottom && overview.left == poster.left)
        assertTrue(views.left >= overview.right && lists.left > views.right && lists.right <= episodes.right)
        assertTrue(views.top < overview.bottom && views.bottom > overview.top && lists.top == views.top)
        val chips = series.genres.map { compose.onNodeWithText(it).assertHasClickAction().getUnclippedBoundsInRoot() }
        val credits = (series.studios + series.creators).map {
            compose.onNodeWithText(it.title).assertHasClickAction().getUnclippedBoundsInRoot()
        }
        val summary = compose.onNodeWithText(series.description).getUnclippedBoundsInRoot()
        assertTrue(credits.minOf { it.top } >= maxOf(overview.bottom, views.bottom, lists.bottom))
        assertTrue(chips.first().top >= credits.maxOf { it.bottom } && summary.top >= chips.last().bottom)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-port-mdpi")
    fun densePhoneDetailsKeepLongFieldsReachableAtLargeFont() = atLargeFont { denseDetails(phone = true) }

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun denseTelevisionDetailsPageThroughLongText() = denseDetails(phone = false)

    @Test @Config(qualifiers = "w360dp-h640dp-port-mdpi")
    fun unbrokenNamesAndLongMetadataDoNotDisplacePlaybackOrLoseText() {
        val name = "Приключения".repeat(18)
        val type = "Полнометражное издание с дополнительными материалами для фестиваля"
        val genre = "Научнофантастическиеприключения".repeat(3)
        val series = details().copy(
            title = name, type = type, posterUrl = poster(2), description = "", genreTags = emptyList(),
            genres = listOf(genre), episodeSummary = "3 / 12",
        )
        val state = catalog().copy(
            settings = me.yummydroid.app.data.AppSettings(interfaceMode = me.yummydroid.app.data.InterfaceMode.Phone),
            route = AppRoute.Details(1), details = LoadState.Ready(series),
            videos = LoadState.Ready(listOf(video(1))), selectedVideoGroup = video(1).groupKey,
        )
        auditScenes(listOf(Scene("phone-dense-unbroken", state, 360, 640, fontScale = 1.4f)))
        val play = compose.onNodeWithText("Смотреть").assertIsDisplayed().getUnclippedBoundsInRoot()
        val longValue = compose.onNodeWithText(type).getUnclippedBoundsInRoot()
        assertTrue(longValue.top > play.bottom)
        compose.onNodeWithText(name).performClick()
        compose.mainClock.advanceTimeBy(300)
        for (text in listOf(name, genre, type)) {
            val layout = textLayout(text)
            assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
            assertTrue((0 until layout.lineCount).all {
                !layout.isLineEllipsized(it) && layout.getLineRight(it) <= layout.size.width + 1f
            })
        }
        compose.onNodeWithText(type).performScrollTo().assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun aTitleTallerThanTheWindowNeverEnlargesTheCoverBeyondItsLimit() {
        val title = List(12) { "По следам экспедиции, которая не вернулась на остров к началу лета" }.joinToString(" ")
        val anime = details().copy(title = title, posterUrl = poster(1), otherTitles = emptyList())
        val state = catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(anime),
            videos = LoadState.Ready(listOf(video(1))), selectedVideoGroup = video(1).groupKey,
        )
        auditScenes(listOf(Scene("wide-title-limit", state, 960, 540, setOf(title))))
        val heading = compose.onNodeWithText(title)
        val play = compose.onNodeWithText("Смотреть")
        val initial = play.assertIsDisplayed().getUnclippedBoundsInRoot()
        heading.performClick()
        compose.mainClock.advanceTimeBy(600)
        val text = heading.getUnclippedBoundsInRoot()
        val cover = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
        assertTrue(text.bottom - text.top > 540.dp)
        assertHeaderColumns(cover, text, wide = true)
        assertEquals(286.dp, cover.right - cover.left)
        assertEquals(429.dp, cover.bottom - cover.top)
        assertEquals(944.dp, cover.right)
        val layout = textLayout(title)
        assertEquals(title.length, layout.getLineEnd(layout.lineCount - 1))
        assertTrue(play.getUnclippedBoundsInRoot().top >= text.bottom)
        capture("wide-title-limit-expanded", 960, 540)
        heading.performClick()
        compose.mainClock.advanceTimeBy(600)
        assertEquals(initial, play.assertIsDisplayed().getUnclippedBoundsInRoot())
    }

    private fun denseDetails(phone: Boolean) = DenseDetailsAudit(phone).run()

    private fun denseSeries(): AnimeDetails {
        val title = "Ветер над заливом. Как мы собрали команду из пяти новичков и впервые за десять лет выиграли " +
            "летнюю регату, хотя до старта оставалась всего неделя"
        val other = listOf("A Summer Race Across the Bay", "The Five Sailors of the Old Lighthouse",
            "Kaze no Minato", "La dernière course de l’été", "Семь дней до старта")
        val introduction = "Маяк на дальнем берегу зажигается в шесть. Юки спускается к причалу и видит старую яхту " +
            "с запиской под штурвалом. В журнале осталась карта маршрута, по которому однажды прошла её мама."
        val body = (listOf(introduction) + (1..18).map {
            "День $it. Ребята чинят паруса и учатся читать ветер по цвету воды. К полудню бухту затягивает туман, " +
                "но за волнорезом уже слышен колокол. Команде предстоит выбрать, довериться ли карте или свернуть к берегу."
        }).joinToString("\n\n")
        val genres = listOf("Спорт", "Драма", "Повседневность", "Приключения", "Фэнтези", "Сверхъестественное",
            "Романтика", "Комедия", "Школа", "Путешествия во времени", "Детектив", "Психология",
            "Научная фантастика", "Исторический", "Морские приключения", "Экспериментальная анимация")
        fun options(labels: List<String>) = labels.mapIndexed { i, label -> FilterOption(label, (i + 1).toString()) }
        val studios = options(listOf("Мастерская рисованной анимации северного побережья", "Парус", "Залив", "Мост",
            "Свет", "Горизонт", "Седьмая волна"))
        val creators = options(listOf("Мио Аоки и творческое объединение художников приморского города",
            "Рэн Ито", "Май Сато", "Аки Оно", "Юки Като", "Юта Нака", "Кэй Нода", "Хару Мори"))
        return details().copy(
            title = title, otherTitles = other, description = body, posterUrl = poster(1), backdropUrl = poster(1, wide = true),
            status = "Вышел", type = "Сериал", genres = genres, genreTags = options(genres), studios = studios, creators = creators,
            rating = 8.7, ratingDetails = RatingDetails(shikimori = 8.3, myAnimeList = 8.5),
            episodeCount = 1280, episodeAired = 1280, episodeSummary = "1280 / 1280", views = 12_345_678, listsCount = 234_567,
        )
    }

    private inner class DenseDetailsAudit(private val phone: Boolean) {
        private val name = if (phone) "phone-dense" else "wide-dense"
        private val width = if (phone) 320 else 960
        private val height = if (phone) 640 else 540
        private val series = denseSeries()
        private val title = series.title
        private val genres = series.genres

        fun run() {
            val titles = catalogTitles().drop(1)
            val mode = if (phone) InterfaceMode.Phone else InterfaceMode.Television
            val episodesList = (1..12).map { video(it).copy(dubbing = "Морской бриз", player = "HD") }
            val state = signedInSeriesState(titles, 1, series, episodesList, mode)
            auditScenes(listOf(Scene(name, state, width, height, setOf(title), fontScale = if (phone) 1.4f else 1f)))
            val play = compose.onNodeWithText("Смотреть").assertIsDisplayed().getUnclippedBoundsInRoot()
            val episodes = compose.onNodeWithContentDescription("Серии").assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(play.right < episodes.left && episodes.right <= (width - 12).dp)
            val collapsedCover = if (phone) null else checkWideCover()
            checkNames(collapsedCover, play)
            checkGenres(collapsedCover)
            val synopsis = checkSynopsis()
            checkCredits(synopsis)
            auditEpisodeGrid("$name-episodes", width, height, "Морской бриз")
        }

        private fun settle() = compose.mainClock.advanceTimeBy(600)

        private fun verifyWidth(text: String): DpRect {
            val bounds = compose.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue("Out of bounds: $bounds for $text", bounds.left >= 12.dp && bounds.right <= (width - 12).dp)
            val layout = textLayout(text)
            val last = layout.lineCount - 1
            // Text sizes are rounded to integral pixels. Check the actual line
            // extents and final character, including wrapped, unbroken words.
            assertEquals(text.length, layout.getLineEnd(last))
            assertTrue("Text cut off: ${text.take(45)} ${layout.size} ${layout.multiParagraph.width}×${layout.multiParagraph.height}",
                layout.getLineBottom(last) <= layout.size.height + 1f && (0..last).all {
                    !layout.isLineEllipsized(it) && layout.getLineRight(it) <= layout.size.width + 1f
                })
            return bounds
        }

        private fun disclose(label: String) {
            compose.onNodeWithText(label).assertHasClickAction().performScrollTo().assertIsDisplayed().performClick()
            settle()
        }

        private fun checkWideCover(): DpRect {
            val cover = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
            val heading = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
            val last = compose.onNodeWithContentDescription("Поделиться").getUnclippedBoundsInRoot()
            assertHeaderColumns(cover, heading, wide = true)
            assertEquals((width - 16).dp, cover.right)
            assertEquals(last.bottom, cover.bottom)
            assertEquals((cover.right - cover.left).value * 1.5f, (cover.bottom - cover.top).value, 1f)
            return cover
        }

        private fun checkNames(collapsedCover: DpRect?, play: DpRect) {
            assertCollapsedTitle(title, "Все названия", if (phone) 4 else 2)
            compose.onNodeWithText(title).performClick()
            settle()
            val names = series.otherTitles.joinToString("  ·  ")
            val mainTitle = verifyWidth(title)
            val alternates = verifyWidth(names)
            assertTrue(mainTitle.bottom <= alternates.top)
            val art = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
            if (phone) assertTrue(art.left == mainTitle.left && art.top >= alternates.bottom)
            else {
                assertEquals(art, checkWideCover())
                assertTrue(art.left < checkNotNull(collapsedCover).left)
            }
            capture("$name-names", width, height, setOf(names))
            compose.onNodeWithText(title).performClick()
            settle()
            assertEquals(play, compose.onNodeWithText("Смотреть").getUnclippedBoundsInRoot())
        }

        private fun checkGenres(collapsedCover: DpRect?) {
            compose.onNodeWithText(genres.last()).assertDoesNotExist()
            val more = if (phone) "+12" else "+8"
            disclose(more)
            checkClickableLabels(genres)
            compose.onNodeWithText(genres.last()).performScrollTo().assertIsDisplayed()
            if (!phone) {
                val original = checkNotNull(collapsedCover)
                val scrolled = checkWideCover()
                assertEquals(original.left, scrolled.left)
                assertEquals(original.bottom - original.top, scrolled.bottom - scrolled.top)
            }
            capture("$name-genres", width, height)
            compose.onNodeWithContentDescription("Свернуть · Жанры").performScrollTo().assertIsDisplayed().performClick()
            settle()
            compose.onNodeWithText(genres.last()).assertDoesNotExist()
        }

        private fun checkClickableLabels(labels: List<String>): List<DpRect> {
            val chips = labels.map {
                compose.onNodeWithText(it).assertHasClickAction()
                verifyWidth(it)
            }
            assertTrue(chips.zipWithNext().all { (prev, next) -> next.left >= prev.right || next.top >= prev.bottom })
            return chips
        }

        private fun checkSynopsis(): SemanticsNodeInteraction {
            val body = series.description
            assertTrue(textLayout(body).isLineEllipsized(if (phone) 2 else 1))
            disclose("Читать полностью")
            val expanded = verifyWidth(body)
            assertTrue("Expected several pages of synopsis, got $expanded", expanded.bottom - expanded.top > height.dp * 2)
            val synopsis = compose.onNodeWithText(body)
            if (!phone) {
                synopsis.performSemanticsAction(SemanticsActions.RequestFocus)
                settle()
                val start = synopsis.assertIsFocused().getUnclippedBoundsInRoot().top
                synopsis.performKeyInput { pressKey(Key.DirectionDown) }
                settle()
                val page = synopsis.assertIsFocused().getUnclippedBoundsInRoot().top
                assertTrue("Down should page through the text: $start to $page", page < start && start - page < height.dp)
                synopsis.performKeyInput { pressKey(Key.DirectionUp) }
                settle()
                assertTrue(synopsis.assertIsFocused().getUnclippedBoundsInRoot().top > page)
            }
            capture("$name-body", width, height)
            return synopsis
        }

        private fun checkCredits(synopsis: SemanticsNodeInteraction) {
            disclose("+6")
            disclose("+7")
            val credits = checkClickableLabels((series.studios + series.creators).map { it.title })
            val firstGenre = compose.onNodeWithText(genres.first()).getUnclippedBoundsInRoot()
            assertTrue(credits.maxOf { it.bottom } <= firstGenre.top)
            assertTrue(firstGenre.bottom <= synopsis.getUnclippedBoundsInRoot().top)
            compose.onNodeWithText(series.creators.last().title).performScrollTo().assertIsDisplayed()
            capture("$name-credits", width, height)
        }
    }

    private fun pressDialogBack() {
        compose.runOnIdle {
            ShadowDialog.getShownDialogs().filterIsInstance<ComponentDialog>().last { it.isShowing }
                .onBackPressedDispatcher.onBackPressed()
        }
        compose.mainClock.advanceTimeBy(600)
    }

    private fun assertNoDialogHeader(title: String) {
        val inDialog = hasAnyAncestor(isDialog())
        compose.onNode(hasText(title) and inDialog).assertDoesNotExist()
        compose.onNode(hasContentDescription("Закрыть") and inDialog).assertDoesNotExist()
    }

    private fun auditEpisodeDialog(name: String, width: Int, height: Int, expected: Set<String>, verify: () -> Unit) {
        val opener = compose.onNodeWithContentDescription("Серии")
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithContentDescription("Фильтр серий").assertDoesNotExist()
        compose.onNodeWithText("Серия 1").assertDoesNotExist()
        opener.performScrollTo().assertIsDisplayed().assertHasClickAction().performClick()
        compose.mainClock.advanceTimeBy(600)
        compose.onNode(isDialog()).assertIsDisplayed()
        assertNoDialogHeader("Серии")
        verify()
        capture(name, width, height, expected, dialog = true)
        pressDialogBack()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("Серия 1").assertDoesNotExist()
        opener.assertIsDisplayed().assertHasClickAction()
    }

    private fun auditEpisodeGrid(
        name: String, width: Int, height: Int, voice: String, count: Int = 12, alternativeVoice: String? = null,
    ) {
        val filter = "Все ($count)"
        auditEpisodeDialog(name, width, height, setOf(voice, filter, "Серия 1", "Серия 2")) {
            val inDialog = hasAnyAncestor(isDialog())
            val label = "$voice · $count "
            val voiceText = compose.onNode(hasText(label, substring = true) and inDialog).assertIsDisplayed()
            val voiceSelector = compose.onNode(hasContentDescription("Озвучка · $label", substring = true) and inDialog)
                .assertIsDisplayed()
            if (alternativeVoice == null) {
                voiceText.assertHasNoClickAction()
                voiceSelector.assertHasNoClickAction()
            } else {
                voiceSelector.assertHasClickAction().performClick()
                compose.mainClock.advanceTimeBy(600)
                compose.onNode(hasText(alternativeVoice) and inDialog).assertIsDisplayed()
                    .assertHasClickAction().assertIsNotSelected()
                compose.onNode(hasText(voice) and inDialog).assertIsDisplayed()
                    .assertHasClickAction().assertIsSelected().performClick()
                compose.mainClock.advanceTimeBy(600)
                compose.onNode(hasText(alternativeVoice) and inDialog).assertDoesNotExist()
                voiceSelector.assertIsDisplayed().assertHasClickAction()
            }
            compose.onNode(hasText(filter) and inDialog).assertIsDisplayed().assertHasClickAction()
            val first = compose.onNode(hasText("Серия 1") and inDialog).assertIsDisplayed().assertHasClickAction()
                .getUnclippedBoundsInRoot()
            assertTrue("First episode must fit the initial dialog viewport: $first", first.bottom <= height.dp)
            compose.onNode(hasText("Серия 2") and inDialog).assertIsDisplayed().assertHasClickAction()
        }
    }

    private fun auditEpisodeRetry(name: String, error: String) {
        compose.onNodeWithText(error).assertDoesNotExist()
        auditEpisodeDialog(name, 360, 800, setOf(error, "Повторить")) {
            compose.onNode(hasText(error) and hasAnyAncestor(isDialog())).assertIsDisplayed().assertHeightIsAtLeast(16.dp)
            compose.onNode(hasText("Повторить") and hasAnyAncestor(isDialog())).assertIsDisplayed().assertHasClickAction()
        }
        compose.onNodeWithText(error).assertDoesNotExist()
    }

    @Test fun phone_details_video_error() {
        phone("phone-details-video-error-closed", catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(details()),
            videos = LoadState.Error("Offline video error"),
        ))
        auditEpisodeRetry("phone-details-video-error", "Offline video error")
    }

    @Test fun phone_details_extras_error() {
        phone("phone-details-extras-error", catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(details()),
            videos = LoadState.Ready(emptyList()), detailsExtras = LoadState.Error("Offline extras error"),
        ))
        compose.onNodeWithText("Offline extras error").assertIsDisplayed().assertHeightIsAtLeast(16.dp)
        val empty = "Видео для этого аниме пока нет"
        compose.onNodeWithText(empty).assertDoesNotExist()
        auditEpisodeDialog("phone-details-empty-episodes", 360, 800, setOf(empty)) {
            compose.onNode(hasText(empty) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        }
    }

    @Test fun phone_details_custom_order_keeps_one_retry_for_both_extras() {
        val initial = catalog()
        val commentsFirst = listOf(DetailsFocusBlock.Comments) + (defaultDetailsSectionOrder - DetailsFocusBlock.Comments)
        phone("phone-details-comments-first", initial.copy(
            route = AppRoute.Details(1), details = LoadState.Ready(details()),
            settings = initial.settings.withDetailsSectionOrder(null, commentsFirst, phone = true),
            videos = LoadState.Error("Fixture videos"),
            detailsExtras = LoadState.Error("Fixture comments and similar titles"),
        ))
        compose.onNodeWithText("Fixture comments and similar titles").assertIsDisplayed()
        compose.onNodeWithText("Повторить").assertIsDisplayed().assertHasClickAction()
        auditEpisodeRetry("phone-details-comments-first-episodes", "Fixture videos")
        compose.onNodeWithText("Повторить").assertIsDisplayed().assertHasClickAction()
    }

    @Test fun phone_details_large_title() {
        phone("phone-details-1181-variants", catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(details()),
            videos = LoadState.Ready((1..1181).map(::video)), selectedVideoGroup = video(1).groupKey,
        ), "Fixture Anime")
        compose.onNodeWithContentDescription("Fixture Anime").assertDoesNotExist()
        compose.onNodeWithContentDescription("Количество серий 12").assertDoesNotExist()
        val progress = compose.onNodeWithText("Доступно 1181").getUnclippedBoundsInRoot()
        val play = compose.onNodeWithText("Смотреть").assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
        val share = compose.onNodeWithContentDescription("Поделиться").assertHasClickAction().getUnclippedBoundsInRoot()
        val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        val duration = compose.onNodeWithContentDescription("Длительность 23:20").getUnclippedBoundsInRoot()
        assertTrue(progress.bottom <= year.top && duration.bottom <= play.top)
        val episodes = compose.onNodeWithContentDescription("Серии").getUnclippedBoundsInRoot()
        assertTrue(play.top == episodes.top && play.right < episodes.left && episodes.right - play.left >= 320.dp)
        assertTrue(share.top >= play.bottom && share.right <= episodes.right)
        auditEpisodeGrid("phone-details-1181-episodes", 360, 800, "Fixture Voice", count = 1181)
    }

    @Test @Config(qualifiers = "w600dp-h700dp-mdpi")
    fun detailsOverviewUsesFullWidthBelowBothHeaderColumns() {
        val genres = listOf("Сёнэн", "Комедия", "Приключения", "Фэнтези", "Повседневность",
            "Психология", "Сверхъестественное", "Романтика").map { FilterOption(it, it) }
        val anime = details().copy(
            posterUrl = poster(1),
            otherTitles = emptyList(),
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
        val heading = compose.onNodeWithText(anime.title).getUnclippedBoundsInRoot()
        assertHeaderColumns(poster, heading, wide = true)
        val share = compose.onNodeWithContentDescription("Поделиться").getUnclippedBoundsInRoot()
        val overview = compose.onNodeWithText("Об аниме").getUnclippedBoundsInRoot()
        assertTrue(overview.top >= maxOf(poster.bottom, share.bottom) && overview.left == heading.left)
        val chips = genres.map { compose.onNodeWithText(it.title).assertHasClickAction().getUnclippedBoundsInRoot() }
        val credits = (anime.studios + anime.creators).map {
            compose.onNodeWithText(it.title).assertHasClickAction().getUnclippedBoundsInRoot()
        }
        assertTrue(credits.minOf { it.top } >= overview.bottom)
        assertTrue(chips.first().left == heading.left && chips.first().top >= credits.maxOf { it.bottom })
        assertTrue(chips.last().top > chips.first().top && chips.any { it.right > poster.left })
        assertTrue(chips.all { it.left >= heading.left && it.right <= poster.right })
        val synopsis = compose.onNodeWithText(anime.description.trim()).getUnclippedBoundsInRoot()
        assertTrue(synopsis.left == heading.left && synopsis.top >= chips.last().bottom)
    }

    private fun assertHeaderColumns(poster: DpRect, title: DpRect, wide: Boolean = false) {
        assertTrue("Expected separate cover and title columns: $poster, $title",
            if (wide) poster.left > title.right else poster.right < title.left)
        assertEquals("Both columns start below the same top inset", poster.top.value, title.top.value, 0.6f)
    }

    private fun textLayout(text: String): androidx.compose.ui.text.TextLayoutResult {
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun assertCollapsedTitle(title: String, action: String, lines: Int) {
        compose.onNodeWithText(title).assertHasClickAction().assertContentDescriptionEquals(action)
        compose.onNodeWithText(action).assertDoesNotExist()
        val layout = textLayout(title)
        assertEquals(lines, layout.lineCount)
        assertTrue(layout.isLineEllipsized(lines - 1))
    }

    @Test @Config(qualifiers = "w476dp-h900dp-port-420dpi")
    fun phoneTitleExpandsAcrossBothColumnsAndKeepsRatingsBesideTheCover() {
        val anime = longPhoneTitle()
        val title = anime.title
        val state = mutableStateOf(catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(anime),
            settings = me.yummydroid.app.data.AppSettings(interfaceMode = me.yummydroid.app.data.InterfaceMode.Phone),
            auth = me.yummydroid.app.AuthUiState(profile = me.yummydroid.app.data.UserProfile(1, "Fixture", "")),
            cardAnimeMarksReady = true, animeMark = LoadState.Ready(null),
            videos = LoadState.Ready((1..12).map(::video)), selectedVideoGroup = video(1).groupKey,
        ))
        lateinit var window: View
        compose.setContent {
            AuditTheme {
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
        val alternate = anime.otherTitles.joinToString("  ·  ")
        capture("phone-long-title-ratings", 1250, 2363, setOf(title, "Все названия"))
        compose.onNodeWithText(alternate).assertDoesNotExist()
        assertCollapsedTitle(title, "Все названия", lines = 3)
        val marks = compose.onNode(hasText("Любимые") and hasContentDescription("Добавить в любимые на сайте"))
            .assertIsDisplayed().assertHasClickAction().assertIsNotSelected().getUnclippedBoundsInRoot()
        val play = compose.onNodeWithText("Смотреть").assertIsDisplayed().getUnclippedBoundsInRoot()
        val cover = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
        val collapsedTitle = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
        assertHeaderColumns(cover, collapsedTitle)
        assertTrue(play.top >= cover.bottom && play.left == cover.left)
        assertTrue(marks.top >= play.bottom && marks.top <= play.bottom + 16.dp)
        val duration = compose.onNodeWithContentDescription("Длительность 23:20").getUnclippedBoundsInRoot()
        assertTrue(duration.left > cover.right && play.top >= duration.bottom)
        val expandedTitle = checkExpandedTitleAndRatings(title, alternate, cover, collapsedTitle)
        try {
            checkPhoneTitleWithCamera(window, state, anime, expandedTitle)
        } finally {
            setTopCamera(window, null)
        }
        checkShortTitleAlternates(state, anime, cover)
    }

    private fun longPhoneTitle(): AnimeDetails {
        val title = "Забота об одарённой девушке: В престижной школе, полной высококлассных учеников, " +
            "я буду тайно заботиться о самой красивой девушке (не имеющей никаких жизненных навыков)"
        val names = listOf(
            "Rich Girl Caretaker: I'm Secretly the Caregiver of the Most Popular Girl in This Rich Kid School",
            "Saijo no Osewa: Takane no Hana darake na Meimonkou de, Gakuin Ichi no Ojousama " +
                "(Seikatsu Nouryoku Kaimu) wo Kagenagara Osewa suru Koto ni Narimashita",
        )
        return details().copy(
            posterUrl = poster(1),
            title = title, otherTitles = names, rating = 7.3, views = 2_500_000L, listsCount = 19_700,
            ratingDetails = RatingDetails(shikimori = 6.7, myAnimeList = 6.9),
            episodeCount = 12, episodeAired = 12, episodeSummary = "12 / 12",
        )
    }

    private fun checkExpandedTitleAndRatings(
        title: String, alternate: String, cover: DpRect, collapsedTitle: DpRect,
    ): DpRect {
        compose.onNodeWithText(title).performClick()
        compose.mainClock.advanceTimeBy(300)
        capture("phone-long-title-expanded", 1250, 2363, setOf(title, alternate))
        val expandedTitle = compose.onNodeWithText(title, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val expandedNames = compose.onNodeWithText(alternate, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val expandedCover = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
        assertEquals(cover.left, expandedTitle.left)
        assertEquals(collapsedTitle.top, expandedTitle.top)
        assertTrue(expandedNames.top >= expandedTitle.bottom && expandedCover.top >= expandedNames.bottom)
        assertEquals(expandedTitle.left, expandedNames.left)
        assertTrue(!textLayout(title).hasVisualOverflow && !textLayout(alternate).hasVisualOverflow)
        val ratings = listOf("7.3", "6.7", "6.9").map {
            compose.onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot()
        }
        assertTrue(ratings.all { it.left > cover.right && it.top >= expandedNames.bottom })
        assertTrue("Ratings $ratings", ratings.maxOf { it.top } < ratings.minOf { it.bottom })
        return expandedTitle
    }

    private fun checkPhoneTitleWithCamera(
        window: View, state: MutableState<YummyDroidUiState>, anime: AnimeDetails, expandedTitle: DpRect,
    ) {
        val title = anime.title
        val alternate = anime.otherTitles.joinToString("  ·  ")
        val camera = Rect(589, 0, 659, 104)
        setTopCamera(window, camera)
        capture("phone-long-title-camera", 1250, 2363, setOf(title, alternate))
        val insetCover = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
        val insetHeading = compose.onNodeWithText(title, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(insetCover.top >= compose.onNodeWithText(title).getUnclippedBoundsInRoot().bottom)
        assertEquals(with(compose.density) { camera.bottom.toDp().value } + 4f, insetHeading.top.value, 0.6f)
        assertEquals(expandedTitle.left, insetHeading.left)
        assertEquals(expandedTitle.right, insetHeading.right)
        val longer = "$title $title"
        compose.runOnIdle {
            state.value = state.value.copy(details = LoadState.Ready(anime.copy(title = longer, otherTitles = emptyList())))
        }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText(longer).assertContentDescriptionEquals("Полное название").performClick()
        compose.mainClock.advanceTimeBy(300)
        val fullTitle = compose.onNodeWithText(longer).getUnclippedBoundsInRoot()
        assertEquals(insetCover.left, fullTitle.left)
        assertTrue(compose.onNodeWithContentDescription(longer).getUnclippedBoundsInRoot().top >= fullTitle.bottom)
        assertTrue(fullTitle.bottom > insetHeading.bottom && !textLayout(longer).hasVisualOverflow)
    }

    private fun checkShortTitleAlternates(state: MutableState<YummyDroidUiState>, anime: AnimeDetails, cover: DpRect) {
        val title = anime.title
        // Even a short primary title must expose all names at the full reading width.
        val shorter = title.substringBefore(":")
        val extendedNames = anime.otherTitles + title.substringAfter(": ")
        val extendedAlternate = extendedNames.joinToString("  ·  ")
        compose.runOnIdle {
            state.value = state.value.copy(details = LoadState.Ready(anime.copy(title = shorter, otherTitles = extendedNames)))
        }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText(shorter).assertContentDescriptionEquals("Все названия").performClick()
        compose.mainClock.advanceTimeBy(300)
        val namesBounds = compose.onNodeWithText(extendedAlternate, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(compose.onNodeWithText(shorter).getUnclippedBoundsInRoot().left, namesBounds.left)
        assertTrue(namesBounds.left == cover.left && namesBounds.right > cover.right)
        assertTrue(!textLayout(extendedAlternate).hasVisualOverflow)
        compose.onNodeWithText(shorter).assertContentDescriptionEquals("Свернуть названия").performClick()
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText(extendedAlternate).assertDoesNotExist()
        compose.onNodeWithText(shorter).assertContentDescriptionEquals("Все названия").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w933dp-h704dp-land-420dpi")
    fun wideHeaderKeepsItsColumnsAlignedWhenTheCameraMoves() {
        val title = "О моём перерождении в слизь 4"
        val anime = details().copy(
            posterUrl = poster(2),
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
            AuditTheme {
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
        val initial = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
        fun checkInset(camera: Rect, name: String) {
            setTopCamera(window, camera)
            capture(name, 2449, 1848, setOf(title))
            val heading = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
            val poster = compose.onNodeWithContentDescription(title).getUnclippedBoundsInRoot()
            assertHeaderColumns(poster, heading, wide = true)
            assertEquals(with(compose.density) { camera.bottom.toDp().value } + 4f, heading.top.value, 0.6f)
            assertEquals(initial.left, heading.left)
            assertEquals(initial.right, heading.right)
            val layout = textLayout(title)
            assertEquals(1, layout.lineCount)
            assertEquals(title.length, layout.getLineEnd(0))
            val play = compose.onNodeWithText("Смотреть").getUnclippedBoundsInRoot()
            val rating = compose.onNodeWithText("8.9", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
            assertTrue(rating.top >= heading.bottom && year.top >= rating.bottom)
            assertEquals(heading.left, play.left)
            assertEquals(12f, (play.top - year.bottom).value, 0.6f)
        }
        try {
            checkInset(Rect(1189, 0, 1259, 104), "wide-title-centred-camera")
            checkInset(Rect(1823, 18, 1901, 96), "wide-title-inner-camera")
        } finally {
            setTopCamera(window, null)
        }
    }

    @Test fun phone_settings() = dialog(DialogScene.Settings)
    @Test fun phone_about() {
        dialog(DialogScene.About)
        compose.onNodeWithContentDescription("YummyDroid").assertIsDisplayed()
        compose.onNodeWithText(me.yummydroid.app.BuildConfig.VERSION_CODE.toString(), substring = true).assertIsDisplayed()
        val links = listOf("Исходный код на GitHub" to "", "Сообщить о проблеме" to "/issues")
        for ((label, path) in links) {
            compose.onNodeWithText(label).assertHasClickAction().performScrollTo().performClick()
            val intent = org.robolectric.Shadows.shadowOf(compose.activity.application).nextStartedActivity
            assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
            assertEquals("https://github.com/saltek1995/YummyDroid$path", intent.dataString)
        }
    }

    @Test fun phone_community_directory() {
        val paths = java.util.concurrent.CopyOnWriteArrayList<String>()
        val repository = YummyAnimeRepository(api = profileNavigationApi { req ->
            paths += req.url.encodedPath
            check(req.method == "GET" && req.url.encodedPath == "/posts" && req.url.queryParameter("anime_id") == "1")
            """[{"id":7,"title":"Расписание фестиваля"}]"""
        })
        var handler: ((InputActionEvent) -> Boolean)? = null
        val actions = noOpActions(repository = repository, register = { handler = it })
        val state = catalog().copy(
            route = AppRoute.Details(1), details = LoadState.Ready(details()),
            videos = LoadState.Ready(emptyList()),
        )
        compose.setContent { AuditTheme { YummyDroidApp(state, false, false, 0, actions) } }
        val directory = compose.onNodeWithContentDescription("Материалы и обсуждения")
        compose.onNodeWithText("Материалы и обсуждения").assertDoesNotExist()
        val materials = compose.onNodeWithText("Материалы").assertHasClickAction().getUnclippedBoundsInRoot()
        val share = compose.onNodeWithContentDescription("Поделиться").getUnclippedBoundsInRoot()
        assertTrue(materials.top == share.top && materials.right <= share.left)
        directory.performClick()
        compose.mainClock.advanceTimeBy(600)
        assertNoDialogHeader("Материалы и обсуждения")
        capture("phone-title-community", 360, 800, setOf("Трейлеры", "Новости", "Коллекции"), dialog = true)
        assertTrue(paths.isEmpty())
        compose.onNodeWithText("Новости").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Расписание фестиваля").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf("/posts"), paths.toList())
        compose.assertCatalogPage("Новости об аниме")
        compose.onNodeWithContentDescription("Назад").assertDoesNotExist()
        compose.runOnIdle { assertTrue(checkNotNull(handler)(InputActionEvent(InputAction.Back, followsPointerInput = true))) }
        compose.onNodeWithText("Расписание фестиваля").assertDoesNotExist()
        compose.onNodeWithText("Новости").assertIsDisplayed().assertHasClickAction()
        pressDialogBack()
        compose.onNode(isDialog()).assertDoesNotExist()
        directory.assertIsDisplayed()
    }

    @Test fun readingNewsPhone() = readingPage("phone", reviews = false)
    @Test fun readingReviewsPhone() = readingPage("phone", reviews = true)

    @Test @Config(qualifiers = "ru-rRU-w320dp-h568dp-port-mdpi", fontScale = 1.6f)
    fun readingNewsNarrowPhone() = atLargeFont(1.6f) { readingPage("phone-320-large", reviews = false) }

    @Test @Config(qualifiers = "ru-rRU-w320dp-h568dp-port-mdpi", fontScale = 1.6f)
    fun readingReviewsNarrowPhone() = atLargeFont(1.6f) { readingPage("phone-320-large", reviews = true) }

    // Let the JDK verify and initialize its own crypto providers for this isolated session.
    @ConscryptMode(ConscryptMode.Mode.OFF)
    @Test @Config(qualifiers = "ru-rRU-w320dp-h568dp-port-mdpi", fontScale = 1.6f)
    fun readingNewsOwnerNarrowPhone() = atLargeFont(1.6f) {
        val fixture = CommunityReadingRenderFixture
        val author = UserProfile(17, "Вероника Снежная", "")
        val auth = GuiAuditSession.create(compose.activity).apply { saveSession("render-test", author) }
        val routes = java.util.concurrent.CopyOnWriteArrayList<String>()
        val api = profileNavigationApi { request ->
            val path = request.url.encodedPath
            val route = "${request.method} $path"
            routes += route
            if (path != "/posts") check(request.header("Authorization") == "Bearer render-test")
            when (route) {
                "GET /posts", "GET /posts/71" -> fixture.response(path)
                "PUT /posts/71/vote" -> """{"likes":${fixture.LIKES + 1},"dislikes":${fixture.DISLIKES}}"""
                "DELETE /posts/71/vote" -> """{"likes":${fixture.LIKES},"dislikes":${fixture.DISLIKES}}"""
                else -> error("Unexpected owner request $route")
            }
        }
        val repository = YummyAnimeRepository(api = api, authStorage = auth)
        showReadingPage(repository, reviews = false, mode = InterfaceMode.Phone, viewer = author)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(fixture.NEWS).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(fixture.NEWS).performClick()
        fun like(count: Int): SemanticsNodeInteraction {
            val ready = hasContentDescription("Нравится · $count") and hasClickAction() and isEnabled()
            compose.waitUntil(5_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
            return compose.onNode(ready).assertIsDisplayed()
        }
        val original = like(fixture.LIKES).assertIsNotSelected()
        val name = "phone-320-large-reading-news-owner"
        assertReadingPage("Новость")
        compose.captureCatalogPage(name)
        assertEquals(1.6f, textLayout(fixture.NEWS).layoutInput.density.fontScale, .01f)
        val panel = compose.onRoot().getUnclippedBoundsInRoot()
        val labels = listOf("Нравится · ${fixture.LIKES}", "Не нравится · ${fixture.DISLIKES}",
            "Комментарии", "Изменить пост", "Удалить пост")
        val bounds = labels.map { label ->
            val item = compose.onNodeWithContentDescription(label).assertIsDisplayed().assertIsEnabled()
                .assertHasClickAction().getUnclippedBoundsInRoot()
            assertTrue("$label outside $panel: $item", item.left >= panel.left && item.top >= panel.top &&
                item.right <= panel.right && item.bottom <= panel.bottom)
            item
        }
        assertReadingControlsSeparated(name, bounds)
        original.performClick()
        like(fixture.LIKES + 1).assertIsSelected().performClick()
        like(fixture.LIKES).assertIsNotSelected()
        assertEquals(listOf("GET /posts", "GET /posts/71", "PUT /posts/71/vote", "DELETE /posts/71/vote"), routes.toList())
    }

    @Test @Config(qualifiers = "ru-rRU-w840dp-h720dp-land-mdpi")
    fun readingNewsTablet() = readingPage("tablet", reviews = false, mode = InterfaceMode.Automatic)

    @Test @Config(qualifiers = "ru-rRU-w840dp-h720dp-land-mdpi")
    fun readingReviewsTablet() = readingPage("tablet", reviews = true, mode = InterfaceMode.Automatic)

    @Test @Config(qualifiers = "ru-rRU-w960dp-h540dp-land-television-mdpi")
    fun readingNewsTelevision() = readingPage("tv", reviews = false, mode = InterfaceMode.Television)

    @Test @Config(qualifiers = "ru-rRU-w960dp-h540dp-land-television-mdpi")
    fun readingReviewsTelevision() = readingPage("tv", reviews = true, mode = InterfaceMode.Television)

    private fun showReadingPage(
        repository: YummyAnimeRepository, reviews: Boolean, mode: InterfaceMode, viewer: UserProfile? = null,
    ) {
        val fixture = CommunityReadingRenderFixture
        artwork[fixture.RAILWAY] = drawLandscape(5, 640)
        artwork[fixture.LIGHTHOUSE] = drawLandscape(2, 640)
        artwork[fixture.SAILBOAT] = drawLandscape(1, 640)
        val remote = mode == InterfaceMode.Television
        val open = mutableStateOf(!remote)
        compose.setContent {
            if (remote) {
                val input = LocalInputModeManager.current
                LaunchedEffect(input) {
                    input.requestInputMode(InputMode.Keyboard)
                    open.value = true
                }
            }
            CompositionLocalProvider(
                LocalCommunity provides remember { CommunityContext(repository, viewer) { _, _ -> error("Unexpected comment") } },
                LocalOpenCommunityAnime provides { _: Long -> error("Unexpected navigation") },
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.Russian,
                LocalInterfaceMode provides mode,
                LocalImageNetworkAllowed provides false,
            ) {
                AuditTheme {
                    AppAppearanceTheme(me.yummydroid.app.data.AppAppearance.Classic) {
                        if (open.value) {
                            if (reviews) CommunityReviews(repository) { open.value = false }
                            else CommunityReading(repository, null) { open.value = false }
                        }
                    }
                }
            }
        }
    }

    private fun assertReadingControlsSeparated(name: String, actions: List<DpRect>) {
        for ((i, a) in actions.withIndex()) for (b in actions.drop(i + 1)) {
            assertTrue("$name overlapping footer controls: $actions",
                a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top)
        }
    }

    private fun assertReadingPage(title: String) {
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithContentDescription("Назад").assertDoesNotExist()
    }

    private fun readingPage(prefix: String, reviews: Boolean, mode: InterfaceMode = InterfaceMode.Phone) {
        val fixture = CommunityReadingRenderFixture
        val title = if (reviews) fixture.REVIEW else fixture.NEWS
        val paths = java.util.concurrent.CopyOnWriteArrayList<String>()
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            paths += request.url.encodedPath
            check(request.method == "GET" && request.header("Authorization") == null)
            fixture.response(request.url.encodedPath)
        })
        val remote = mode == InterfaceMode.Television
        showReadingPage(repository, reviews, mode)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        val heading = if (reviews) "Рецензии" else "Новости"
        assertReadingPage(heading)
        compose.onNodeWithText(if (reviews) "Новости" else "Рецензии").assertDoesNotExist()
        val row = compose.onNodeWithText(title).assertIsDisplayed().assertHasClickAction()
        if (prefix == "phone-320-large") {
            assertEquals(1.6f, textLayout(title).layoutInput.density.fontScale, .01f)
        }
        if (remote) {
            focusReadingWindow()
            row.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
                .performKeyInput { pressKey(if (reviews) Key.DirectionLeft else Key.DirectionRight) }
                .assertIsFocused()
        }
        val name = "$prefix-reading-" + if (reviews) "reviews" else "news"
        compose.captureCatalogPage("$name-list")
        if (remote) row.performKeyInput { pressKey(Key.DirectionCenter) } else row.performClick()

        val likes = "Нравится · ${fixture.LIKES}"
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(likes).fetchSemanticsNodes().isNotEmpty() }
        assertReadingPage(if (reviews) "Рецензия" else "Новость")
        compose.captureCatalogPage("$name-article")
        val author = if (reviews) "Александр Ветреный" else "Вероника Снежная"
        compose.onNodeWithText(author).assertHasClickAction().assertIsDisplayed()
        if (reviews) compose.onNodeWithText(title).assertHasClickAction()
        val opening = if (reviews) "На скамейке дрожит забытая чашка чая." else "Первые сеансы пройдут 14 января."
        val body = compose.onNode(hasScrollToIndexAction())
        if (prefix == "phone-320-large") body.performScrollToNode(hasText(opening, substring = true))
        compose.onNodeWithText(opening, substring = true).assertIsDisplayed()
        val actions = listOf(likes, "Не нравится · ${fixture.DISLIKES}", "Комментарии").map {
            compose.onNodeWithContentDescription(it).assertIsDisplayed().getUnclippedBoundsInRoot()
        }
        assertReadingControlsSeparated(name, actions)
        compose.onNodeWithContentDescription("Комментарии").assertHasClickAction()
        if (prefix == "phone-320-large") {
            // Move past the byline and opening paragraph to see the illustrated text at full scale.
            body.performScrollToIndex(2)
            compose.onNodeWithText(if (reviews) "Когда стихает музыка" else "Девять минут до рассвета")
                .assertIsDisplayed()
            compose.captureCatalogPage("$name-body")
            assertEquals(actions.last(), compose.onNodeWithContentDescription("Комментарии")
                .assertIsDisplayed().getUnclippedBoundsInRoot())
        }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertReadingPage(heading)
        row.assertIsDisplayed()
        if (remote) row.assertIsFocused()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText(heading).assertDoesNotExist()
        row.assertDoesNotExist()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(if (reviews) listOf("/reviews", "/reviews/81") else listOf("/posts", "/posts/71"), paths.toList())
    }

    private fun focusReadingWindow() {
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
    }

    @Test @Config(qualifiers = "ru-rRU-w320dp-h568dp-port-mdpi")
    fun collectionEditorNarrowPhone() = atLargeFont { collectionConflict(phone = true) }

    private fun atLargeFont(scale: Float = 1.4f, block: () -> Unit) {
        // A Dialog owns its Android view, so the parent composition's LocalDensity alone is insufficient.
        val previous = RuntimeEnvironment.getFontScale()
        try {
            RuntimeEnvironment.setFontScale(scale)
            block()
        } finally {
            RuntimeEnvironment.setFontScale(previous)
        }
    }

    @Test @Config(qualifiers = "ru-rRU-w960dp-h540dp-land-television-mdpi")
    fun collectionEditorTelevision() = collectionConflict(phone = false)

    @Test @Config(qualifiers = "ru-rRU-w960dp-h460dp-land-television-mdpi")
    fun collectionEditorTelevisionScrollsFocusedEntry() = collectionConflict(phone = false, height = 460)

    private fun focusCollectionDialog() {
        compose.runOnIdle {
            val decor = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test @Config(qualifiers = "ru-rRU-w960dp-h540dp-land-television-mdpi")
    fun collectionEditorReviewSupportsKeyboardPaging() {
        val original = CollectionDraft(title = "На выходные", language = ContentLanguage.Russian)
        fun version(ids: LongRange) = original.copy(entries = ids.map { CollectionEntry(it, "Фильм $it") })
        val edit = CollectionEdit(original, version(1L..16L))
        val latest = version(17L..32L)
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalInterfaceMode provides InterfaceMode.Television,
                LocalUiLanguage provides ContentLanguage.Russian,
            ) {
                CatalogTestSurface {
                    CollectionConflictReview(edit, latest, onDismiss = {}, onResolve = {})
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        focusCollectionDialog()
        val cancel = compose.onNodeWithText("Отмена").performSemanticsAction(SemanticsActions.RequestFocus)
        val list = compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))
        val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        fun offset() = compose.runOnIdle { range.value() }
        fun press(key: Key) {
            compose.onNode(isFocused() and hasAnyAncestor(isDialog())).performKeyInput { pressKey(key) }
            compose.mainClock.advanceTimeBy(400)
        }
        cancel.assertIsFocused()
        press(Key.DirectionUp)
        cancel.assertIsNotFocused()
        val start = offset()
        press(Key.PageDown)
        val next = offset()
        assertTrue(next > start)
        press(Key.PageUp)
        assertTrue(offset() < next)
    }

    @OptIn(ExperimentalTestApi::class)
    private fun collectionConflict(phone: Boolean, height: Int = if (phone) 568 else 540) {
        val width = if (phone) 320 else 960
        val scale = if (phone) 1.4f else 1f
        val device = if (phone) "phone-320-large" else if (height < 540) "tv-short" else "tv"
        val mine = "Японская анимация для долгих зимних вечеров в кругу семьи и друзей"
        val draft = CollectionDraft(
            title = "Зимние вечера", description = "Смотрим по выходным всей семьёй.",
            language = ContentLanguage.Russian, entries = listOf(CollectionEntry(13, "Зимняя сказка")),
        )
        fun view(version: CollectionDraft) = ViewedCollection(
            AnimeCollectionSummary(
                id = 7, title = version.title, description = "", ownerId = 42, ownerName = "", posterUrl = "",
                animeCount = version.entries.size, views = 0, likes = 0, dislikes = 0, createdAtSeconds = 0,
            ),
            viewerId = 42, editable = version,
        )
        val remote = view(draft.copy(title = "Лучшие фильмы и сериалы для семейного просмотра"))
        var attempts = 0
        compose.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalConfiguration provides Configuration(LocalConfiguration.current).apply { fontScale = scale },
                LocalDensity provides Density(LocalDensity.current.density, scale),
                LocalInterfaceMode provides if (phone) InterfaceMode.Phone else InterfaceMode.Television,
                LocalUiLanguage provides ContentLanguage.Russian,
            ) {
                CatalogTestSurface {
                    CollectionDialog(
                        id = 7, initialTitle = draft.title, repository = remember { checkNotNull(auditActions().communityRepository) },
                        viewerId = 42, onVoted = {}, onChanged = {}, onOpenAnime = {},
                        load = { view(draft) }, save = { _, _ ->
                            attempts++
                            throw CollectionConflictException(remote)
                        }, onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Изменить коллекцию").performClick()
        compose.onNode(hasSetTextAction() and hasText(draft.title)).performTextReplacement(mine)
        compose.onNodeWithText("Сохранить").performScrollTo().assertIsDisplayed().performClick()
        val review = compose.onNodeWithText("Сравнить изменения").performScrollTo().assertIsDisplayed()
        assertEquals(scale, textLayout("Сравнить изменения").layoutInput.density.fontScale, 0.01f)
        compose.mainClock.advanceTimeBy(600)
        val noticeText = "На сайте есть изменения"
        capture("$device-collection-editor-conflict", width, height, setOf(mine, noticeText, "Сравнить изменения"), dialog = true)
        val list = compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))
        val viewport = list.getUnclippedBoundsInRoot()
        fun checkVisible(node: SemanticsNodeInteraction) {
            val bounds = node.assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$bounds must fit inside $viewport", bounds.top >= viewport.top && bounds.bottom <= viewport.bottom)
        }
        val removeLabel = "Убрать «Зимняя сказка» из коллекции"
        val remove = compose.onNodeWithContentDescription(removeLabel)
        val entry = compose.onNodeWithText("Зимняя сказка")
        val notice = compose.onNodeWithText(noticeText).assertIsDisplayed().getUnclippedBoundsInRoot()
        val cancel = compose.onNodeWithText("Отмена").assertIsDisplayed().getUnclippedBoundsInRoot()
        val compare = review.getUnclippedBoundsInRoot()
        val visibility = "Только я"
        val languages = listOf("Русский", "Английский", "Украинский").map {
            compose.onNode(hasText(it) and hasAnyAncestor(isDialog()))
        }
        if (phone) {
            assertTrue(notice.bottom < cancel.top)
            assertTrue(cancel.bottom < compare.top)
            assertEquals(268.dp, cancel.right - cancel.left)
            assertEquals(cancel.left, compare.left)
            assertEquals(cancel.right, compare.right)
            list.performScrollToNode(hasText(visibility))
            checkVisible(compose.onNodeWithText(visibility).performScrollTo())
            languages.last().performScrollTo()
            val choices = languages.map { it.assertIsDisplayed().getUnclippedBoundsInRoot() }
            assertTrue(choices.zipWithNext().all { (a, b) -> a.bottom < b.top && a.left == b.left && a.right == b.right })
            capture("$device-collection-editor-settings", width, height, setOf("Язык коллекции", "Украинский"), dialog = true)
            list.performScrollToNode(hasContentDescription(removeLabel))
            remove.performScrollTo()
            entry.performScrollTo()
        } else {
            assertTrue(notice.bottom < cancel.top && cancel.right < compare.left)
            assertEquals(cancel.top, compare.top)
            assertEquals(cancel.right - cancel.left, compare.right - compare.left)
            val choices = languages.map { it.assertIsDisplayed().getUnclippedBoundsInRoot() }
            val toggle = compose.onNodeWithText(visibility).getUnclippedBoundsInRoot()
            assertTrue(toggle.right < choices.first().left)
            assertEquals(toggle.top, choices.first().top)
            assertTrue(choices.zipWithNext().all { (a, b) -> a.right < b.left && a.top == b.top })
            val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            val initial = range.value()
            if (height < 540) assertTrue(range.maxValue() > initial) else checkVisible(remove)
            focusCollectionDialog()
            val add = compose.onNodeWithText("Добавить аниме").performSemanticsAction(SemanticsActions.RequestFocus)
            add.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
            compose.mainClock.advanceTimeBy(600)
            remove.assertIsFocused()
            if (height < 540) assertTrue(range.value() > initial)
        }
        checkVisible(remove)
        checkVisible(entry)
        compose.onNodeWithContentDescription("Переместить «Зимняя сказка» вверх").assertDoesNotExist()
        compose.onNodeWithContentDescription("Переместить «Зимняя сказка» вниз").assertDoesNotExist()
        // The focused Remove button can open a separate tooltip window above the dialog.
        capture(
            "$device-collection-editor-last-entry", width, height,
            setOf("Зимняя сказка", "Сравнить изменения"), dialog = true,
        )
        review.performClick()
        val keep = compose.onNodeWithText("Оставить мои правки").performScrollTo().assertIsDisplayed()
        compose.mainClock.advanceTimeBy(600)
        capture("$device-collection-review", width, height, setOf("Сбросить мои правки", "Оставить мои правки"))
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("С моими изменениями")))
            .performScrollToNode(hasText(remote.summary.title))
        compose.onNode(hasText(remote.summary.title) and hasAnyAncestor(hasScrollToIndexAction()))
            .performScrollTo().assertIsDisplayed()
        if (phone) {
            compose.mainClock.advanceTimeBy(600)
            capture("$device-collection-review-latest", width, height, setOf(remote.summary.title))
            val discard = compose.onNodeWithText("Сбросить мои правки").getUnclippedBoundsInRoot()
            val retain = keep.getUnclippedBoundsInRoot()
            assertTrue(discard.bottom < retain.top)
            assertEquals(discard.left, retain.left)
            assertEquals(discard.right, retain.right)
        }
        keep.performClick()
        compose.onNode(hasSetTextAction() and hasText(mine)).assertExists()
        compose.onNodeWithText("Сохранить").performScrollTo().assertIsDisplayed().assertHasClickAction()
        assertEquals(1, attempts)
    }

    @Test fun phone_search() = dialog(DialogScene.Search)
    @Test fun phone_next_title() = dialog(DialogScene.NextTitle)

    @Test @Config(qualifiers = "w640dp-h280dp-land-mdpi")
    fun shortSettings() = dialog(DialogScene.Settings, 640, 280)

    @Test @Config(qualifiers = "w320dp-h568dp-mdpi")
    fun narrowSearch() = dialog(DialogScene.Search, 320, 568)

    @Test fun phone_rating_styles() {
        compose.setContent {
            ShelfTheme {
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

    private fun historyWithProgress(): YummyDroidUiState {
        val titles = catalogTitles().take(6)
        val progress = titles.mapIndexed { index, item ->
            val duration = if (index == 3) 0L else 1_420_000L
            val voice = listOf("Студия «Ветер»", "Оригинал с субтитрами", "Многоголосая озвучка", "", "Студия", "Север")[index]
            PlaybackProgress(item.id, index + 10L, item.title, item.posterUrl, "Player|$voice",
                (index + 2).toString(), if (index == 2) duration else 520_000L + index * 75_000L, duration, 20L - index)
        }
        return signedInCatalog(titles, withHistory = false).copy(
            homeSection = BrowseSection.History, historyAnime = LoadState.Ready(titles),
            historyProgress = progress.associateBy { it.animeId },
        )
    }

    @Test fun phone_history_with_progress() =
        phone("phone-history-progress", historyWithProgress(), "Ветер над заливом")

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun wide_history_with_progress() =
        television("wide-history-progress", historyWithProgress(), "Ветер над заливом")

    @Test fun phone_schedule_rated_without_general_score() = phone("phone-schedule-rated", catalog().copy(
        homeSection = BrowseSection.Schedule,
        schedule = LoadState.Ready(listOf(me.yummydroid.app.data.ScheduleAnime(
            anime(1).copy(rating = null, title = "Ветер над заливом"), 3, 12,
            java.time.Instant.now().epochSecond - 60L, java.time.Instant.now().epochSecond + 3600L,
        ))),
        auth = me.yummydroid.app.AuthUiState(profile = me.yummydroid.app.data.UserProfile(1, "Fixture", "")),
        cardAnimeMarksReady = true, cardAnimeMarksComplete = true, cardAnimeRatings = mapOf(1L to 8),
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
        compose.onNodeWithContentDescription(jump).assertDoesNotExist()
        val opener = compose.onNodeWithContentDescription("Серии").performScrollTo()
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        opener.performKeyInput { pressKey(Key.Enter) }
        compose.mainClock.advanceTimeBy(600)
        val inDialog = hasAnyAncestor(isDialog())
        fun press(key: Key, expected: String) {
            compose.onNode(isFocused() and inDialog).performKeyInput { pressKey(key) }
            compose.mainClock.advanceTimeBy(600)
            compose.onNode(hasContentDescription(expected) and inDialog).assertIsFocused().assertIsDisplayed()
        }
        compose.onNode(hasContentDescription(jump) and inDialog).performScrollTo()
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
        compose.onNode(isFocused() and inDialog).performKeyInput { pressKey(Key.Back) }
        compose.mainClock.advanceTimeBy(600)
        compose.onNode(isDialog()).assertDoesNotExist()
        opener.assertIsDisplayed().assertIsFocused()
    }

    @Test fun phone_episodes_resume() {
        val videos = (1..1181).map { video(it).copy(dubbing = "Студия озвучки", player = "HD") }
        val catalog = EpisodeCatalog(videos)
        val current = videos[507]
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalEpisodeAnime provides remember { details().copy(episodeAired = 1181, episodeCount = 1181) },
            ) {
                AppAppearanceTheme(me.yummydroid.app.data.AppAppearance.Classic) {
                    androidx.compose.material3.Surface(Modifier.requiredSize(360.dp, 800.dp)) {
                        androidx.compose.foundation.layout.Column(Modifier.verticalScroll(rememberScrollState())) {
                            ClientEpisodePicker(
                                catalog, current.groupKey, onSelectGroup = {}, onPlayVideo = {},
                                onPlayVideoWithResumeChoice = { _, _ -> }, forcedOfflineMode = false, initialEpisode = current,
                                playbackHistory = listOf(PlaybackProgress(1, current.id, "Ветер над заливом", "",
                                    current.groupKey, "508", 490_000, 1_400_000, 20)),
                            )
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        capture("phone-episodes-resume", 360, 800, setOf("508"))
    }

    @Test fun phone_episode_grid_large_title() {
        val videos = (1..1181).map(::video)
        lateinit var labels: List<String>
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                ShelfTheme {
                    labels = listOf(uiText(UiStringKey.Previous), uiText(me.yummydroid.app.R.string.ux_jump_episode),
                        uiText(UiStringKey.Next6ff11d))
                    androidx.compose.material3.Surface(Modifier.requiredSize(360.dp, 800.dp)) {
                        androidx.compose.foundation.layout.Column {
                            ClientEpisodePicker(
                                catalog = remember(videos) { EpisodeCatalog(videos) },
                                selectedGroup = null,
                                forcedOfflineMode = false,
                                onPlayVideo = {},
                                onPlayVideoWithResumeChoice = { _, _ -> },
                            )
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

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun wide_catalog_signed_in() = wideCatalog(withHistory = true)

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun wide_catalog_without_history() = wideCatalog(withHistory = false)

    private fun wideCatalog(withHistory: Boolean) {
        val name = if (withHistory) "wide-catalog-signed-in" else "wide-catalog-without-history"
        val titles = catalogTitles()
        television(name, signedInCatalog(titles, withHistory), titles[1].title)

        fun button(label: String) = compose.onNodeWithContentDescription(label)
            .assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
        val tab = button("Каталог")
        val quick = button("Меню")
        val settings = button("Настройки")
        assertEquals(tab.top, quick.top)
        assertTrue(button("Фильтры").right <= quick.left && quick.right <= settings.left)
        val destinations = listOf("Главная", "Рекомендации", "Анонсы", "Коллекции")
        destinations.forEach { compose.onNodeWithContentDescription(it).assertDoesNotExist() }

        val resumeLabel = "Продолжить воспроизведение"
        val cards = titles.take(7).map {
            compose.onNode(hasText(it.title) and !hasContentDescription(resumeLabel))
                .assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
        }
        val first = cards.first()
        val last = cards[5]
        assertEquals(first.left, tab.left + 3.dp)
        assertEquals(last.right, button("Профиль").right - 3.dp)
        assertTrue(cards.take(6).zipWithNext().all { (a, b) -> a.top == b.top && a.right <= b.left })
        assertTrue(cards[6].top >= first.bottom && cards[6].left == first.left)
        if (withHistory) {
            val resume = button(resumeLabel)
            assertTrue(tab.bottom <= resume.top && resume.bottom <= first.top)
            assertEquals(first.left, resume.left)
            assertEquals(last.right, resume.right)
            assertTrue("Resume banner is too tall: $resume", resume.bottom - resume.top <= 80.dp)
        } else {
            compose.onNodeWithContentDescription(resumeLabel).assertDoesNotExist()
            assertTrue("Empty shelf above $first", first.top - tab.bottom in 0.dp..32.dp)
        }
        assertPostersPainted(name, cards.take(6))
        compose.onNodeWithContentDescription("Меню").performClick()
        destinations.forEach { compose.onNodeWithText(it).assertHasClickAction().performScrollTo().assertIsDisplayed() }
    }

    private fun assertPostersPainted(name: String, cards: List<DpRect>) {
        val frame = checkNotNull(BitmapFactory.decodeFile("build/reports/gui-audit/$name.png"))
        cards.forEach { card ->
            // At mdpi this strip crosses the sky, below the badges and above the title gradient.
            val x = (card.left.value + 20).toInt()
            val y = (card.top.value + 40).toInt()
            assertTrue("Missing poster in $card", (y until y + 32).map { frame.getPixel(x, it) }.distinct().size > 4)
        }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun wide_details_episodes() = wideDetailsEpisodes(signedIn = false)

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun wide_details_signed_in() = wideDetailsEpisodes(signedIn = true)

    private fun wideDetailsEpisodes(signedIn: Boolean) {
        val titles = catalogTitles()
        val anime = titles.first()
        val title = anime.title
        val name = if (signedIn) "wide-details-signed-in" else "wide-details-episodes"
        val account = if (signedIn) {
            signedInCatalog(titles.drop(1), withHistory = false).copy(
                animeMark = LoadState.Ready(UserAnimeMark(UserAnimeListMark.Watching, isFavorite = true)),
            )
        } else catalog()
        val videos = (1..12).map { video(it).copy(
            dubbing = "Студия озвучки", player = "HD", views = 13_420L - it * 307, durationSeconds = 1_392 + it,
        ) }
        val alternativeVoice = if (signedIn) "Вторая студия" else null
        val variants = if (alternativeVoice == null) videos else videos + videos.map {
            it.copy(id = it.id + 100L, dubbing = alternativeVoice)
        }
        television(name, account.copy(
            featured = LoadState.Ready(titles.drop(1)),
            route = AppRoute.Details(1),
            details = LoadState.Ready(details().copy(
                title = title, description = "После долгой разлуки друзья возвращаются в приморский город.",
                posterUrl = anime.posterUrl, backdropUrl = poster(1, wide = true),
                year = anime.year, rating = anime.rating, views = anime.views, type = anime.type, status = anime.status,
                episodeAired = 12, episodeSummary = "12 / 12",
            )),
            videos = LoadState.Ready(variants), selectedVideoGroup = videos.first().groupKey,
        ), title)
        val heading = compose.onNodeWithText(title).assertIsDisplayed().getUnclippedBoundsInRoot()
        val poster = compose.onNodeWithContentDescription(title).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertHeaderColumns(poster, heading, wide = true)
        assertPostersPainted(name, listOf(poster))
        val play = compose.onNodeWithText("Смотреть").assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
        val year = compose.onNodeWithText("2025").getUnclippedBoundsInRoot()
        val rating = compose.onNodeWithText("8.7", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val views = compose.onNodeWithText("152 тыс").getUnclippedBoundsInRoot()
        assertTrue(views.left > rating.right && views.top < rating.bottom && rating.top < views.bottom)
        assertTrue(rating.right < poster.left && year.top >= rating.bottom)
        assertEquals(heading.left, play.left)
        assertEquals(12f, (play.top - year.bottom).value, 0.6f)
        val overview = compose.onNodeWithText("Об аниме").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(overview.top >= maxOf(play.bottom, poster.bottom) && overview.left == heading.left)
        if (signedIn) {
            val status = compose.onNodeWithText("Смотрю").assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
            val favorite = compose.onNode(hasText("Любимые") and hasContentDescription("Убрать из любимых на сайте"))
                .assertIsDisplayed().assertHasClickAction().assertIsSelected().getUnclippedBoundsInRoot()
            assertTrue(status.left >= play.left && status.top >= play.bottom && favorite.left > status.right)
            assertTrue(overview.top >= maxOf(status.bottom, favorite.bottom))
        }
        auditEpisodeGrid("$name-dialog", 960, 540, "Студия озвучки", alternativeVoice = alternativeVoice)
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
                    uiText(UiStringKey.Settings), uiText(UiStringKey.Account),
                )
                Column(Modifier.requiredSize(width.value, 360.dp).testTag("toolbarWindow")) {
                    YummyDroidApp(state, false, false, 0, actions)
                }
            }
        }
        for (size in listOf(456, 560, 600, 771, 772, 960, 1280)) {
            compose.runOnIdle { width.value = size.dp }
            val buttons = labels.map { compose.onNodeWithContentDescription(it).getUnclippedBoundsInRoot() }
            if (size == 456) {
                // Both groups plus the caption cannot fit. Keep the tabs below the content.
                assertTrue(buttons.take(4).all { it.top >= 296.dp })
                assertTrue(buttons.drop(4).all { it.top < 8.dp })
                compose.onNodeWithText(labels.first()).assertDoesNotExist()
                continue
            }
            val expected = if (size >= 772) 62f else 52f
            buttons.forEach { button ->
                assertEquals(buttons.first().top.value, button.top.value, 0.6f)
                assertEquals("Toolbar width at ${size}dp", 48f, (button.right - button.left).value, 0.6f)
            }
            val (sections, tools) = buttons.chunked(4)
            for (group in listOf(sections, tools)) {
                group.zipWithNext().forEach { (a, b) ->
                    assertEquals("Gap at ${size}dp", expected - 48f, (b.left - a.right).value, 0.6f)
                }
            }
            val gap = tools.first().left - sections.last().right
            assertTrue("Groups at ${size}dp", gap.value >= expected - 48f + 7f)
            val window = compose.onNodeWithTag("toolbarWindow").getUnclippedBoundsInRoot()
            // The 42dp plate is centered inside a 48dp hit target, irrespective of button pitch.
            val margin = 16f - 3f
            assertEquals(margin, (window.right - tools.last().right).value, 0.6f)
            assertEquals(margin, (sections.first().left - window.left).value, 0.6f)
            val title = compose.onNodeWithText(labels.first()).getUnclippedBoundsInRoot()
            assertTrue(title.left >= sections.last().right && title.right <= tools.first().left)
            assertEquals((sections.last().right + tools.first().left).value, (title.left + title.right).value, 2f)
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
                            uiText(UiStringKey.Settings), uiText(UiStringKey.Account))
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
            assertEquals(840.dp - 16.dp + 3.dp, tools.last().right)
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
    fun sectionToolbarKeepsPageActionsOnOppositeSidesOfTheCamera() {
        checkSectionCamera(548, 588)
    }

    @Test @Config(qualifiers = "w411dp-h860dp-port-mdpi")
    fun phoneSectionToolbarKeepsPageActionsOnOppositeSidesOfTheCamera() {
        checkSectionCamera(150, 190, phone = true)
    }

    private fun checkSectionCamera(left: Int, right: Int, phone: Boolean = false) {
        lateinit var window: View
        lateinit var labels: List<String>
        lateinit var backLabel: String
        val clicks = mutableListOf<String>()
        val state = catalog()
        compose.setContent {
            YummyDroidTheme {
                window = LocalView.current
                backLabel = uiText(R.string.ui_back)
                labels = listOf(
                    uiText(R.string.ui_search), uiText(R.string.ui_refresh),
                    uiText(R.string.home_shortcuts), uiText(R.string.ui_settings), uiText(R.string.ui_account),
                )
                CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                    CatalogPageChrome(
                        "Collections", AppScreenKey.Home, 0L, state, { clicks += it.name },
                        { clicks += "menu" }, { clicks += "settings" }, { clicks += "account" },
                        ShelfPageTools(
                            ShelfPageAction({ clicks += "refresh" }),
                            leading = ShelfPageAction({ clicks += "search" }, Icons.Default.Search, R.string.ui_search),
                        ),
                    ) { width -> assertTrue(width > 0.dp) }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(backLabel).assertDoesNotExist()
        fun button(index: Int) = compose.onNodeWithContentDescription(labels[index]).assertIsDisplayed()
        val original = button(0).getUnclippedBoundsInRoot()
        if (phone) {
            val width = with(compose.density) { window.width.toDp() }
            val inset = width - button(labels.lastIndex).getUnclippedBoundsInRoot().right
            val title = compose.onNodeWithText("Collections").assertIsDisplayed().getUnclippedBoundsInRoot()
            assertEquals((inset + original.left).value / 2, (title.left + title.right).value / 2, 1f)
        }
        setTopCamera(window, Rect(left, 0, right, 44))
        val buttons = labels.indices.map { button(it).getUnclippedBoundsInRoot() }
        for (bounds in buttons) {
            assertEquals(original.top, bounds.top)
            assertTrue("Camera [$left,$right] overlaps $bounds", bounds.right <= left.dp || bounds.left >= right.dp)
            assertEquals(48.dp, bounds.right - bounds.left)
        }
        assertTrue("Expected a split between actions: $buttons", buttons[0].right <= left.dp && buttons[1].left >= right.dp)
        compose.captureCatalogPage("android-section-camera-$left")
        button(0).performClick()
        button(1).performClick()
        setTopCamera(window, null)
        assertEquals(original, button(0).getUnclippedBoundsInRoot())
        assertEquals(listOf("search", "refresh"), clicks)
    }

    @Test @Config(qualifiers = "w840dp-h720dp-land-mdpi")
    fun standalonePageCentersTitleAndAvoidsMovingCameraInRtl() {
        lateinit var window: View
        lateinit var label: String
        var exits = 0
        compose.setContent {
            YummyDroidTheme {
                window = LocalView.current
                label = uiText(R.string.ui_back)
                CompositionLocalProvider(
                    LocalAppNavigationController provides remember { AppNavigationController() },
                    androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl,
                ) {
                    SectionPageFrame("Settings", { exits++ }) { androidx.compose.material3.Text("Interface") }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(label).assertDoesNotExist()
        val title = compose.onNodeWithText("Settings").assertIsDisplayed()
        val original = title.getUnclippedBoundsInRoot()
        assertEquals(420f, (original.left + original.right).value / 2, 1f)
        val body = compose.onNodeWithText("Interface").getUnclippedBoundsInRoot()
        for (left in listOf(780, 400, 40)) {
            setTopCamera(window, Rect(left, 0, left + 40, 44))
            val bounds = title.assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("Obstacle at $left overlaps $bounds", bounds.right <= left.dp || bounds.left >= (left + 40).dp)
            assertEquals(original.top, bounds.top)
            assertEquals(body, compose.onNodeWithText("Interface").getUnclippedBoundsInRoot())
        }
        setTopCamera(window, null)
        assertEquals(original, title.getUnclippedBoundsInRoot())
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, exits)
    }

    @Test @Config(qualifiers = "w840dp-h720dp-land-mdpi")
    fun toolbarUsesActiveDisplayWhenWindowCutoutsAreMissing() {
        val state = mutableStateOf(catalog())
        val actions = auditActions()
        lateinit var settings: String
        lateinit var shortcuts: String
        lateinit var filters: String
        lateinit var offlineProfile: String
        lateinit var window: View
        compose.setContent {
            YummyDroidTheme {
                window = LocalView.current
                settings = uiText(UiStringKey.Settings)
                shortcuts = uiText(me.yummydroid.app.R.string.home_shortcuts)
                filters = uiText(UiStringKey.Filters)
                offlineProfile = uiText(UiStringKey.AvailableOffline)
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
        camera(601)
        val menu = compose.onNodeWithContentDescription(shortcuts).assertIsDisplayed().assertHasClickAction()
        val quick = menu.getUnclippedBoundsInRoot()
        val filter = compose.onNodeWithContentDescription(filters).getUnclippedBoundsInRoot()
        assertTrue("Cutout between $filter and $quick", filter.right <= 601.dp && quick.left >= 641.dp)
        assertEquals(48.dp, quick.right - quick.left)
        assertEquals(original.top, quick.top)
        assertTrue(quick.right <= settingsBounds().left)
        camera(null)
        assertEquals(original, settingsBounds())
        compose.runOnIdle {
            state.value = state.value.copy(forcedOfflineMode = true, offlineEntries = LoadState.Ready(emptyList()))
        }
        compose.mainClock.advanceTimeBy(400)
        menu.assertDoesNotExist()
        val offline = settingsBounds()
        val saved = compose.onNodeWithContentDescription(offlineProfile).assertIsDisplayed().assertHasClickAction()
        val profileBounds = saved.getUnclippedBoundsInRoot()
        assertTrue(offline.left <= 24.dp && profileBounds.right >= 816.dp)
        assertTrue(offline.right < profileBounds.left)
        camera(732)
        val moved = settingsBounds()
        val movedProfile = saved.getUnclippedBoundsInRoot()
        for (button in listOf(moved, movedProfile)) {
            assertTrue("Offline button $button", button.right <= 732.dp || button.left >= 772.dp)
            assertEquals(48.dp, button.right - button.left)
        }
        assertTrue(moved.right < movedProfile.left)
        camera(null)
        assertEquals(offline, settingsBounds())
        assertEquals(profileBounds, saved.getUnclippedBoundsInRoot())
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

    @Test fun touchBackDetails() = checkDetailsBack(touch = true)

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun dpadBackDetails() = checkDetailsBack(touch = false)

    private fun checkDetailsBack(touch: Boolean) {
        val series = details().copy(
            description = (1..80).joinToString("\n") { "Scene $it" },
            screenshots = listOf(poster(1, wide = true)),
        )
        val root = catalog()
        val state = root.copy(
            route = AppRoute.Details(series.id), details = LoadState.Ready(series),
            videos = LoadState.Ready(listOf(video(1))), selectedVideoGroup = video(1).groupKey,
            settings = root.settings.copy(interfaceMode = if (touch) InterfaceMode.Phone else InterfaceMode.Television),
        )
        var handler: ((InputActionEvent) -> Boolean)? = null
        var navigations = 0
        val actions = noOpActions(register = { handler = it }, back = { navigations++ })
        compose.setContent { AuditTheme { YummyDroidApp(state, false, false, 0, actions) } }
        val page = compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
                hasAnyDescendant(hasText(series.title)),
        )
        val range = page.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        fun offset() = compose.runOnIdle { range.value() }
        fun back(repeatCount: Int = 0) = compose.runOnIdle {
            assertTrue(checkNotNull(handler)(InputActionEvent(InputAction.Back, repeatCount, followsPointerInput = touch)))
        }
        compose.onNodeWithText("Читать полностью").performScrollTo().performClick()
        val maxOffset = compose.runOnIdle { range.maxValue() }
        page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, maxOffset) }
        val frame = compose.onNodeWithContentDescription("Кадр 1 из 1").assertIsDisplayed()
        if (!touch) frame.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        val scrolled = offset()
        assertTrue(scrolled > 0f)
        frame.performClick()
        compose.onNode(isDialog()).assertExists()
        back(repeatCount = 1)
        compose.onNode(isDialog()).assertExists()
        back()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(scrolled, offset(), 0f)
        assertEquals(0, navigations)

        back()
        compose.mainClock.advanceTimeBy(800)
        assertEquals(0f, offset(), 0f)
        assertEquals(0, navigations)
        if (touch) compose.onNode(isFocused()).assertDoesNotExist()
        else compose.onNode(isFocused()).assertIsDisplayed()
        back(repeatCount = 1)
        assertEquals(0, navigations)
        back()
        assertEquals(1, navigations)
    }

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
    private fun signedInCatalog(titles: List<Anime>, withHistory: Boolean = true) = catalog().copy(
        featured = LoadState.Ready(titles),
        auth = me.yummydroid.app.AuthUiState(profile = me.yummydroid.app.data.UserProfile(42, "Юки", "")),
        cardAnimeMarksReady = true, cardAnimeMarksComplete = true,
        shelfResume = if (withHistory) titles.first().let {
            PlaybackProgress(it.id, 2, it.title, it.posterUrl, video(1).groupKey, "2", 510_000, 1_400_000, 20)
        } else null,
    )

    private fun catalogTitles(withArtwork: Boolean = true): List<Anime> {
        fun item(id: Int, title: String, year: Int, type: String, score: Double?, views: Long, status: String = "Вышел") =
            anime(id.toLong()).copy(
                title = title, posterUrl = if (withArtwork) poster(id) else "", year = year, rating = score,
                views = views, type = type,
                status = status, episodeCount = if (type == "Фильм") 1 else 12, episodeAired = when {
                    status == "Анонс" -> 0
                    status == "Выходит" -> 5
                    type == "Фильм" -> 1
                    else -> 12
                },
            )
        return listOf(
            item(1, "Ветер над заливом", 2025, "Сериал", 8.7, 152_300),
            item(2, "Далёкий маяк", 2024, "Фильм", 7.9, 86_100),
            item(3, "Тихий город", 2026, "ТВ", 8.1, 27_800, "Выходит"),
            item(4, "Облака над морем", 2023, "Мини-сериал", 9.2, 1_426_000),
            item(5, "Последняя станция", 2024, "Фильм", 8.4, 321_500),
            item(6, "Письма из лета", 2022, "Сериал", 7.6, 43_200),
            item(7, "Лунная регата", 2026, "ТВ", 8.3, 17_200, "Выходит"),
            item(8, "Остров туманов", 2025, "Спецвыпуск", 7.8, 63_000),
            item(9, "Неоновые огни", 2021, "Сериал", 8.9, 751_900),
            item(10, "Выше звёзд", 2027, "ТВ", null, 2_304, "Анонс"),
            item(11, "Поезд на север", 2023, "Фильм", 8.5, 328_400),
            item(12, "Сад воспоминаний", 2024, "Сериал", 8.6, 219_000),
        )
    }

    private val artwork = mutableMapOf<String, Bitmap>()

    @Suppress("DEPRECATION") // Override Coil for this composition only, leaving the app singleton alone.
    @Composable
    private fun AuditTheme(content: @Composable () -> Unit) {
        if (artwork.isEmpty()) return YummyDroidTheme(content = content)
        val context = LocalContext.current
        val resources = LocalResources.current
        val loader = remember(context, resources) {
            ImageLoader.Builder(context).components {
                add(object : Interceptor {
                    override suspend fun intercept(chain: Interceptor.Chain) =
                        if (chain.request.data == "fixture:unavailable") {
                            coil.request.ErrorResult(null, chain.request, java.io.IOException("No test cover"))
                        } else SuccessResult(
                        drawable = BitmapDrawable(resources, artwork.getValue(chain.request.data.toString())),
                        request = chain.request,
                        dataSource = DataSource.MEMORY_CACHE,
                    )
                })
            }.build()
        }
        DisposableEffect(loader) { onDispose { loader.shutdown() } }
        CompositionLocalProvider(LocalImageLoader provides loader) { YummyDroidTheme(content = content) }
    }

    private fun poster(id: Int, wide: Boolean = false): String {
        val key = "fixture:${if (wide) "backdrop" else "poster"}:$id"
        artwork.getOrPut(key) { drawLandscape(id, if (wide) 640 else 240) }
        return key
    }

    // Seeded, local artwork lets the real poster crop, overlays and contrast appear in the audit.
    private fun drawLandscape(id: Int, width: Int): Bitmap {
        val (sky, horizon) = listOf(
            0x12448A to 0x7CE3E9, 0x552C74 to 0xFFAB67, 0x1B1856 to 0xDF669A,
            0x136CA8 to 0xFCEDD0, 0x963639 to 0xFFCF78, 0x8263A3 to 0xF9B8C0,
            0x0F153D to 0x5E80DC, 0x036477 to 0xAFDED2, 0x3E156B to 0xE6606A,
            0x131441 to 0x9B6DDC, 0x2F5473 to 0xD6E4E7, 0x277875 to 0xFFD787,
        )[id - 1]
        val bitmap = Bitmap.createBitmap(width, 360, Bitmap.Config.ARGB_8888)
        val random = Random(id)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val dark = Color.rgb(19, 26, 54)
        val light = Color.rgb(255, 239, 193)
        val w = width.toFloat()
        val sun = w * if (id % 2 == 0) .67f else .32f
        val sunY = random.nextInt(90, 150).toFloat()
        with(Canvas(bitmap)) {
            fun polygon(color: Int, vararg points: Int) {
                paint.color = color
                drawPath(Path().apply {
                    moveTo(points[0].toFloat(), points[1].toFloat())
                    for (i in 2 until points.size step 2) lineTo(points[i].toFloat(), points[i + 1].toFloat())
                    close()
                }, paint)
            }
            paint.shader = LinearGradient(0f, 0f, 0f, 360f,
                intArrayOf(sky or Color.BLACK, horizon or Color.BLACK, dark), floatArrayOf(0f, .56f, 1f),
                Shader.TileMode.CLAMP)
            drawPaint(paint)
            paint.shader = null
            paint.color = 0x44FFF1C0
            drawCircle(sun, sunY, 42f, paint)
            paint.color = light
            drawCircle(sun, sunY, if (id > 6) 17f else 29f, paint)
            repeat(60) {
                drawCircle(random.nextFloat() * w, random.nextFloat() * 140f, random.nextFloat() * 1.4f, paint)
            }
            repeat(3) { layer ->
                paint.color = 0x5015244E
                drawPath(Path().apply {
                    moveTo(-40f, 211f)
                    for (x in -40..width + 40 step 38) lineTo(x.toFloat(), random.nextInt(130, 176) + layer * 17f)
                    lineTo(w + 40, 211f)
                    close()
                }, paint)
            }
            paint.color = 0x88FFF1C0.toInt()
            repeat(52) {
                val y = random.nextFloat() * 84
                val x = sun + (random.nextFloat() - .5f) * (y + 22)
                drawLine(x, 212f + y, x + random.nextInt(2, 16), 212f + y, paint)
            }
            translate((w - 240f) * .5f, 0f)
            when ((id - 1) % 6) {
                0 -> { // Sailboat
                    polygon(light, 108, 210, 146, 117, 146, 210)
                    polygon(Color.WHITE, 151, 134, 151, 210, 193, 210)
                    polygon(dark, 100, 214, 200, 214, 183, 226, 116, 226)
                }
                1 -> { // Lighthouse
                    polygon(dark, 0, 189, 98, 202, 143, 232, 0, 263)
                    polygon(light, 53, 201, 64, 112, 82, 112, 95, 205)
                    polygon(0xFFBB3540.toInt(), 59, 161, 61, 143, 87, 143, 90, 161)
                    polygon(dark, 48, 106, 73, 84, 98, 106)
                    paint.color = dark
                    drawRect(56f, 106f, 90f, 125f, paint)
                    paint.color = light
                    drawRect(61f, 108f, 85f, 119f, paint)
                }
                2 -> { // City lights
                    for (x in 0..240 step 22) {
                        val roof = random.nextInt(103, 199)
                        paint.color = dark
                        drawRect(x.toFloat(), roof.toFloat(), x + 20f, 290f, paint)
                        paint.color = light
                        for (y in roof + 5..259 step 9) for (a in x + 3..x + 16 step 6) {
                            if (random.nextBoolean()) drawRect(a.toFloat(), y.toFloat(), a + 3f, y + 4f, paint)
                        }
                    }
                }
                3 -> { // Balloon over the mountains
                    polygon(dark, 0, 201, 89, 106, 181, 210)
                    polygon(light, 50, 147, 89, 106, 131, 153, 99, 138, 82, 150, 73, 138)
                    paint.color = 0xFFF55842.toInt()
                    drawOval(150f, 91f, 193f, 141f, paint)
                    paint.color = dark
                    drawRect(166f, 144f, 177f, 152f, paint)
                }
                4 -> { // Elevated railway
                    paint.color = dark
                    drawRect(0f, 185f, 240f, 199f, paint)
                    for (x in 13..240 step 65) drawRect(x.toFloat(), 192f, x + 11f, 301f, paint)
                    drawRoundRect(54f, 159f, 260f, 184f, 8f, 8f, paint)
                    paint.color = light
                    for (x in 62..240 step 18) drawRect(x.toFloat(), 165f, x + 12f, 174f, paint)
                }
                5 -> { // Flowering branch
                    polygon(dark, 0, 80, 146, 110, 31, 101, 0, 133)
                    repeat(150) {
                        paint.color = if (random.nextBoolean()) 0xFFFFCCE1.toInt() else 0xFFD55076.toInt()
                        val x = random.nextFloat() * 153
                        drawCircle(x, 46f + x * .26f + random.nextFloat() * 65, random.nextFloat() * 8, paint)
                    }
                }
            }
        }
        return bitmap
    }

    private fun playerState(stream: LoadState<me.yummydroid.app.data.ResolvedVideoStream>) = catalog().copy(
        route = AppRoute.Player(video(1), "Fixture Anime"), playerStream = stream,
        details = LoadState.Ready(details()), videos = LoadState.Ready((1..8).map(::video)), selectedVideoGroup = video(1).groupKey,
    )
    private fun phone(name: String, state: YummyDroidUiState, expected: String? = null) =
        auditScenes(listOf(Scene(name, state, 360, 800, setOfNotNull(expected))))
    private fun television(name: String, state: YummyDroidUiState, expected: String? = null) =
        auditScenes(listOf(Scene(name, state.copy(settings = state.settings.copy(
            interfaceMode = me.yummydroid.app.data.InterfaceMode.Television)), 960, 540, setOfNotNull(expected))))

    private fun dialog(scene: DialogScene, width: Int = 360, height: Int = 800) {
        compose.activity.window.decorView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                AppAppearanceTheme(me.yummydroid.app.data.AppAppearance.Classic) {
                    androidx.compose.material3.Surface(
                        modifier = Modifier.requiredSize(width.dp, height.dp),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onBackground,
                    ) {
                        when (scene) {
                            DialogScene.Settings -> SettingsDialog(
                                me.yummydroid.app.data.AppSettings(), LoadState.Ready(emptyList()), 42_000_000L,
                                UpdateCheck.Idle, {}, {}, {}, {}, {},
                            )
                            DialogScene.About -> AboutAppDialog(
                                autoCheckUpdates = me.yummydroid.app.data.AppSettings().autoCheckUpdates,
                                onAutoCheckChange = {},
                                onCheckForUpdates = {},
                                onDismiss = {},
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
        val name = if (scene == DialogScene.Settings) "$device-settings" else "$device-dialog-${scene.name.lowercase()}"
        capture(name, width, height, setOf(scene.fixtureText),
            dialog = scene == DialogScene.About || scene == DialogScene.NextTitle)
        if (scene == DialogScene.About) assertNoDialogHeader("О приложении")
        if (scene == DialogScene.Settings) {
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithText("Настройки").assertIsDisplayed()
            compose.onNodeWithContentDescription("Назад").assertDoesNotExist()
            if (width == 360) {
                compose.onNodeWithContentDescription("Разделы").assertIsDisplayed().assertHasClickAction()
            } else {
                compose.onNodeWithContentDescription("Разделы").assertDoesNotExist()
                compose.onNode(isSelectable() and hasText(scene.fixtureText)).assertIsDisplayed().assertIsSelected()
            }
            compose.onNodeWithText("Язык интерфейса").assertIsDisplayed().assertHasClickAction()
        }
    }

    private fun auditActions() = noOpActions(
        repository = YummyAnimeRepository(api = profileNavigationApi { error("Unexpected request in visual fixture") }),
    )

    private fun auditScenes(scenes: List<Scene>) {
        val scene = mutableStateOf(scenes.first())
        val actions = auditActions()
        compose.mainClock.autoAdvance = true
        compose.setContent {
            val density = LocalDensity.current
            val scale = scene.value.fontScale
            val configuration = Configuration(LocalConfiguration.current).apply {
                screenWidthDp = scene.value.width
                screenHeightDp = scene.value.height
                if (scale != null) fontScale = scale
            }
            CompositionLocalProvider(
                LocalConfiguration provides configuration,
                LocalDensity provides if (scale == null) density else Density(density.density, scale),
            ) {
                AuditTheme {
                    androidx.compose.material3.Surface(
                        modifier = Modifier.requiredSize(scene.value.width.dp, scene.value.height.dp),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onBackground,
                    ) {
                        YummyDroidApp(scene.value.state, false, false, 0, actions)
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

    private fun capture(
        name: String, width: Int, height: Int, expectedText: Set<String> = emptySet(), dialog: Boolean = false,
    ) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(48))
        compose.waitForIdle()
        val roots = if (dialog) listOf(compose.onNode(isDialog()).fetchSemanticsNode())
            else compose.onAllNodes(isRoot()).fetchSemanticsNodes()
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
            val content = if (dialog) {
                val window = (semanticsRoot.root as ViewRootForTest).view.rootView
                assertTrue("$name must capture the dialog window", window !== compose.activity.window.decorView)
                window
            } else {
                android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .lastOrNull { it.isShown && it.width > 0 && it.height > 0 }
                    ?: compose.activity.findViewById<View>(android.R.id.content)
            }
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
        val fontScale: Float? = null,
    )

    private enum class DialogScene(val fixtureText: String) {
        About(me.yummydroid.app.BuildConfig.VERSION_NAME),
        Settings("Интерфейс и каталог"),
        Search("Fixture search"),
        NextTitle("Next fixture"),
    }

    private fun anime(id: Long) = Anime(
        id = id, title = "Fixture Anime $id", description = "Offline render fixture", posterUrl = "", animeUrl = "",
        year = 2025, rating = 8.2, views = 42, status = "ongoing", type = "TV", genres = listOf("Action"), blockedIn = emptyList(),
        episodeAired = 3, episodeCount = 12,
    )

    @Test
    fun missingViewsDoNotProduceZeroNextToKnownListCounts() {
        val title = mutableStateOf(details().copy(views = 0, listsCount = 17))
        compose.setContent {
            AuditTheme { DetailsViewCounts(title.value) }
        }
        compose.onNodeWithText("17").assertIsDisplayed()
        compose.onNodeWithText("0").assertDoesNotExist()
        compose.runOnIdle { title.value = details() }
        compose.onNodeWithText("42").assertIsDisplayed()
        compose.onNodeWithText("17").assertDoesNotExist()
    }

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
}
