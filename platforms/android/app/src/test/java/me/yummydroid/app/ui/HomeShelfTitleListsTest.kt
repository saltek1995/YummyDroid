package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import me.yummydroid.app.LoadState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.R
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.watchHistoryAnime
import me.yummydroid.app.watchHistoryProgress
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h568dp-mdpi")
class HomeShelfTitleListsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun catalogMenuRefreshChecksCurrentLoadingAndConsumesRapidPressesOnce() {
        val initial = YummyDroidUiState(
            settings = AppSettings(interfaceMode = InterfaceMode.Phone, contentLanguage = ContentLanguage.Russian),
            featured = LoadState.Ready(listOf(watchHistoryAnime(1))),
        )
        val state = mutableStateOf(initial)
        var refreshes = 0
        val actions = noOpActions(repository = recommendationRepository(), refresh = { refreshes++ })
        compose.setContent { YummyDroidTheme { YummyDroidApp(state.value, false, false, 0, actions) } }
        val menu = compose.onNodeWithContentDescription("Меню")
        val refresh = compose.onNodeWithText("Обновить каталог")
        menu.performClick()
        refresh.performScrollTo().assertIsEnabled()
        for (busy in listOf(
            initial.copy(featured = LoadState.Loading),
            initial.copy(featuredPaging = PagingUiState(isLoadingMore = true)),
            initial.copy(featuredPaging = PagingUiState(retainedRefresh = true)),
            initial.copy(searchQuery = "title", searchResults = LoadState.Loading),
        )) {
            compose.runOnIdle { state.value = busy }
            refresh.performScrollTo().assertIsNotEnabled().performTouchInput { click() }
        }
        compose.runOnIdle {
            assertEquals(0, refreshes)
            state.value = initial.copy(featuredPaging = PagingUiState(retainedRefresh = true, error = "offline"))
        }
        refresh.performScrollTo().assertIsEnabled()
        // Deliver both presses before Compose detaches the menu row.
        refresh.performSemanticsAction(SemanticsActions.OnClick) { click ->
            click()
            click()
        }
        refresh.assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, refreshes) }
        menu.performClick()
        refresh.performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(2, refreshes) }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun changingPageHeadersPreservesPosterSizeAndChangingAppearanceResizesIt() {
        val header = mutableStateOf(64.dp)
        val size = mutableStateOf(PosterCardSize.Standard)
        val title = watchHistoryAnime(1L).copy(title = "На берегу")
        show(InterfaceMode.Television) {
            CompositionLocalProvider(LocalPosterCardSize provides size.value) {
                ShelfOverlay(header = { Spacer(Modifier.height(header.value)) }) {
                    ShelfGrid(rememberLazyGridState(), Modifier.fillMaxSize()) { _, posterWidth ->
                        item { AnimeCard(title, posterWidth) {} }
                    }
                }
            }
        }
        fun poster() = compose.onNodeWithText(title.title).assertIsDisplayed().getUnclippedBoundsInRoot()
        val widths = PosterCardSize.entries.associateWith { setting ->
            compose.runOnIdle { size.value = setting }
            val before = poster()
            compose.runOnIdle { header.value = 320.dp }
            val after = poster()
            assertEquals(before.left, after.left)
            assertEquals(before.right, after.right)
            assertEquals(before.bottom - before.top, after.bottom - after.top)
            assertEquals(256.dp, after.top - before.top)
            compose.runOnIdle { header.value = 64.dp }
            before.right - before.left
        }
        assertTrue(widths.getValue(PosterCardSize.Compact) < widths.getValue(PosterCardSize.Standard))
        assertTrue(widths.getValue(PosterCardSize.Standard) < widths.getValue(PosterCardSize.Large))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun similarRecommendationsWrapTheWholeSourceTitleAboveTheFirstPoster() {
        val source = "История о том, как мы с друзьями встретили рассвет на далёком берегу моря"
        val recent = watchHistoryProgress(10, 20, updatedAtMs = 30).copy(animeTitle = source)
        val repository = recommendationRepository()
        show(InterfaceMode.Phone) {
            HomeRecommendationsDialog(repository, null, recent, {}, {})
        }
        awaitTitle("Тихий город")
        compose.onNodeWithText("Похожие").performClick()
        awaitTitle("Другой берег")
        val layouts = mutableListOf<TextLayoutResult>()
        val label = compose.onNodeWithText("Похоже на «$source» из вашей истории").assertIsDisplayed()
        label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.single().lineCount > 1)
        assertTrue(!layouts.single().hasVisualOverflow)
        val first = compose.onNodeWithText("Другой берег").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(label.getUnclippedBoundsInRoot().bottom <= first.top)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowRecommendationsKeepBothTabsAndRefreshOnTheSameRow() {
        recommendations(InterfaceMode.Phone)
        compose.onNodeWithText("Выбор сайта").assertIsSelected()
        val card = compose.onNode(hasText("Тихий город") and hasText("2025 • Сериал"))
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        assertEquals((card.right - card.left).value * 1.5f, (card.bottom - card.top).value, 1f)
        compose.captureCatalogPage("phone-home-recommendations")
        compose.onNodeWithContentDescription("Скрыть «Тихий город»").assertDoesNotExist()
        val controls = listOf(
            compose.onNodeWithText("Выбор сайта"),
            compose.onNodeWithText("Похожие"),
            compose.onNodeWithContentDescription("Обновить"),
        ).map { it.assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot() }
        assertTrue(controls.maxOf { it.top } < controls.minOf { it.bottom })
        assertTrue(controls.zipWithNext().all { (left, right) -> left.right <= right.left })
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun remoteMovesFromTheTitleUpToRefreshAndTabs() {
        recommendations(InterfaceMode.Television)
        focusPage()
        val title = compose.onNodeWithText("Тихий город")
        title.performSemanticsAction(SemanticsActions.RequestFocus)
        title.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithContentDescription("Обновить").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("Похожие").assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun recommendationTabArrowsSelectWithoutEnterAndKeepRefreshReachable() {
        recommendations(InterfaceMode.Television)
        focusPage()
        val site = compose.onNodeWithText("Выбор сайта")
        val similar = compose.onNodeWithText("Похожие")
        val stripTop = site.getUnclippedBoundsInRoot().top
        site.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        awaitTitle("Другой берег")
        assertEquals(stripTop, site.getUnclippedBoundsInRoot().top)
        similar.assertIsSelected().assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithContentDescription("Обновить").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        similar.assertIsSelected().assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        awaitTitle("Тихий город")
        site.assertIsSelected().assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun rapidTabReversalAndOuterArrowsKeepTheRecommendationsOpen() {
        recommendations(InterfaceMode.Television)
        focusPage()
        val site = compose.onNodeWithText("Выбор сайта")
        site.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performKeyInput {
                pressKey(Key.DirectionLeft)
                pressKey(Key.DirectionRight)
                pressKey(Key.DirectionLeft)
                pressKey(Key.DirectionUp)
            }
        site.assertIsSelected().assertIsFocused()
        compose.onNodeWithText("Тихий город").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun firstResponseDoesNotStealFocusAfterTheViewerMovedToRefresh() {
        val release = CountDownLatch(1)
        try {
            recommendations(InterfaceMode.Television, delayFeed = release)
            focusPage()
            val refresh = compose.onNodeWithContentDescription("Обновить")
            compose.onNodeWithText("Похожие").performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            refresh.assertIsFocused()
            release.countDown()
            awaitTitle("Тихий город")
            refresh.assertIsFocused()
        } finally {
            release.countDown()
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun remoteStepsBetweenPostersAndChangesSourceOnlyAtTheRowEdge() {
        recommendations(InterfaceMode.Television)
        focusPage()
        val title = compose.onNodeWithText("Тихий город")
        title.performSemanticsAction(SemanticsActions.RequestFocus)
        title.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        for (name in listOf("Тихий город", "Далёкий маяк", "Сад воспоминаний", "Лунная регата")) {
            compose.onNodeWithText("Выбор сайта").assertIsSelected()
            compose.onNodeWithText(name).assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        }
        awaitTitle("Другой берег")
        compose.onNodeWithText("Похожие").assertIsSelected()
        compose.onNodeWithText("Другой берег").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Другой берег").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        awaitTitle("Тихий город")
        compose.onNodeWithText("Выбор сайта").assertIsSelected()
        compose.onNodeWithText("Лунная регата").assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun downEntersTheGridAndUpFromAnotherPosterReturnsToRefresh() {
        recommendations(InterfaceMode.Television)
        focusPage()
        compose.onNodeWithText("Выбор сайта").performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Тихий город").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Далёкий маяк").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithContentDescription("Обновить").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Тихий город").assertIsFocused()
    }

    @Test
    fun swipingAcrossARecommendationSwitchesSourcesWithoutOpeningIt() {
        recommendations(InterfaceMode.Phone)
        compose.onNodeWithText("Тихий город").performTouchInput { swipeLeft() }
        awaitTitle("Другой берег")
        compose.onNodeWithText("Другой берег").performTouchInput { swipeLeft() }
        compose.onNodeWithText("Похожие").assertIsSelected()
        compose.onNodeWithText("Другой берег").performTouchInput { swipeRight() }
        awaitTitle("Тихий город")
        compose.onNodeWithText("Выбор сайта").assertIsSelected()
    }

    @Test
    fun recommendationsWithoutHistoryHaveNoSecondSource() {
        recommendations(InterfaceMode.Phone, hasRecent = false)
        compose.onNodeWithText("Выбор сайта").performTouchInput { swipeLeft() }
        compose.onNodeWithText("Похожие").assertDoesNotExist()
        compose.onNodeWithText("Тихий город").assertIsDisplayed()
    }

    @Test
    fun singleSourceKeepsTheRemoteOnTheSamePosterAtTheBottomAndRightEdges() {
        recommendations(InterfaceMode.Television, hasRecent = false)
        focusPage()
        compose.onNodeWithText("Далёкий маяк").performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionDown) }
        val last = compose.onNodeWithText("Лунная регата")
        last.assertIsFocused().performKeyInput {
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionRight)
        }
        last.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText("Далёкий маяк").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithContentDescription("Обновить").assertIsFocused()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun upcomingShowsTheLoadedCountAndOnlyAvailableMetadata() {
        val poster = "android.resource://${compose.activity.packageName}/${R.drawable.app_banner_full}"
        val titles = listOf(
            watchHistoryAnime(1).copy(title = "Выше звёзд", year = 2027, type = "Фильм"),
            watchHistoryAnime(2).copy(title = "Облака над морем", year = 2028, type = "Сериал", posterUrl = poster),
            watchHistoryAnime(3).copy(title = "Поезд на север", year = null, type = "Спецвыпуск"),
        )
        var loads = 0
        var opened: Long? = null
        show(InterfaceMode.Phone) {
            SiteCatalogDialog(
                action = SiteMenuAction.Announcements,
                load = { _, _ ->
                    when (++loads) {
                        1 -> titles
                        2 -> error("Refresh failed")
                        else -> titles.takeLast(1)
                    }
                },
                open = { opened = it }, dismiss = {},
            )
        }
        compose.assertCatalogPage("Анонсы")
        assertShelfCount("Анонсы", "3")
        val card = compose.onNode(hasText("Выше звёзд") and hasText("2027 • Фильм")).assertIsDisplayed()
        val bounds = card.getUnclippedBoundsInRoot()
        assertTrue(kotlin.math.abs((bounds.bottom - bounds.top).value - (bounds.right - bounds.left).value * 1.5f) <= 1f)
        compose.captureCatalogPage("phone-home-upcoming")
        compose.onNodeWithContentDescription("Обновить").performClick()
        card.assertIsDisplayed()
        compose.onNodeWithContentDescription("Обновить").assertDoesNotExist()
        compose.captureCatalogPage("phone-home-upcoming-error")
        compose.onNodeWithContentDescription("Повторить").performClick()
        compose.assertCatalogPage("Анонсы")
        assertShelfCount("Анонсы", "1")
        compose.onNode(hasText("Поезд на север") and hasText("Спецвыпуск")).performClick()
        compose.runOnIdle { assertEquals(3L, opened) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun ongoingRetriesTheFailedPageWithoutReplacingEarlierCards() {
        val offsets = mutableListOf<Int>()
        show(InterfaceMode.Phone) {
            SiteCatalogDialog(
                action = SiteMenuAction.Ongoing,
                load = { offset, limit ->
                    offsets += offset
                    when (offsets.size) {
                        1 -> List(limit) { watchHistoryAnime(it + 1L) }
                        2 -> error("Next page failed")
                        else -> listOf(watchHistoryAnime(25))
                    }
                },
                open = {}, dismiss = {},
            )
        }
        compose.assertCatalogPage("Онгоинги")
        val grid = compose.onNode(hasScrollToIndexAction())
        compose.onNodeWithText("Anime 1").assertIsDisplayed()
        compose.captureCatalogPage("phone-home-ongoing")
        grid.performScrollToIndex(23)
        compose.onNodeWithText("Anime 24").assertExists()
        val retry = compose.onNodeWithContentDescription("Повторить").assertIsDisplayed().getUnclippedBoundsInRoot()
        val error = compose.onNodeWithText("Не удалось загрузить тайтлы.")
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(error.top >= retry.bottom, "Error $error touches toolbar $retry")
        assertTrue(error.left >= 20.dp, "Missing message inset in $error")
        compose.captureCatalogPage("phone-home-ongoing-error")
        compose.onNodeWithContentDescription("Повторить").performClick()
        grid.performScrollToIndex(24)
        compose.onNodeWithText("Anime 25").assertIsDisplayed()
        compose.onNodeWithText("Не удалось загрузить тайтлы.").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(0, 24, 24), offsets) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun topUsesThePageGridAndStopsAtOneHundredTitles() {
        val offsets = mutableListOf<Int>()
        show(InterfaceMode.Phone) {
            SiteCatalogDialog(
                action = SiteMenuAction.Top,
                load = { offset, limit ->
                    offsets += offset
                    List(limit) { watchHistoryAnime(offset + it + 1L) }
                },
                open = {}, dismiss = {},
            )
        }
        compose.assertCatalogPage("ТОП 100")
        val grid = compose.onNode(hasScrollToIndexAction())
        for (index in listOf(23, 47, 71, 95, 99)) {
            grid.performScrollToIndex(index)
            compose.onNodeWithText("Anime ${index + 1}").assertIsDisplayed()
        }
        compose.onNodeWithText("ТОП 100").assertIsDisplayed()
        compose.onNodeWithText("100").assertDoesNotExist()
        compose.onNodeWithContentDescription("Обновить").assertIsDisplayed().assertHasClickAction()
        compose.captureCatalogPage("phone-home-top")
        compose.runOnIdle { assertEquals(listOf(0, 24, 48, 72, 96), offsets) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun shortTopKeepsTheActualCount() {
        show(InterfaceMode.Phone) {
            SiteCatalogDialog(
                action = SiteMenuAction.Top,
                load = { _, _ -> List(3) { watchHistoryAnime(it + 1L) } },
                open = {}, dismiss = {},
            )
        }
        assertShelfCount("ТОП 100", "3")
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun randomRetriesAndOpensOneTitleWithoutShowingAList() {
        val requests = mutableListOf<Pair<Int, Int>>()
        val opened = mutableListOf<Long>()
        show(InterfaceMode.Phone) {
            SiteCatalogDialog(
                action = SiteMenuAction.Random,
                load = { offset, limit ->
                    requests += offset to limit
                    if (requests.size == 1) error("Random failed")
                    listOf(watchHistoryAnime(51))
                },
                open = { opened += it }, dismiss = {},
            )
        }
        compose.onNodeWithText("Повторить").assertIsDisplayed()
        compose.captureCatalogPage("phone-home-random-error", dialog = true)
        compose.onNodeWithText("Повторить").performClick()
        compose.onNodeWithText("Anime 51").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(0 to 1, 0 to 1), requests)
            assertEquals(listOf(51L), opened)
        }
    }

    @Test
    fun returningFromRandomRestoresTheSameMenuWithoutReloadingForAnotherViewer() {
        val requests = AtomicInteger()
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            check(request.url.encodedPath == "/anime")
            requests.incrementAndGet()
            """[{"anime_id":51,"title":"Маяк","year":2025}]"""
        })
        val title = mutableStateOf<Long?>(null)
        val viewer = mutableStateOf<Long?>(null)
        lateinit var showMenu: (SiteMenuAction) -> Unit
        show(InterfaceMode.Television) {
            showMenu = rememberSiteMenu(
                active = title.value == null, repository = repository,
                viewer = viewer.value, revision = 0, navigation = null,
                openAnime = { title.value = it },
            )
        }
        compose.runOnIdle { showMenu(SiteMenuAction.Home) }
        compose.onNodeWithText("Случайное").performScrollTo().performClick()
        compose.waitUntil(5_000) { title.value == 51L }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { title.value = null }
        compose.onNodeWithText("Случайное").assertIsDisplayed()
        compose.onNodeWithText("Главная").assertExists()
        compose.runOnIdle { viewer.value = 42L }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, requests.get()) }
    }

    @Test
    fun closingRandomIgnoresALateTitle() {
        val response = CompletableDeferred<Unit>()
        val opened = mutableListOf<Long>()
        val showing = androidx.compose.runtime.mutableStateOf(true)
        show(InterfaceMode.Phone) {
            if (showing.value) SiteCatalogDialog(
                action = SiteMenuAction.Random,
                load = { _, _ ->
                    response.await()
                    listOf(watchHistoryAnime(51))
                },
                open = { opened += it }, dismiss = { showing.value = false },
            )
        }
        compose.onNode(isDialog()).assertExists()
        compose.onNode(hasDialogTitle("Случайное")).performSemanticsAction(SemanticsActions.Dismiss)
        response.complete(Unit)
        compose.waitForIdle()
        compose.onNode(hasDialogTitle("Случайное")).assertDoesNotExist()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
    }

    private fun assertShelfCount(title: String, count: String) {
        compose.onNodeWithText("Аниме").assertDoesNotExist()
        val caption = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
        val badge = compose.onNodeWithText(count).assertIsDisplayed().getUnclippedBoundsInRoot()
        val refresh = compose.onNodeWithContentDescription("Обновить").getUnclippedBoundsInRoot()
        assertTrue(caption.right <= badge.left && badge.right <= refresh.left)
        assertTrue(caption.top < badge.bottom && badge.top < caption.bottom && caption.top < refresh.bottom && refresh.top < caption.bottom)
    }

    private fun focusPage() {
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
    }

    private fun recommendations(mode: InterfaceMode, hasRecent: Boolean = true, delayFeed: CountDownLatch? = null) {
        val repository = recommendationRepository(delayFeed)
        val recent = if (hasRecent) watchHistoryProgress(10, 20, updatedAtMs = 30) else null
        show(mode) {
            HomeRecommendationsDialog(
                repository, null, recent, { error("Unexpected dismiss") }, { error("Unexpected open") },
            )
        }
        compose.assertCatalogPage("Рекомендации")
        if (delayFeed == null) awaitTitle("Тихий город")
    }

    private fun recommendationRepository(delayFeed: CountDownLatch? = null) =
        YummyAnimeRepository(api = profileNavigationApi { request ->
            if (request.url.encodedPath == "/anime/10/recommendations") {
                return@profileNavigationApi """[{"anime_id":20,"title":"Другой берег"}]"""
            }
            if (request.url.encodedPath == "/anime") return@profileNavigationApi "[]"
            check(request.url.encodedPath == "/feed")
            if (delayFeed != null) check(delayFeed.await(10, TimeUnit.SECONDS))
            """{"recommends":[
                {"anime_id":1,"title":"Тихий город","year":2025,"rating":8.7,"type":{"name":"Сериал"}},
                {"anime_id":2,"title":"Далёкий маяк","year":2024,"rating":7.9,"type":{"name":"Фильм"}},
                {"anime_id":3,"title":"Сад воспоминаний","year":2026,"rating":8.1,"type":{"name":"Сериал"}},
                {"anime_id":4,"title":"Лунная регата","year":2025,"type":{"name":"ТВ"}}
            ]}"""
        })

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun phonePageKeepsTheBottomBarAndBothRecommendationSources() {
        fullPage(InterfaceMode.Phone)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun widePageUsesContentWidthTabsAndFocusesPostersDirectly() {
        fullPage(InterfaceMode.Television)
        val site = compose.onNodeWithText("Выбор сайта")
        val bounds = site.getUnclippedBoundsInRoot()
        assertTrue((bounds.right - bounds.left).value < 180)
        focusPage()
        site.performSemanticsAction(SemanticsActions.RequestFocus)
        site.performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Тихий город").assertIsFocused()
        compose.onNodeWithContentDescription("Скрыть «Тихий город»").assertDoesNotExist()
        compose.captureCatalogPage("tv-page-recommendations-focused")
    }

    private fun fullPage(mode: InterfaceMode) {
        val device = if (mode == InterfaceMode.Phone) "phone" else "tv"
        val actions = noOpActions(repository = recommendationRepository())
        val catalog = listOf(
            "Ветер над заливом", "Ночная станция", "Письма из лета", "Остров туманов",
            "Город на закате", "Зимний сад", "Небесный экспресс", "По дороге к морю",
        ).mapIndexed { index, title -> watchHistoryAnime(100L + index).copy(title = title, type = "Сериал") }
        val state = YummyDroidUiState(
            settings = AppSettings(interfaceMode = mode, contentLanguage = ContentLanguage.Russian),
            featured = LoadState.Ready(catalog), searchResults = LoadState.Ready(emptyList()),
            shelfResume = watchHistoryProgress(10, 20, updatedAtMs = 30).copy(animeTitle = "Маяк"),
        )
        compose.setContent { YummyDroidTheme { YummyDroidApp(state, false, false, 0, actions) } }
        val catalogTab = compose.onNodeWithContentDescription("Каталог").assertIsDisplayed().assertIsSelected()
        val originalTab = catalogTab.getUnclippedBoundsInRoot()
        compose.onNodeWithText(catalog.first().title).assertIsDisplayed()
        compose.captureCatalogPage("$device-page-catalog")
        compose.onNodeWithContentDescription("Меню").performClick()
        compose.onNodeWithText("Рекомендации").performScrollTo().performClick()
        awaitTitle("Тихий город")
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithContentDescription("Назад").assertDoesNotExist()
        assertEquals(originalTab, catalogTab.assertIsDisplayed().getUnclippedBoundsInRoot())
        listOf("История", "График", "Загрузки").forEach {
            compose.onNodeWithContentDescription(it).assertIsDisplayed()
        }
        compose.onNodeWithText("Выбор сайта").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("Похожие").assertIsDisplayed()
        compose.captureCatalogPage("$device-page-recommendations")
    }

    private fun awaitTitle(title: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun show(mode: InterfaceMode, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalInterfaceMode provides mode,
                LocalUiLanguage provides ContentLanguage.Russian,
            ) {
                CatalogTestSurface(content = content)
            }
        }
    }
}

// Isolated pages skip the app host that normally paints the window background.
@Composable
internal fun CatalogTestSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    YummyDroidTheme {
        AppAppearanceTheme(AppAppearance.Classic) {
            CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { content() }
            }
        }
    }
}
