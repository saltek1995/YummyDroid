package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.watchHistoryAnime
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import me.yummydroid.app.data.PosterCardSize
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class)
class LibraryToolbarLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun wideLibraryLetsUpReachPageChromeAndRightReachActionsAfterTheLastTab() {
        var loads = 0
        var exitsUp = 0
        val page = Modifier.onKeyEvent { event ->
            if (event.key != Key.DirectionUp || event.type != KeyEventType.KeyDown) return@onKeyEvent false
            exitsUp++
            true
        }
        openLibrary(modifier = page) {
            loads++
            emptyList()
        }
        val tab = compose.onNodeWithText("All").assertIsSelected()
        val actions = compose.onNodeWithContentDescription("Library actions").assertIsDisplayed()
        assertEquals(tab.getUnclippedBoundsInRoot().top, actions.getUnclippedBoundsInRoot().top)
        compose.onNodeWithContentDescription("Library settings").assertDoesNotExist()
        compose.captureCatalogPage("tv-library-toolbar")
        enableRemoteInput()
        tab.performSemanticsAction(SemanticsActions.RequestFocus)
        tab.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.runOnIdle { assertEquals(1, exitsUp) }
        repeat(3) {
            tab.assertIsSelected().assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            compose.onNodeWithText("Watching").assertIsSelected().assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionLeft) }
        }
        tab.assertIsSelected().assertIsFocused()
        compose.runOnIdle { assertEquals(2, loads) }
        val last = compose.onNodeWithText("Dropped").performClick().assertIsSelected()
        last.performSemanticsAction(SemanticsActions.RequestFocus)
        last.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        actions.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.runOnIdle { assertEquals(2, exitsUp) }
        actions.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        last.assertIsSelected().assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun reversingAtTheGridEdgeKeepsFocusOnThePreviouslySelectedCard() {
        openLibrary { filters ->
            if (filters.userMarks.size > 1) listOf(watchHistoryAnime(1), watchHistoryAnime(2))
            else listOf(watchHistoryAnime(3))
        }
        enableRemoteInput()
        val last = compose.onNodeWithText("Anime 2")
        last.performSemanticsAction(SemanticsActions.RequestFocus)
        repeat(2) {
            last.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            compose.onNodeWithText("Watching").assertIsSelected()
            compose.onNodeWithText("Anime 3").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
            compose.onNodeWithText("All").assertIsSelected()
        }
        last.assertIsFocused()
        compose.captureCatalogPage("tv-library-content")
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun delayedLibraryCardsReceiveFocusOnTheIncomingEdgeOfTheSameRow() {
        val columns = calculateAdaptiveGrid(960.dp, PosterCardSize.Standard, compose.density.fontScale).columns
        val result = CompletableDeferred<List<Anime>>()
        openLibrary { filters ->
            if (filters.userMarks.size > 1) List(columns + 1) { watchHistoryAnime(it + 1L) } else result.await()
        }
        enableRemoteInput()
        val last = compose.onNodeWithText("Anime ${columns + 1}")
        last.performSemanticsAction(SemanticsActions.RequestFocus)
        last.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Watching").assertIsSelected()
        compose.runOnIdle { result.complete(List(columns * 2) { watchHistoryAnime(it + 101L) }) }
        compose.onNodeWithText("Anime ${columns + 101}").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        last.assertIsFocused()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun aLoadingOrEmptyGridKeepsTheSelectedTabReachableFromTheRemote() {
        val result = CompletableDeferred<List<Anime>>()
        openLibrary { filters ->
            if (filters.userMarks.size > 1) listOf(watchHistoryAnime(1)) else result.await()
        }
        enableRemoteInput()
        val card = compose.onNodeWithText("Anime 1")
        card.performSemanticsAction(SemanticsActions.RequestFocus)
        card.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        val watching = compose.onNodeWithText("Watching").assertIsSelected().assertIsFocused()
        compose.captureCatalogPage("tv-library-loading")
        compose.runOnIdle { result.complete(emptyList()) }
        compose.captureCatalogPage("tv-library-empty")
        watching.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("All").assertIsSelected().assertIsFocused()
        card.assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun narrowLibraryKeepsLongTabAndActionsOnOneLine() {
        openLibrary()
        compose.captureCatalogPage("phone-library-toolbar")
        val tab = compose.onNodeWithText("Postponed").performScrollTo().assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val actions = compose.onNodeWithContentDescription("Library actions").assertIsDisplayed()
        val button = actions.getUnclippedBoundsInRoot()
        assertTrue(tab.right <= button.left)
        assertEquals(button.top, tab.top)
        compose.onNodeWithText("Library settings").assertDoesNotExist()
        actions.performClick()
        compose.onNodeWithText("All library tabs").assertIsDisplayed()
        compose.onNodeWithText("Library settings").assertIsDisplayed()
        compose.onNodeWithText("Refresh").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    fun librarySwipesRestoreTheViewportWithoutOpeningTitlesOrPrefetchingTabs() {
        val requests = mutableListOf<Set<String>>()
        val titles = listOf("Тихий город", "Ветер над заливом", "Сад воспоминаний", "Маяк за горизонтом")
        openLibrary(ContentLanguage.Russian) { filters ->
            requests += filters.userMarks
            if (filters.userMarks.size > 1) (1L..60L).map { id ->
                watchHistoryAnime(id).copy(title = titles.getOrNull((id - 1).toInt()) ?: "Тайтл $id")
            } else emptyList()
        }
        val grid = compose.onNode(hasScrollToIndexAction())
        val firstTab = compose.onNodeWithText("Все")
        firstTab.assertIsSelected()
        val tabTop = firstTab.getUnclippedBoundsInRoot().top
        compose.captureCatalogPage("phone-library-content")
        grid.performTouchInput { swipeRight() }
        grid.performTouchInput { swipe(center, center - Offset(25f, 0f), durationMillis = 180) }
        grid.performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, requests.size) }
        firstTab.assertIsSelected()
        grid.performScrollToIndex(30)
        compose.onNodeWithText("Тайтл 31").assertIsDisplayed()
        grid.performTouchInput { swipeLeft() }
        val watching = compose.onNodeWithText("Смотрю").assertIsSelected()
        assertEquals(tabTop, watching.getUnclippedBoundsInRoot().top)
        compose.runOnIdle { assertEquals(2, requests.size) }
        compose.onNodeWithText("В этом списке пока нет аниме.").performTouchInput { swipeRight() }
        firstTab.assertIsSelected()
        compose.onNodeWithText("Тайтл 31").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, requests.size) }
        compose.onNodeWithContentDescription("Действия библиотеки").performClick()
        compose.onNode(isDialog()).assertExists()
        compose.captureCatalogPage("phone-library-actions", dialog = true)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    fun reversingBeforeTheFirstResultCancelsTheLoadAndKeepsTheToolbarInPlace() {
        var allLoads = 0
        var watchingLoads = 0
        var cancelled = false
        openLibrary { filters ->
            if (filters.userMarks.size > 1) {
                allLoads++
                emptyList()
            } else {
                watchingLoads++
                if (watchingLoads == 1) {
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }
                listOf(watchHistoryAnime(watchingLoads.toLong()))
            }
        }
        val all = compose.onNodeWithText("All")
        val watching = compose.onNodeWithText("Watching")
        val bounds = watching.getUnclippedBoundsInRoot()
        watching.performClick()
        compose.runOnIdle { assertEquals(1, watchingLoads) }
        assertEquals(bounds, watching.getUnclippedBoundsInRoot())
        all.performClick()
        compose.runOnIdle {
            assertTrue(cancelled)
            assertEquals(1, allLoads)
        }
        watching.performClick()
        compose.onNodeWithText("Anime 2").assertIsDisplayed()
        assertEquals(bounds, watching.getUnclippedBoundsInRoot())
        all.performClick()
        watching.performClick()
        compose.onNodeWithText("Anime 2").assertIsDisplayed()
        compose.onNodeWithContentDescription("Library actions").performClick()
        compose.onNodeWithText("Refresh").performClick()
        compose.onNodeWithText("Anime 3").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, allLoads) }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    fun aChangedMarkInvalidatesPagesFromBeforeTheEdit() {
        val state = mutableStateOf(YummyDroidUiState())
        var loads = 0L
        openLibrary(state = { state.value }) { listOf(watchHistoryAnime(++loads)) }
        compose.onNodeWithText("Anime 1").assertIsDisplayed()
        compose.onNodeWithText("Watching").performClick()
        compose.onNodeWithText("Anime 2").assertIsDisplayed()
        compose.runOnIdle {
            state.value = state.value.copy(cardAnimeMarks = mapOf(3L to UserAnimeMark(isFavorite = true)))
        }
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("Anime 3").assertIsDisplayed()
        compose.onNodeWithText("Anime 1").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    fun libraryTapSlidesBothGridsUnderTheSameTabStrip() {
        openLibrary(ContentLanguage.Russian) { filters ->
            val all = filters.userMarks.size > 1
            (1L..16L).map { id ->
                watchHistoryAnime(id + if (all) 0 else 20).copy(title = if (all) "Тайтл $id" else "Смотрю · $id")
            }
        }
        compose.onNodeWithText("Тайтл 1").assertIsDisplayed()
        val tab = compose.onNodeWithText("Смотрю")
        val initial = tab.getUnclippedBoundsInRoot()
        compose.captureCatalogPage("phone-library-before")
        compose.mainClock.autoAdvance = false
        try {
            tab.performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(184)
            compose.captureCatalogPage("phone-library-slide", settle = false)
            assertEquals(initial, tab.getUnclippedBoundsInRoot())
            compose.mainClock.advanceTimeBy(500)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        tab.assertIsSelected()
        compose.onNodeWithText("Смотрю · 1").assertIsDisplayed()
        compose.captureCatalogPage("phone-library-after")
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    @ConscryptMode(ConscryptMode.Mode.OFF)
    fun narrowCollectionsKeepBothScopesAndActionsInOneRow() {
        val viewer = UserProfile(1, "Мира", "")
        val auth = GuiAuditSession.create(compose.activity).apply { saveSession("fixture", viewer) }
        val repository = YummyAnimeRepository(authStorage = auth, api = profileNavigationApi { request ->
            check(request.url.encodedPath == "/collection")
            assertEquals(null, request.header("Authorization"))
            """[{"id":7,"title":"Вечернее кино","owner":{"nickname":"Мира"}}]"""
        })
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.Russian,
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalCommunity provides remember { CommunityContext(repository, viewer) { _, _ -> } },
            ) {
                CatalogTestSurface {
                    CommunityCollections(repository, null, onOpenAnime = {}, onDismiss = {})
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Вечернее кино").fetchSemanticsNodes().isNotEmpty() }
        compose.assertCatalogPage("Коллекции")
        val search = compose.onNodeWithContentDescription("Поиск в загруженных коллекциях")
        val bounds = listOf(
            compose.onNodeWithText("Все").assertIsSelected(),
            compose.onNodeWithContentDescription("Мои коллекции"),
            search,
            compose.onNodeWithContentDescription("Создать коллекцию"),
        ).map { it.assertIsDisplayed().getUnclippedBoundsInRoot() }
        assertTrue(bounds.maxOf { it.top } < bounds.minOf { it.bottom })
        assertTrue(bounds.zipWithNext().all { (left, right) -> left.right <= right.left })
        compose.captureCatalogPage("phone-collections-toolbar")
        search.performClick()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Сбросить поиск по коллекциям").performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    private fun enableRemoteInput() {
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
    }

    private fun openLibrary(
        language: ContentLanguage = ContentLanguage.English,
        state: () -> YummyDroidUiState = { YummyDroidUiState() },
        modifier: Modifier = Modifier,
        load: suspend (BrowseFilters) -> List<Anime> = { emptyList() },
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides language,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                CatalogTestSurface(modifier) {
                    LibraryDialog(
                        state = state(),
                        loadPage = { filters, _, _ ->
                            val rows = load(filters)
                            RepositoryContent(rows, page = AnimePageCursor(rows.size, false))
                        },
                        onOpenAnime = { error("Gesture opened a title") },
                        onDismiss = {},
                    )
                }
            }
        }
        compose.onNode(isDialog()).assertDoesNotExist()
    }
}
