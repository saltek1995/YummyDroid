package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.watchHistoryAnime
import me.yummydroid.app.watchHistoryProgress
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi")
class AnimeCardLayoutTest {
    @get:Rule val compose = createComposeRule()

    private val anime = watchHistoryAnime(1).copy(
        title = "Очень длинное название сериала, которое раскрывается при фокусе",
        type = "TV", status = "ongoing", rating = 9.2, userRating = 8, views = 12_500_000,
    )

    @Test
    fun preparingPosterKeepsTheSameFocusTargetAndHitAreaWhenLoaded() {
        val preparing = mutableStateOf(true)
        var clicks = 0
        lateinit var mode: InputModeManager
        compose.setContent {
            mode = LocalInputModeManager.current
            AppAppearanceTheme(AppAppearance.Classic) {
                CompositionLocalProvider(LocalAppNavigationController provides AppNavigationController()) {
                    AnimeCard(
                        anime, { clicks++ }, Modifier.width(132.dp).height(224.dp).testTag("cell"),
                        preparing = preparing.value,
                    )
                }
            }
        }
        val cell = compose.onNodeWithTag("cell").assertHasClickAction()
        val before = cell.fetchSemanticsNode()
        compose.onNodeWithContentDescription(anime.title).assertIsDisplayed()
        compose.runOnIdle { mode.requestInputMode(InputMode.Keyboard) }
        cell.performSemanticsAction(SemanticsActions.RequestFocus)
        cell.assertIsFocused()
        compose.runOnIdle { preparing.value = false }
        val after = cell.assertIsFocused().assertHasClickAction().fetchSemanticsNode()
        assertEquals(before.id, after.id)
        assertEquals(before.boundsInRoot, after.boundsInRoot)
        compose.onNodeWithText(anime.title).assertIsDisplayed()
        cell.performClick()
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun explicitMetadataTakesPrecedenceWhenTheSameCardIsReused() {
        val label = mutableStateOf<String?>("Серия 12")
        compose.setContent {
            AppAppearanceTheme(AppAppearance.Classic) {
                CompositionLocalProvider(LocalAppNavigationController provides AppNavigationController()) {
                    Box(Modifier.width(168.dp)) {
                        AnimeCard(anime, {}, metaText = label.value)
                    }
                }
            }
        }
        compose.onNodeWithText("Серия 12").assertIsDisplayed()
        compose.runOnIdle { label.value = null }
        compose.onNodeWithText("Серия 12").assertDoesNotExist()
        compose.onNodeWithText(anime.meta).assertIsDisplayed()
    }

    @Test
    fun compactFilmCaptionFollowsTheInterfaceLanguageWhenTheCatalogTypeIsTranslated() {
        val language = mutableStateOf(ContentLanguage.English)
        val film = anime.copy(year = 2025, type = "Повнометражний фільм", status = "released", posterUrl = "")
        compose.setContent {
            AppAppearanceTheme(AppAppearance.Classic) {
                CompositionLocalProvider(LocalUiLanguage provides language.value) {
                    Box(Modifier.width(168.dp)) {
                        AdaptiveAnimeCard(film, null, null, focused = false, expanded = false)
                    }
                }
            }
        }
        compose.onNodeWithText("2025 • Film").assertIsDisplayed()
        compose.onNodeWithContentDescription("Overall rating: 9.2. Your rating: 8").assertIsDisplayed()
        compose.runOnIdle { language.value = ContentLanguage.Ukrainian }
        compose.onNodeWithContentDescription("Загальна оцінка: 9.2. Ваша оцінка: 8").assertIsDisplayed()
        compose.runOnIdle { language.value = ContentLanguage.Russian }
        compose.onNodeWithContentDescription("Общая оценка: 9.2. Ваша оценка: 8").assertIsDisplayed()
        compose.onNodeWithText("2025 • Фильм").assertIsDisplayed()
        compose.onNodeWithText("2025 • Film").assertDoesNotExist()
    }

    @Test
    fun viewsAloneDoNotAnnounceAMissingPersonalRating() {
        val noScore = anime.copy(rating = null, userRating = null, posterUrl = "")
        compose.setContent {
            AppAppearanceTheme(AppAppearance.Classic) {
                Box(Modifier.width(168.dp)) {
                    AdaptiveAnimeCard(noScore, null, null, focused = false, expanded = false)
                }
            }
        }
        compose.onNodeWithContentDescription("Просмотры").assertIsDisplayed()
        compose.onNodeWithContentDescription("Вы ещё не оценили").assertDoesNotExist()
    }

    @Test
    fun compactPosterExpandsTheTitleInsideTheCardAndKeepsBothMarksClearOfStatistics() {
        val expanded = mutableStateOf(false)
        lateinit var watching: String
        lateinit var favorites: String
        compose.setContent {
            AppAppearanceTheme(AppAppearance.Classic) {
                watching = UserAnimeListMark.Watching.localizedTitle()
                favorites = uiText(UiStringKey.Favorites)
                CompositionLocalProvider(
                    LocalAnimeCardMarks provides mapOf(1L to UserAnimeMark(UserAnimeListMark.Watching, true)),
                ) {
                    Box(Modifier.width(112.dp).testTag("card")) {
                        AdaptiveAnimeCard(anime, null, null, focused = false, expanded = expanded.value)
                    }
                }
            }
        }
        fun title() = compose.onNodeWithText(anime.title).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        fun badge(label: String) = compose.onNodeWithContentDescription(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val card = compose.onNodeWithTag("card").fetchSemanticsNode().boundsInRoot
        val stats = badge("Общая оценка: 9.2. Ваша оценка: 8")
        val mark = badge(watching)
        val favorite = badge(favorites)
        assertTrue(stats.right < mark.left && mark.bottom <= favorite.top)
        val collapsedHeight = title().height
        compose.runOnIdle { expanded.value = true }
        assertEquals(card, compose.onNodeWithTag("card").fetchSemanticsNode().boundsInRoot)
        val expandedTitle = title()
        val metadata = compose.onNodeWithText(anime.meta).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(expandedTitle.height > collapsedHeight,
            "The title did not expand beyond $collapsedHeight. Title $expandedTitle, metadata $metadata")
        assertTrue(expandedTitle.top >= maxOf(stats.bottom, favorite.bottom))
        assertTrue(expandedTitle.bottom <= metadata.top && metadata.bottom < card.bottom)
    }

    @Test
    fun largeTextHistoryKeepsItsProgressBelowTheResumePositionAtBothWidths() {
        val wide = mutableStateOf(false)
        val progress = watchHistoryProgress(1, 2, "3", 60_000, 120_000, 1)
        compose.setContent {
            AppAppearanceTheme(AppAppearance.Light) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f),
                    LocalHistoryProgress provides mapOf(1L to progress),
                ) {
                    Box(Modifier.width(if (wide.value) 276.dp else 224.dp).testTag("card")) {
                        AdaptiveAnimeCard(anime, null, null, focused = false, expanded = false)
                    }
                }
            }
        }
        for (larger in listOf(false, true)) {
            compose.runOnIdle { wide.value = larger }
            val card = compose.onNodeWithTag("card").fetchSemanticsNode().boundsInRoot
            val title = compose.onNodeWithText(anime.title).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val position = compose.onNodeWithText("Серия 3 · 01:00").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val track = compose.onNodeWithContentDescription("Просмотрено 50%").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(title.top >= card.top && title.bottom <= position.top)
            assertTrue(position.bottom <= track.top)
            assertEquals(7f, card.bottom - track.bottom)
            assertEquals(10f, track.left - card.left)
            assertEquals(10f, card.right - track.right)
        }
    }
}
