package me.yummydroid.app.ui

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.CatalogNotice
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.SubscriptionInboxState
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w800dp-h960dp-mdpi")
class SubscriptionInteractionEdgesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val dub = VideoSubscription(7, "Зелёный город", "", "Orion", "Alpha", subscriptionId = 71)
    private val subtitles = dub.copy(dubbing = "Субтитры Beta", subscriptionId = 72)
    private var inbox by mutableStateOf(SubscriptionInboxState())
    private lateinit var browser: SubscriptionBrowser
    private val opened = mutableListOf<Long>()
    private val removals = mutableListOf<VideoSubscription>()
    private var refreshes = 0

    @Test
    fun initialFailureAnnouncesRetryAndSuccessfulEmptyInboxCanRefresh() {
        inbox = SubscriptionInboxState(LoadState.Loading)
        showInbox()
        val loading = compose.onNode(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate,
        ))
        loading.assertIsDisplayed()
        compose.onNodeWithText("Повторить").assertDoesNotExist()
        compose.runOnIdle { inbox = SubscriptionInboxState(LoadState.Error("Сеть недоступна")) }
        loading.assertDoesNotExist()
        compose.onNodeWithText("Сеть недоступна").assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onNodeWithText("Повторить").performClick()
        compose.runOnIdle {
            assertEquals(1, refreshes)
            inbox = SubscriptionInboxState()
        }
        compose.onNodeWithText("Подписок нет").assertIsDisplayed()
        compose.onNodeWithText("Сеть недоступна").assertDoesNotExist()
        compose.onNodeWithContentDescription("Поиск по подпискам").assertDoesNotExist()
        compose.onNodeWithContentDescription("Обновить").performClick()
        compose.runOnIdle { assertEquals(2, refreshes) }
    }

    @Test
    fun groupedTrackRequiresConfirmationAndSurvivingPosterRecoversFocusAfterAcknowledgement() {
        inbox = SubscriptionInboxState(LoadState.Ready(listOf(subtitles, dub)))
        showInbox()
        val poster = compose.onNodeWithText(dub.title)
        val first = compose.onNodeWithContentDescription("Отписаться · Alpha • Orion")
        val second = compose.onNodeWithContentDescription("Отписаться · Субтитры Beta • Orion")
        poster.performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionDown) }
        first.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        poster.assertIsFocused()
        second.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithText("«Зелёный город» (Субтитры Beta • Orion)", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Отмена").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertTrue(removals.isEmpty()) }
        second.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        // A pointer press in the dialog deliberately turns off remote focus restoration.
        compose.onNode(hasText("Отписаться") and hasAnyAncestor(isDialog()))
            .performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals(listOf(subtitles), removals)
            inbox = inbox.copy(removing = true)
        }
        first.assertIsNotEnabled()
        second.assertIsNotEnabled()
        poster.assertIsDisplayed()
        compose.runOnIdle { inbox = inbox.removed(subtitles) }
        second.assertDoesNotExist()
        poster.assertIsFocused()
        compose.onNodeWithText("Отписаться").assertIsDisplayed()
        compose.runOnIdle { inbox = SubscriptionInboxState(LoadState.Error("Обновление не удалось"), inbox.rows) }
        compose.onNodeWithText("Обновление не удалось").assertIsDisplayed()
        poster.assertIsDisplayed()
        compose.onNodeWithText("Субтитры").performClick()
        compose.onNodeWithText("Подходящих подписок нет").assertIsDisplayed()
        poster.assertDoesNotExist()
    }

    @Test
    fun posterEdgeTransfersRemoteFocusToTheNewGridAndBack() {
        inbox = SubscriptionInboxState(LoadState.Ready(listOf(dub)))
        showInbox()
        val poster = compose.onNodeWithText(dub.title)
        poster.performSemanticsAction(SemanticsActions.RequestFocus)
            .performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Озвучка").assertIsSelected()
        poster.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("Все").assertIsSelected()
        poster.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("Все").assertIsSelected()
        poster.assertIsFocused()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
    }

    @Test
    fun restoringOpenSearchPreservesTheTrackQueryAndLastOpenedTitleUntilSearchCloses() {
        val other = dub.copy(animeId = 9, title = "Река", subscriptionId = 90)
        inbox = SubscriptionInboxState(LoadState.Ready(listOf(other, dub, subtitles)))
        val restoration = showInbox()
        compose.onNodeWithText("Озвучка").performClick()
        compose.onNodeWithContentDescription("Поиск по подпискам").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Озвучка").assertIsSelected()
        compose.onNode(hasSetTextAction()).performTextReplacement("зелЕНый orion")
        compose.onNodeWithText(other.title).assertDoesNotExist()
        compose.onNodeWithText(dub.title).performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(hasSetTextAction() and hasText("зелЕНый orion")).assertIsDisplayed()
        compose.onNodeWithText(dub.title).assertIsFocused()
        compose.runOnIdle {
            assertEquals(listOf(dub.animeId), opened)
            assertEquals(dub.animeId, browser.lastOpenedAnime)
        }
        compose.onNodeWithContentDescription("Закрыть поиск").performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText(other.title).assertIsDisplayed()
        compose.runOnIdle { assertEquals(null, browser.lastOpenedAnime) }
    }

    private fun showInbox(): StateRestorationTester {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            TestTheme {
                browser = rememberSaveable(saver = SubscriptionBrowser.Saver) { SubscriptionBrowser() }
                SubscriptionsScreen(
                    browser, 800.dp, inbox, onOpenAnime = { opened += it },
                    onUnsubscribe = { removals += it }, onRefresh = { refreshes++ },
                )
            }
        }
        focusWindow()
        return restoration
    }

    private fun focusWindow() {
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            Shadow.extract<ShadowViewRootImpl>(view.parent).callWindowFocusChanged(true)
            view.requestFocusFromTouch()
        }
    }

    @Composable
    private fun TestTheme(content: @Composable () -> Unit) {
        CompositionLocalProvider(
            LocalAppNavigationController provides remember { AppNavigationController() },
            LocalClientInput provides remember { ClientInput().apply { navigationKeyUsed() } },
            LocalUiLanguage provides ContentLanguage.Russian,
        ) { YummyDroidTheme { content() } }
    }

    @Test
    fun phoneGenreSearchMatchesTrimmedTitlesAndCodesThenClearsAnEmptyResult() {
        val picked = mutableListOf<FilterOption>()
        showGenres(InterfaceMode.Phone, onToggle = { picked += it })
        val field = compose.onNode(hasSetTextAction())
        field.performTextReplacement("  ДраМА ")
        compose.onNodeWithText("Драма").assertIsDisplayed()
        compose.onNodeWithText("Комедия").assertDoesNotExist()
        field.performTextReplacement("  FUN  ")
        compose.onNodeWithText("Драма").assertDoesNotExist()
        compose.onNodeWithText("Комедия").performClick()
        compose.runOnIdle { assertEquals(listOf(FilterOption("Комедия", "fun")), picked) }
        field.performTextReplacement("несуществующий")
        compose.onNodeWithText("Ничего не найдено").assertIsDisplayed()
        compose.onNodeWithContentDescription("Очистить").performClick()
        field.assertIsFocused()
        compose.onNodeWithText("Драма").assertIsDisplayed()
        compose.onNodeWithText("Комедия").assertIsDisplayed()
    }

    @Test
    fun televisionSearchWaitsForActivationAndReturnsFocusAfterClearing() {
        showGenres(InterfaceMode.Television)
        val field = compose.onNode(hasSetTextAction())
        field.assertDoesNotExist()
        compose.onNodeWithText("Искать жанр").performClick()
        field.assertIsFocused().performTextReplacement("нет такого жанра")
        compose.onNodeWithText("Комедия").assertDoesNotExist()
        compose.onNodeWithText("Очистить").performClick()
        field.assertIsFocused()
        compose.onNodeWithText("Очистить").assertDoesNotExist()
        compose.onNodeWithText("Комедия").assertIsDisplayed()
    }

    @Test
    fun keyboardWindowScrollsLongOptionsAndNarrowsToOneAccessibleResult() {
        val genres = List(12) { FilterOption("Genre ${it.toString().padStart(2, '0')}", "genre-$it") }
        showGenres(InterfaceMode.Automatic, genres)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(11)
        compose.onNodeWithText("Genre 11").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("genre-3")
        compose.onNode(hasScrollToIndexAction()).assertDoesNotExist()
        compose.onNodeWithText("Genre 03").assertIsDisplayed()
        compose.onNodeWithText("Genre 11").assertDoesNotExist()
    }

    private fun showGenres(
        mode: InterfaceMode,
        options: List<FilterOption> = listOf(FilterOption("Драма", "drama"), FilterOption("Комедия", "fun")),
        onToggle: (FilterOption) -> Unit = {},
    ) {
        compose.setContent {
            val keyboard = Configuration(LocalConfiguration.current).apply { this.keyboard = Configuration.KEYBOARD_QWERTY }
            CompositionLocalProvider(LocalInterfaceMode provides mode, LocalConfiguration provides keyboard) {
                TestTheme {
                    Column {
                        FilterAccordionSection(
                            "genres", "Жанры", options, emptySet(), "genres", {}, onToggle, { false },
                            searchable = true,
                        )
                    }
                }
            }
        }
        focusWindow()
    }

    @Test
    fun catalogRetryKeepsRangeEditsWhenTheReturnedGenreListIsEmpty() {
        val initial = BrowseFilters(episodeTo = 12)
        var error by mutableStateOf<String?>("Жанры недоступны")
        val applied = mutableListOf<BrowseFilters>()
        var retries = 0
        compose.setContent {
            CompositionLocalProvider(LocalInterfaceMode provides InterfaceMode.Phone) {
                TestTheme {
                    CatalogFiltersDialog(
                        filters = initial, remoteCatalog = FilterCatalog.Empty, savedEntries = emptyList(),
                        errorMessage = error, onApply = { applied += it }, onReset = {},
                        onRequestCatalog = { retries++; error = null }, onDismiss = {},
                        loadOnDemand = true, viewer = null,
                    )
                }
            }
        }
        compose.onNodeWithText("до 12").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Серии").performClick()
        compose.onNode(hasSetTextAction() and hasText("До")).performScrollTo().performTextReplacement("24")
        compose.onNodeWithText("Оценка").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("От")).performScrollTo().performTextReplacement("7.5")
        compose.onNodeWithText("Повторить").performScrollTo().performClick()
        compose.onNodeWithText("Повторить").assertDoesNotExist()
        compose.onNodeWithText("Жанры").performScrollTo().performClick()
        compose.onNodeWithText("Ничего не найдено").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Применить").performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            assertEquals(listOf(BrowseFilters(minRating = 7.5, episodeTo = 24)), applied)
        }
    }

    @Test
    fun signedInMarkFiltersStayIndependentAndNeitherAppliesToGuestsOrForcedOffline() {
        fun BrowseFilters.groups(authorized: Boolean) =
            catalogFilterSections(FilterCatalog.Empty, false, emptyList(), isAuthorized = authorized)
                .filterIsInstance<CatalogFilterGroup>().associateBy { it.id }
        val filters = BrowseFilters(episodeTo = 12)
        val guest = filters.groups(false)
        assertFalse("user_marks" in guest)
        assertFalse("excluded_user_marks" in guest)
        val include = filters.groups(true).getValue("user_marks")
        assertEquals(R.string.ui_marks, include.title)
        val watching = include.toggle(include.options.single { it.value == "0" })
        val exclude = watching.groups(true).getValue("excluded_user_marks")
        assertEquals(R.string.ui_exclude_marks, exclude.title)
        val result = exclude.toggle(exclude.options.single { it.value == "2" })
        assertEquals(setOf("0"), result.userMarks)
        assertEquals(setOf("2"), result.excludedUserMarks)
        assertEquals(filters, result.normalizedForFiltersDialog(isAuthorized = false))
        assertEquals(filters.copy(offlineOnly = true), result.normalizedForFiltersDialog(true, forcedOfflineMode = true))
        assertEquals(R.string.ui_offline_only_downloaded_anime_are_shown, CatalogNotice.SavedTitles.messageResource())
    }

    @Test
    fun activePagerSnapsAPartialSelectionAndInactivePagerRestoresTheModelWithoutSelecting() {
        val sections = listOf(BrowseSection.Catalog, BrowseSection.History)
        val selections = mutableListOf<BrowseSection>()
        lateinit var runtime: BrowsePagerRuntime
        lateinit var scope: CoroutineScope
        compose.setContent {
            runtime = rememberBrowsePagerRuntime(0, BrowseSection.Catalog) { sections.size }
            scope = rememberCoroutineScope()
            HorizontalPager(runtime.pagerState, Modifier.requiredSize(320.dp, 180.dp)) {
                BasicText(sections[it].name)
            }
        }
        compose.runOnIdle {
            runtime.wasAligned = true
            scope.launch {
                runtime.pagerState.scrollToPage(1, -0.15f)
                settleBrowsePagerAlignment(true, runtime.alignment(), BrowseSection.Catalog, sections, 0, runtime) {
                    selections += it
                }
            }
        }
        compose.runOnIdle {
            assertEquals(listOf(BrowseSection.History), selections)
            assertTrue(runtime.isSettledAt(1))
            assertFalse(runtime.hasPagerTransition())
            scope.launch {
                settleBrowsePagerAlignment(false, runtime.alignment(), BrowseSection.Catalog, sections, 0, runtime) {
                    selections += it
                }
            }
        }
        compose.runOnIdle {
            assertTrue(runtime.isSettledAt(0))
            assertEquals(listOf(BrowseSection.History), selections)
        }
        compose.onNodeWithText(BrowseSection.Catalog.name).assertIsDisplayed()
    }
}
