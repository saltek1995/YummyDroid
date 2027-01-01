package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderPostsTest : DesktopRenderFixture() {
    private val posts = fixtures.posts
    private val reviews = fixtures.reviews
    private val postHeadline = "Ночной выпуск: Тихий город готовится к премьере"

    @Test fun createPostKeepsDraftAcrossRetryAndPicksAnimeWithoutDuplicates() = runBlocking(Dispatchers.Swing) {
        posts.failNextCategories = true
        val state = startOffline(signedIn = true)
        val title = "Свет на набережной"
        val body = "Режиссёр рассказал о встрече героев спустя годы.\nВ пятницу пройдёт показ фильма & беседа с актёрами."
        withScene(state, 960, 540) {
            openSiteAction("Новости")
            awaitLabel("Пока нет новостей")
            scene.click(scene.action("Написать пост"))
            awaitLabel("Не удалось загрузить категории.")
            typeInFocusedField(title)
            press(Key.Tab)
            typeInFocusedField(body)
            assertTrue(runCatching { scene.action("Отправить пост") }.isFailure)
            scene.click(scene.action("Повторить"))
            awaitLabel("Новости аниме")
            scene.click(scene.action("Статьи"))
            settle()
            scene.click(scene.action("Добавить аниме"))
            awaitLabel("Введите минимум 2 символа")
            typeInFocusedField("Тихий")
            press(Key.Enter)
            awaitLabel("Добавить")
            scene.click(scene.action("Тихий город", "Добавить"))
            awaitLabel("Аниме · 1")
            scene.click(scene.action("Добавить аниме"))
            awaitLabel("Введите минимум 2 символа")
            typeInFocusedField("Тихий")
            press(Key.Enter)
            awaitLabel("В публикации")
            scene.visible("Тихий город", "В публикации")
            assertTrue(runCatching { scene.action("Тихий город", "В публикации") }.isFailure)
            press(Key.Escape)
            scene.action("Убрать «Тихий город» из публикации")
            press(Key.Escape)
            scene.visible("Несохранённые изменения будут потеряны.")
            scene.action("Отменить изменения")
            scene.focused("Продолжить")
            scene.click(scene.action("Продолжить"))
            settle()
            scene.assertNoDialogHeader("Написать пост", "Сортировка", "Сначала новые")
            capture("post-editor")
            scene.click(scene.action("Отправить пост"))
            settle()
            scene.visible("Отправить пост на публикацию?")
            assertNull(posts.created)
            scene.click(scene.action("Отправить"))
            awaitLabel("Пост отправлен на публикацию")
            awaitLabel(title)
            capture("post-feed")
            scene.focused("Категория")
            assertEquals(
                Json.parseToJsonElement("""{"title":"$title","text":"${body.replace("\n", "<br>").replace("&", "&amp;")}","category":3,"anime_ids":[3]}"""),
                Json.parseToJsonElement(checkNotNull(posts.created)),
            )
            scene.click(scene.action(title))
            awaitLabel("Изменить пост")
            scene.visible(body)
            scene.collectionTitle("Тихий город")
        }
    }

    @Test fun userPostFiltersAndTitleOnlyEditPreserveFormattedTextAndLinks() = runBlocking(Dispatchers.Swing) {
        posts.written = true
        posts.failNextEdit = true
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openProfileAction("Моя страница")
            awaitLabel("Мои публикации")
            scene.click(scene.action("Мои публикации"))
            awaitLabel(postHeadline)
            assertEquals("42", posts.lastOwner)
            scene.click(scene.action("Сортировка"))
            awaitLabel("Сначала лучшие", clickable = true)
            scene.click(scene.action("Сначала лучшие"))
            awaitLabel(postHeadline)
            scene.click(scene.action("Категория"))
            awaitLabel("Интервью")
            scene.assertNoDialogHeader("Категория", postHeadline, "Написать пост")
            capture("post-filters")
            scene.click(scene.action("Интервью"))
            awaitLabel("В этой категории нет публикаций")
            assertEquals("best", posts.lastOrder)
            assertEquals("interview", posts.lastCategory)
            scene.click(scene.action("Категория"))
            awaitLabel("Статьи")
            scene.click(scene.action("Новости аниме"))
            awaitLabel(postHeadline)
            assertEquals("anime_news", posts.lastCategory)
            scene.click(scene.action(postHeadline))
            awaitLabel("Изменить пост")
            scene.readingIcon("Нравится")
            scene.readingIcon("Не нравится")
            scene.readingIcon("Удалить пост")
            capture("post-details")
            scene.click(scene.readingIcon("Изменить пост"))
            awaitLabel("Интервью")
            val title = "Тихий город готовится к премьере"
            typeInFocusedField(title)
            press(Key.Enter, ctrl = true)
            scene.visible("Сохранить изменения в посте?")
            scene.assertAbsent("После изменения текста исходное форматирование не сохранится.")
            scene.click(scene.action("Сохранить"))
            awaitLabel("Не удалось сохранить пост. Попробуйте ещё раз.")
            assertEquals(1, posts.edits)
            scene.click(scene.action("Сохранить"))
            awaitLabel("Изменения сохранены")
            awaitLabel(title)
            assertEquals(2, posts.edits)
            assertEquals("""{"title":"$title"}""", posts.patch)
            scene.click(scene.action(title))
            awaitLabel("Изменить пост")
            scene.visible("Свет на набережной")
            scene.collectionTitle("Тихий город")
        }
    }

    @Test fun deletingPostInsideLinkedTitleRefreshesTheOriginalFeed() = runBlocking(Dispatchers.Swing) {
        posts.written = true
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openSiteAction("Новости")
            awaitLabel(postHeadline)
            scene.click(scene.action(postHeadline))
            awaitLabel("Изменить пост")
            scene.click(scene.collectionTitle("Тихий город"))
            state.awaitLoaded()
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Новости"))
            awaitLabel(postHeadline)
            assertEquals("3", posts.lastAnime)
            scene.click(scene.action("Написать пост"))
            awaitLabel("Интервью")
            scene.action("Убрать «Тихий город» из публикации")
            press(Key.Escape)
            scene.click(scene.action(postHeadline))
            awaitLabel("Удалить пост")
            scene.click(scene.action("Удалить пост"))
            settle()
            scene.rightClick(scene.action("Удалить"))
            settle()
            assertEquals(2, posts.articleReads)
            assertTrue(!posts.deleted)
            scene.click(scene.action("Удалить пост"))
            settle()
            scene.click(scene.action("Удалить"))
            awaitLabel("Пост удалён")
            awaitLabel("Пока нет новостей")
            press(Key.Escape)
            scene.focused("Новости")
            press(Key.Escape)
            press(Key.Escape)
            awaitLabel("Пока нет новостей")
            assertNull(state.panel)
            assertTrue(state.mainPage is ClientAccountPage.Posts)
            assertEquals(2, posts.articleReads)
            scene.assertAbsent(postHeadline, "Удалить пост", "Повторить")
        }
    }

    @Test fun guestReadsPostFromTitleWithoutAuthorControls() = runBlocking(Dispatchers.Swing) {
        posts.guest = true
        posts.written = true
        val state = startOffline(signedIn = false)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 840, 480) {
            openTitleMaterials()
            scene.click(scene.action("Новости"))
            awaitLabel(postHeadline)
            scene.assertAbsent("Написать пост")
            scene.click(scene.action(postHeadline))
            awaitLabel("Свет на набережной")
            scene.assertAbsent("Изменить пост", "Удалить пост", "Написать пост")
            scene.rightClick(scene.visible("Свет на набережной"))
            settle()
            scene.focused(postHeadline)
            press(Key.Escape)
            scene.focused("Новости")
            press(Key.Escape)
            scene.focused("Материалы")
            assertNull(state.panel)
            assertEquals(3L, state.selected)
        }
    }

    @Test fun guestNewsRetainsCategoryOrderAndFocusAfterReadingALongPost() = runBlocking(Dispatchers.Swing) {
        posts.festivalCover = fixtures.artwork.url(3, wide = true)
        val state = startOffline(signedIn = false)
        withScene(state, 840, 480) {
            openSiteAction("Новости")
            awaitLabel("Открытие фестиваля")
            scene.assertSectionPage("Новости")
            scene.assertAbsent("Рецензии", "Коллекции", "Люди", "Написать пост")
            scene.click(scene.action("Сортировка"))
            awaitLabel("Сначала лучшие", clickable = true)
            scene.click(scene.action("Сначала лучшие"))
            awaitLabel("Сначала лучшие")
            awaitLabel("Открытие фестиваля")
            assertEquals(2, posts.feedReads)
            scene.click(scene.action("Категория"))
            awaitLabel("Статьи")
            scene.click(scene.action("Статьи"))
            awaitLabel(posts.programmeTitle)
            scene.visible("Статьи · Сначала лучшие")
            scene.assertAbsent("Открытие фестиваля")
            assertEquals("articles", posts.lastCategory)
            assertEquals("best", posts.lastOrder)
            scene.click(scene.action(posts.programmeTitle))
            awaitLabel("Показы на набережной")
            assertTrue(SemanticsProperties.Heading in scene.visible("Показы на набережной").config)
            scene.visible("Вход на вечерние сеансы свободный.")
            scene.assertSingleArticleTitle(posts.programmeTitle)
            scene.action("Александра")
            scene.assertAbsent("Написать пост", "Изменить пост", "Удалить пост", "Нравится", "Не нравится")
            capture("news-long")
            repeat(12) { press(Key.PageDown) }
            scene.visible("До встречи на фестивале!")
            scene.readingIcon("Комментарии")
            press(Key.Escape)
            scene.focused(posts.programmeTitle)
            scene.visible("Статьи · Сначала лучшие")
            // Initial page, then one request for each committed change. Back reuses the filtered feed.
            assertEquals(3, posts.feedReads)
            assertTrue(reviews.offsets.isEmpty())
            press(Key.Escape)
            scene.focused("Новости")
        }
    }

    @Test fun newsArticleReadsTheViewersChoiceAndUpdatesTheCountFromTheReply() = runBlocking(Dispatchers.Swing) {
        posts.festivalCover = fixtures.artwork.url(3, wide = true)
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openSiteAction("Новости")
            awaitLabel("Открытие фестиваля")
            scene.assertSectionPage("Новости")
            scene.assertAbsent("Рецензии", "Коллекции", "Люди", "История маленького города")
            scene.action("Написать пост")
            capture("news-list")
            scene.click(scene.action("Открытие фестиваля"))
            awaitLabel("Не нравится · 5")
            scene.assertSingleArticleTitle("Открытие фестиваля")
            scene.click(scene.action("Мика"))
            awaitLabel("Написать", clickable = true)
            scene.action("Друзья")
            press(Key.Escape)
            awaitLabel("Не нравится · 5", clickable = true)
            scene.click(scene.action("Иллюстрация"))
            settle()
            assertTrue(scene.semanticsOwners.last().rootSemanticsNode.descendants().any {
                it.config.getOrNull(SemanticsProperties.PaneTitle) == "Иллюстрация"
            })
            capture("news-illustration")
            press(Key.Escape)
            assertEquals(true, scene.readingIcon("Не нравится · 5").config.getOrNull(SemanticsProperties.Selected))
            scene.click(scene.readingIcon("Нравится · 12"))
            awaitLabel("Нравится · 13", clickable = true)
            assertEquals(true, scene.readingIcon("Нравится · 13").config.getOrNull(SemanticsProperties.Selected))
            assertEquals(false, scene.readingIcon("Не нравится · 4").config.getOrNull(SemanticsProperties.Selected))
            capture("news-voted")
            press(Key.PageDown)
            scene.visible("В субботу состоится премьера нового фильма студии. После показа режиссёр ответит на вопросы зрителей.")
            capture("news-short")
            scene.click(scene.readingIcon("Комментарии"))
            awaitLabel("В посте мне особенно запомнился разговор на набережной.")
            capture("article-comments")
            press(Key.Escape)
            scene.readingIcon("Нравится · 13")
            press(Key.Escape)
            scene.focused("Открытие фестиваля")
            assertTrue(reviews.offsets.isEmpty())
        }
    }
}
