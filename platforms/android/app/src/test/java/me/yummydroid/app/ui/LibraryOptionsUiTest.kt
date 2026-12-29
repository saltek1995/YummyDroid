package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LibraryPreferenceStorage
import me.yummydroid.app.LibraryPreferences
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.watchHistoryAnime
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class LibraryOptionsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun phoneOptionsShowTheCurrentTabAndMoveItAfterTheNamedNeighborOnlyOnApply() {
        var saved: LibraryPreferences? = null
        openOptions(language = ContentLanguage.Russian, onApply = { saved = it })
        compose.onNodeWithText("Позиция вкладки «Любимые»").assertIsDisplayed()
        compose.onNodeWithText("С первых мест").assertIsDisplayed()
        compose.onNodeWithText("Применить").assertIsDisplayed()
        capture("phone-library-options")
        compose.onNodeWithText("4 из 7").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithText("4. После «В планах»").assertIsSelected().assertIsDisplayed()
        capture("phone-library-positions")
        compose.onNodeWithText("5. После «Просмотрено»").performClick()
        compose.onNodeWithText("5 из 7").assertIsDisplayed()
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithText("Применить").performClick()
        compose.runOnIdle { assertEquals(LibraryPreferences().move(LibrarySection.Favorites, 4), saved) }
    }

    @Test
    fun resetRestoresAllDefaultsAndBackDiscardsTheDraft() {
        var dismissed = false
        val settings = LibraryPreferences(sort = AnimeSort.Year, reverse = true, reopenLastSection = true)
            .move(LibrarySection.Favorites, 0)
        openOptions(settings = settings, onApply = { error("Unexpected apply") }, onDismiss = { dismissed = true })
        compose.onNodeWithText("Oldest first").assertIsDisplayed()
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Rank").assertIsDisplayed()
        compose.onNodeWithText("Highest rank first").assertIsDisplayed()
        compose.onNodeWithText("4 of 7").assertIsDisplayed()
        compose.onNodeWithText("Reopen the last tab").assertIsOff()
        compose.onNodeWithText("Sort order").performClick()
        compose.runOnIdle { pressDialogBack() }
        compose.runOnIdle { assertEquals(false, dismissed) }
        compose.runOnIdle { pressDialogBack() }
        compose.runOnIdle { assertTrue(dismissed) }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun remoteCanMoveThroughAllSettingsWithoutChangingTheDraft() {
        openOptions(onApply = { error("Unexpected apply") })
        compose.runOnIdle {
            val decor = checkNotNull(frontDialog().window).decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        compose.onNodeWithText("Sorting").performSemanticsAction(SemanticsActions.RequestFocus)
        for (row in listOf("Sorting", "Sort order", "4 of 7")) {
            compose.onNodeWithText(row).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        }
        compose.onNodeWithText("Reopen the last tab").assertIsFocused().assertIsOff()
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-port-mdpi", fontScale = 1.6f)
    fun largeUkrainianTextKeepsLongTabNamesAndApplyReachable() {
        var saved: LibraryPreferences? = null
        openOptions(
            section = LibrarySection.Watched,
            language = ContentLanguage.Ukrainian,
            onApply = { saved = it },
        )
        compose.onNodeWithText("Позиція вкладки «Переглянуто»").performScrollTo().assertIsDisplayed().performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithText("1. На початок").assertIsDisplayed().performClick()
        compose.onNodeWithText("Застосувати").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(LibrarySection.Watched, saved?.order?.first()) }
    }

    @Test
    fun phoneTabPickerAndSavedViewportSurviveClosingTheWholeLibrary() {
        val viewer = UserProfile(1156, "Name", "")
        val state = YummyDroidUiState(auth = AuthUiState(profile = viewer))
        val visible = mutableStateOf(true)
        val storage = LibraryPreferenceStorage(RuntimeEnvironment.getApplication())
        val grid = storage.load(viewer.id).gridKey(LibrarySection.Favorites)
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                YummyDroidTheme {
                    if (visible.value) LibraryDialog(
                        state = state,
                        loadPage = { filters, _, _ ->
                            val titles = if (filters.userMarks == setOf("4")) (1L..80L).map(::watchHistoryAnime)
                                else emptyList()
                            RepositoryContent(titles, page = AnimePageCursor(titles.size, false))
                        },
                        onOpenAnime = {},
                        onDismiss = { visible.value = false },
                    )
                }
            }
        }
        openLibraryAction("All library tabs")
        compose.onNode(hasText("Favorites") and radio).performScrollTo().performClick()
        compose.onNodeWithText("Favorites").assertIsSelected().assertIsDisplayed()
        openLibraryAction("Library settings")
        compose.onNodeWithText("Reopen the last tab").performScrollTo().performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(40)
        compose.onNodeWithText("Anime 41").assertIsDisplayed()
        compose.waitUntil(5_000) { storage.position(viewer.id, grid).first > 0 }
        compose.assertCatalogPage("Library")
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Favorites").assertDoesNotExist()
        compose.runOnIdle { visible.value = true }
        compose.onNodeWithText("Favorites").assertIsSelected().assertIsDisplayed()
        compose.onNodeWithText("Anime 41").assertIsDisplayed()
    }

    @Test
    fun movingFavoritesDoesNotReloadOrChangeTheActiveListAndSortingStaysWithTheViewer() {
        val viewer = mutableStateOf(73L)
        val loads = mutableListOf<BrowseFilters>()
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.English,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                YummyDroidTheme {
                    LibraryDialog(
                        state = YummyDroidUiState(auth = AuthUiState(profile = UserProfile(viewer.value, "Name", ""))),
                        loadPage = { filters, _, _ ->
                            loads += filters
                            RepositoryContent(listOf(watchHistoryAnime(1)))
                        },
                        onOpenAnime = {},
                        onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Favorites").performScrollTo().performClick()
        compose.onNodeWithText("Anime 1").assertIsDisplayed()
        openLibraryAction("Library settings")
        compose.onNodeWithText("4 of 7").performClick()
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(radio)).performScrollToIndex(0)
        compose.onNodeWithText("1. First tab").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.onNodeWithText("Favorites").assertIsSelected().assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, loads.size) }
        openLibraryAction("Library settings")
        compose.onNodeWithText("Sorting").performClick()
        compose.onNodeWithText("Year").performClick()
        compose.onNodeWithText("Newest first").performClick()
        compose.onNodeWithText("Oldest first").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle {
            assertEquals(AnimeSort.Year, loads.last().sort)
            assertEquals(true, loads.last().sortForward)
            assertEquals(setOf("4"), loads.last().userMarks)
            viewer.value = 74L
        }
        compose.onNodeWithText("All").assertIsSelected()
        compose.runOnIdle {
            assertEquals(AnimeSort.Top, loads.last().sort)
            viewer.value = 73L
        }
        compose.onNodeWithText("Favorites").assertIsSelected()
        compose.runOnIdle { assertEquals(AnimeSort.Year, loads.last().sort) }
    }

    private fun openLibraryAction(title: String) {
        compose.onNodeWithContentDescription("Library actions").performClick()
        compose.onNodeWithText(title).performClick()
    }

    private fun openOptions(
        settings: LibraryPreferences = LibraryPreferences(),
        section: LibrarySection = LibrarySection.Favorites,
        language: ContentLanguage = ContentLanguage.English,
        onApply: (LibraryPreferences) -> Unit,
        onDismiss: () -> Unit = {},
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides language,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                YummyDroidTheme {
                    AppAppearanceTheme(AppAppearance.Classic) {
                        LibraryOptionsDialog(settings, section, onApply, onDismiss)
                    }
                }
            }
        }
    }

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(600)
        val image = compose.runOnIdle {
            val view = checkNotNull(frontDialog().window).decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        val directory = File("build/reports/gui-audit").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
