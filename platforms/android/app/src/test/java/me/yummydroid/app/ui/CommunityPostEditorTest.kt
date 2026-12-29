package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.PostDraft
import me.yummydroid.app.data.ReadingAnime
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w320dp-h568dp-port-mdpi")
class CommunityPostEditorTest {
    @get:Rule val compose = createComposeRule()

    private val loads = AtomicInteger()
    private val saved = mutableListOf<PostDraft>()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowPhoneRetainsLongDraftAndLinksThroughCategoryRetryAndCancelledDiscard() {
        val previous = RuntimeEnvironment.getFontScale()
        try {
            RuntimeEnvironment.setFontScale(1.4f)
            val anime = ReadingAnime(18, "The festival of winter animation and its many premieres ".repeat(3).trim())
            val title = "The complete festival programme for this year and next year"
            val text = "Opening day\n".repeat(12) + "https://example.test/" + "feature".repeat(30)
            show(PostDraft(anime = listOf(anime)), creating = true, failFirst = true)
            await("Retry")
            field("Title").performTextReplacement(title)
            field("Post text").performTextReplacement(text)
            node("Submit post").assertIsDisplayed().assertHasNoClickAction()
            node("Retry").performScrollTo().assertIsDisplayed().performClick()
            await("Anime news")
            assertEquals(2, loads.get())
            node("Keep current category").assertDoesNotExist()
            node("Anime news").performScrollTo().assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
            node(anime.title).performScrollTo().assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            node(anime.title).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals(1.4f, layout.layoutInput.density.fontScale, 0.01f)
            assertEquals(2, layout.lineCount)
            assertTrue(layout.isLineEllipsized(1))
            compose.onNodeWithContentDescription("Remove “${anime.title}” from this post")
                .assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            node("Add anime").performScrollTo().assertIsDisplayed()
            node("Cancel").performClick()
            confirm("Discard your unsaved changes?", "Continue")
            field(title).assertExists()
            field(text).assertExists()
            node("Anime news").assertIsSelected()
            node("Submit post").assertIsDisplayed().assertHasClickAction().performClick()
            confirm("Submit this post for publication?", "Send")
            compose.runOnIdle { assertEquals(PostDraft(title, text, 1, listOf(anime)), saved.single()) }
        } finally {
            RuntimeEnvironment.setFontScale(previous)
        }
    }

    @Test
    fun authorCanRestoreAnUnavailableCategoryAndEditOnlyTheTitleOfAFormattedPost() {
        val post = PostDraft("Before", "Original body", 99, listOf(ReadingAnime(11, "Film")))
        show(post, formatted = true)
        await("Anime news")
        val keep = node("Keep current category")
        keep.performScrollTo().assertIsSelected()
        node("Save").assertHasNoClickAction()
        node("Anime news").performScrollTo().performClick().assertIsSelected()
        keep.assertIsNotSelected().performScrollTo().performClick().assertIsSelected()
        node("Save").assertHasNoClickAction()
        field("Before").performScrollTo().performTextReplacement("After")
        node("Editing the text replaces the original formatting with plain text.").assertDoesNotExist()
        node("Save").performClick()
        confirm("Save your changes to this post?", "Save")
        compose.runOnIdle { assertEquals(post.copy(title = "After"), saved.single()) }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun remoteMovesBetweenCategoriesWithoutChangingAnUncategorizedPostUntilEnter() {
        val post = PostDraft("Title of the post", "Body")
        show(post, television = true)
        await("Anime news")
        // The editor's dialog has its own window and input mode.
        compose.runOnIdle {
            val decor = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        val keep = node("Keep current category")
        val news = node("Anime news")
        keep.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        keep.assertIsFocused().assertIsSelected().performKeyInput { pressKey(Key.DirectionRight) }
        news.assertIsFocused().assertIsNotSelected()
        keep.assertIsSelected()
        node("Save").assertHasNoClickAction()
        news.performKeyInput { pressKey(Key.Enter) }
        news.assertIsSelected()
        keep.assertIsNotSelected()
        node("Save").performClick()
        confirm("Save your changes to this post?", "Save")
        compose.runOnIdle { assertEquals(post.copy(categoryId = 1), saved.single()) }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun phoneDraftKeepsThePrimaryActionAndLinkedTitleAccessible() = checkRussianDraft(television = false)

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun televisionDraftKeepsThePrimaryActionAndLinkedTitleAccessible() = checkRussianDraft(television = true)

    private fun checkRussianDraft(television: Boolean) {
        val title = "Тихий город"
        val draft = PostDraft(
            "Свет на набережной",
            "Режиссёр рассказал о встрече с героями студии. В пятницу пройдёт показ фильма и беседа с актёрами.",
            3, listOf(ReadingAnime(3, title)),
        )
        show(draft.copy(categoryId = null), creating = true, television = television, language = ContentLanguage.Russian)
        await("Статьи")
        node("Статьи").performScrollTo().performClick().assertIsSelected()
        node("Отправить пост").assertIsDisplayed().assertHasClickAction()
        node(title).performScrollTo().assertIsDisplayed()
        val add = node("Добавить аниме").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val addBounds = add.fetchSemanticsNode().boundsInWindow
        val submitBounds = node("Отправить пост").fetchSemanticsNode().boundsInWindow
        assertTrue(addBounds.bottom <= submitBounds.top && addBounds.height >= 48f)
        val linked = node(title).fetchSemanticsNode().boundsInWindow
        assertTrue(linked.bottom <= addBounds.top || addBounds.bottom <= linked.top || linked.right <= addBounds.left)
        compose.mainClock.advanceTimeBy(600)
        val image = compose.runOnIdle {
            val view = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            val directory = File("build/reports/gui-audit").apply { mkdirs() }
            val name = if (television) "tv-post-editor" else "phone-post-editor"
            File(directory, "$name.png").outputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
        node("Отправить пост").assertIsDisplayed().performClick()
        confirm("Отправить пост на публикацию?", "Отправить")
        compose.runOnIdle { assertEquals(draft, saved.single()) }
    }

    private fun show(
        initial: PostDraft,
        creating: Boolean = false,
        formatted: Boolean = false,
        failFirst: Boolean = false,
        television: Boolean = false,
        language: ContentLanguage = ContentLanguage.English,
    ) {
        val repository = YummyAnimeRepository(api = profileNavigationApi { request ->
            check(request.method == "GET" && request.url.encodedPath == "/posts/categories")
            if (loads.incrementAndGet() == 1 && failFirst) "[]"
            else if (language == ContentLanguage.Russian) {
                """[{"id":1,"title":"Новости аниме","uri":"anime_news"},{"id":3,"title":"Статьи","uri":"articles"}]"""
            } else """[{"id":1,"title":"Anime news","uri":"anime_news"},{"id":3,"title":"Articles","uri":"articles"}]"""
        })
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalInterfaceMode provides if (television) InterfaceMode.Television else InterfaceMode.Phone,
                LocalUiLanguage provides language,
            ) {
                YummyDroidTheme {
                    AppAppearanceTheme(AppAppearance.Classic) {
                        PostEditorForm(repository, initial, creating, formatted, onDismiss = { error("Unexpected dismissal") }) {
                            saved += it
                        }
                    }
                }
            }
        }
    }

    private fun node(text: String) = compose.onNodeWithText(text)
    private fun field(text: String) = compose.onNode(hasSetTextAction() and hasText(text))

    private fun await(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun confirm(prompt: String, action: String) {
        val dialog = hasAnyAncestor(hasAnyDescendant(hasText(prompt)))
        compose.onNode(hasText(action) and dialog).assertIsDisplayed().performClick()
    }
}
