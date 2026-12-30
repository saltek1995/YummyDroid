package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PublicTitleLists
import me.yummydroid.app.data.UserWatchStat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "ru-rRU-w360dp-h800dp-port-mdpi")
class PeopleSectionsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun chatRecipientSearchUsesTheFullRowAndDismissesOnce() {
        val search = PeopleRoute.Search()
        var dismissals = 0
        show {
            PeopleSearchDialog(
                search, "Новый диалог", { _, _ -> error("Empty query") },
                onDismiss = { dismissals++ }, onSelect = { error("Unexpected recipient") },
            )
        }
        compose.onNodeWithContentDescription("Назад").assertDoesNotExist()
        val panel = compose.onNode(hasDialogTitle("Новый диалог")).fetchSemanticsNode().boundsInRoot
        val field = compose.onNode(hasSetTextAction()).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(panel.center.x, field.center.x, 1f)
        compose.runOnIdle { pressDialogBack() }
        compose.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    @Config(qualifiers = "ru-rRU-w320dp-h568dp-port-mdpi", fontScale = 1.4f)
    fun statsShareFourEqualTargetsAndWrapLongLabelsBelowTheHeader() {
        var closed = false
        show {
            PeopleStats(7, { _, group -> listOf(UserWatchStat(group.name, 3600)) }) { closed = true }
        }
        compose.onNodeWithContentDescription("Назад").assertDoesNotExist()
        val labels = listOf("Жанры", "Оценки", "Форматы", "Время по спискам")
        val bounds = labels.map { compose.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        val (genres, ratings, formats, lists) = bounds
        val heading = compose.onNodeWithText("Статистика просмотров").fetchSemanticsNode().boundsInRoot
        assertEquals(genres.left, heading.left, 1f)
        assertTrue(heading.bottom <= genres.top)
        assertTrue(genres.right < ratings.left && genres.bottom < formats.top)
        assertEquals(genres.top, ratings.top)
        assertEquals(formats.top, lists.top)
        assertEquals(genres.left, formats.left)
        assertEquals(ratings.right, lists.right)
        bounds.forEach {
            assertEquals(genres.width, it.width, 1f)
            assertEquals(genres.height, it.height, 1f)
            assertTrue(it.height >= 48f)
        }
        val layouts = mutableListOf<TextLayoutResult>()
        val listTimes = compose.onNodeWithText(labels.last())
        listTimes.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val text = layouts.single()
        assertTrue(text.lineCount > 1)
        assertFalse(text.isLineEllipsized(text.lineCount - 1))
        assertEquals(labels.last().length, text.getLineEnd(text.lineCount - 1))
        compose.captureDialog("profile-stats-320-large-font")
        listTimes.performClick().assertIsSelected()
        compose.onNodeWithText("ListTimes").assertIsDisplayed()
        compose.runOnIdle { pressDialogBack() }
        compose.runOnIdle { assertTrue(closed) }
    }

    @Test
    fun guestReturnsToFavoritesAndFallsBackIfThatListBecomesEmpty() {
        var favorite = true
        val source = PublicTitleLists(profileNavigationApi { request ->
            check(request.url.encodedPath == "/users/7/lists")
            """[{"anime_id":13,"user":{"list":{"list":{"id":1},"is_fav":$favorite}}}]"""
        }, null)
        var titles by mutableStateOf<PeopleRoute.Titles?>(null)
        val library = PeopleLibrary(
            source, onAnime = { error("Unexpected title") }, openLibrary = { error("Guest library") },
            openList = { _, selected -> titles = selected },
        )
        val page = PeopleRoute.Lists(7)
        val navigation = PeopleNavigation(null, 7).apply { open(page) }
        var active by mutableStateOf(false)
        show {
            if (titles == null && navigation.page === page) {
                CompositionLocalProvider(LocalUiControlEffectsEnabled provides active) {
                    library.Lists(page, null, navigation) { navigation.back { error("Profile dismissed") } }
                }
            }
        }
        fun loaded() {
            compose.runOnIdle {
                val decor = checkNotNull(frontDialog().window).decorView
                Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
                decor.requestFocusFromTouch()
                active = true
            }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Всего аниме · 1").fetchSemanticsNodes().isNotEmpty()
            }
        }
        loaded()
        compose.onNodeWithContentDescription("Назад").assertDoesNotExist()
        val heading = compose.onNodeWithText("Списки аниме").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(compose.onNodeWithText("В планах").fetchSemanticsNode().boundsInRoot.left, heading.left, 1f)
        compose.captureDialog("profile-lists-360")
        compose.onNodeWithText("Смотрю").assertIsNotEnabled()
        compose.onNodeWithText("В планах").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Любимые").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals(listOf(13L), titles?.ids)
            assertEquals(page.entries.lastIndex, page.selectedIndex)
            active = false
            titles = null
        }
        loaded()
        compose.onNodeWithText("Любимые").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            favorite = false
            active = false
            titles = null
        }
        loaded()
        compose.onNodeWithText("Любимые").assertIsNotEnabled()
        compose.onNodeWithText("В планах").assertIsFocused()
        compose.runOnIdle { pressDialogBack() }
        compose.runOnIdle { assertTrue(navigation.page is PeopleRoute.Profile) }
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.Russian,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                CatalogTestSurface { content() }
            }
        }
    }
}
