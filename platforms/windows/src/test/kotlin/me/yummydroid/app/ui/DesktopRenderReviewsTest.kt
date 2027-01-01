package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderReviewsTest : DesktopRenderFixture() {
    private val reviews = fixtures.reviews
    private val posts = fixtures.posts

    @Test fun titleReviewOpensFromMaterialsAndBackReturnsToTheSameReview() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel("Лена")
            scene.visible("Сначала новые")
            scene.collectionTitle("Сортировка")
            scene.assertSectionPage("Рецензии", "Статус рецензий", "Новые", "Старые", "Лучшие")
            scene.click(scene.collectionTitle("Лена"))
            awaitLabel("Нравится · 4")
            val liked = scene.readingIcon("Нравится · 4")
            assertEquals(true, liked.config.getOrNull(SemanticsProperties.Selected))
            scene.click(liked)
            awaitLabel("Нравится · 3", clickable = true)
            assertEquals(false, scene.readingIcon("Нравится · 3").config.getOrNull(SemanticsProperties.Selected))
            capture("review")
            scene.assertSectionPage("Рецензия", "Изменить рецензию", "Удалить рецензию")
            scene.click(scene.readingIcon("Комментарии"))
            awaitLabel("В отзыве мне особенно запомнился разговор на набережной.")
            press(Key.Escape)
            scene.rightClick(scene.readingIcon("Нравится · 3"))
            settle()
            scene.focused("Лена")
            press(Key.Escape)
            scene.focused("Рецензии")
            press(Key.Escape)
            assertEquals(3L, state.selected)
        }
    }

    @Test fun reviewReturnsToTheSamePageAfterVisitingALinkedTitle() = runBlocking(Dispatchers.Swing) {
        reviews.paged = true
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openSiteAction("Рецензии")
            awaitLabel("История 1")
            val list = scene.semanticsOwners.last().rootSemanticsNode.descendants().first {
                SemanticsActions.ScrollBy in it.config && it.descendants().any { row -> "История 1" in row.labels() }
            }
            val scroll = checkNotNull(list.config[SemanticsActions.ScrollBy].action)
            assertTrue(scroll(0f, 20_000f))
            settle()
            scene.assertAbsent("Показать ещё")
            val title = "История маленького города"
            // The interceptor records the offset before Compose receives the new page.
            withTimeout(5_000) {
                val range = list.config[SemanticsProperties.VerticalScrollAxisRange]
                while (true) {
                    settle()
                    if (range.value() < range.maxValue()) {
                        assertTrue(scroll(0f, 20_000f))
                    } else if (scene.semanticsOwners.last().rootSemanticsNode.descendants().any {
                            title in it.labels() && it.isEnabledAction() && !it.boundsInRoot.isEmpty
                        }) break
                    delay(5)
                }
            }
            val row = scene.collectionTitle(title)
            assertEquals(row.size.height.toFloat(), row.boundsInWindow.height, 1f)
            val top = row.boundsInWindow.top
            scene.click(row)
            awaitLabel("Нравится · 4")
            scene.click(scene.collectionTitle("Тихий город"))
            state.awaitLoaded()
            awaitLabel("В планах")
            press(Key.Escape)
            awaitLabel("Нравится · 4")
            press(Key.Escape)
            awaitLabel(title)
            scene.focused(title)
            assertEquals(top, scene.collectionTitle(title).boundsInWindow.top, 1f)
            assertEquals(2, reviews.offsets.size)
        }
    }

    @Test fun reviewsOpenDirectlyAndRetainTheChosenOrderOnReturn() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openSiteAction("Рецензии")
            awaitLabel("История маленького города")
            scene.assertSectionPage("Рецензии")
            scene.assertAbsent("Новости", "Люди", "Коллекции", "Категория", "Написать пост")
            scene.visible("Сначала новые")
            scene.assertAbsent("Статус рецензий", "Новые", "Старые", "Лучшие")
            capture("reviews-list")
            scene.click(scene.collectionTitle("Сортировка"))
            awaitLabel("Сначала лучшие", clickable = true)
            scene.action("Сначала новые")
            scene.action("Сначала старые")
            capture("reviews-sort")
            scene.click(scene.action("Сначала лучшие"))
            awaitLabel("Свет в окнах")
            scene.visible("Сначала лучшие")
            scene.focused("Сортировка")
            scene.assertAbsent("Чужой черновик", "Написать рецензию")
            scene.click(scene.action("Свет в окнах"))
            awaitLabel("Нравится · 4")
            scene.action("Лена")
            scene.collectionTitle("Тихий город")
            scene.assertSingleArticleTitle("Тихий город")
            capture("review-short")
            press(Key.Escape)
            scene.focused("Свет в окнах")
            scene.visible("Сначала лучшие")
            scene.collectionTitle("Сортировка")
            scene.assertAbsent("Новые", "Старые", "Лучшие")
            assertEquals(2, reviews.offsets.size)
            assertEquals(0, posts.feedReads)
            press(Key.Escape)
            scene.focused("Рецензии")
        }
    }

    @Test fun createReviewUsesZeroAndDoesNotDiscardTheDraftOnBack() = runBlocking(Dispatchers.Swing) {
        reviews.enabled = true
        val state = startOffline(signedIn = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel("Написать рецензию")
            scene.click(scene.action("Написать рецензию"))
            awaitLabel("Текст рецензии")
            val body = "Финал перечёркивает всё, ради чего я смотрел этот сериал. Жаль, что история бухты осталась без развязки."
            typeInFocusedField(body)
            assertTrue(runCatching { scene.action("Отправить рецензию") }.isFailure)
            scene.click(scene.action("0"))
            settle()
            scene.click(scene.action("Разрешить комментарии"))
            settle()
            press(Key.Escape)
            scene.click(scene.action("Продолжить"))
            settle()
            capture("review-editor")
            scene.click(scene.action("Отправить рецензию"))
            settle()
            scene.visible("Отправить рецензию на проверку?")
            assertNull(reviews.created)
            scene.click(scene.action("Отправить"))
            awaitLabel("Рецензия отправлена на проверку")
            awaitLabel("Юки")
            scene.assertAbsent("Написать рецензию")
            assertEquals(
                Json.parseToJsonElement("""{"anime_id":3,"text":"$body","rating":{"average":0},"commentable":false}"""),
                Json.parseToJsonElement(checkNotNull(reviews.created)),
            )
        }
    }

    @Test fun profileReviewOpensAnimeReturnsToArticleAndOnlySendsChangedFields() = runBlocking(Dispatchers.Swing) {
        reviews.enabled = true
        reviews.written = true
        reviews.declined = true
        reviews.allowComments = false
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openProfileAction("Моя страница")
            awaitLabel("Мои рецензии")
            scene.click(scene.action("Мои рецензии"))
            awaitLabel("Нет опубликованных рецензий")
            scene.visible("Опубликованные")
            scene.assertAbsent("На проверке", "Отклонённые")
            scene.click(scene.collectionTitle("Статус рецензий"))
            awaitLabel("На проверке", clickable = true)
            scene.action("Опубликованные")
            scene.action("Отклонённые")
            capture("review-status-picker")
            scene.click(scene.action("На проверке"))
            awaitLabel("Нет рецензий на проверке")
            scene.visible("На проверке")
            scene.focused("Статус рецензий")
            scene.click(scene.collectionTitle("Статус рецензий"))
            awaitLabel("Отклонённые", clickable = true)
            scene.click(scene.action("Отклонённые"))
            val preview = "Тихий город раскрывается медленно. Каждый вечер здесь важнее громких событий."
            awaitLabel(preview)
            scene.visible("Отклонённые")
            capture("review-status")
            scene.click(scene.action(preview))
            awaitLabel("Комментарий модератора")
            scene.visible("Пожалуйста, уточните финальный абзац перед публикацией.")
            scene.assertAbsent("Комментарии", "Нравится", "Не нравится")
            capture("review-moderation")
            scene.click(scene.collectionTitle("Тихий город"))
            state.awaitLoaded()
            awaitLabel("В планах")
            assertEquals(3L, state.selected)
            press(Key.Escape)
            awaitLabel("Комментарий модератора")
            scene.click(scene.readingIcon("Изменить рецензию"))
            awaitLabel("Текст рецензии")
            scene.click(scene.action("9"))
            settle()
            scene.click(scene.action("Сохранить"))
            settle()
            scene.visible("Сохранить изменения в рецензии?")
            scene.assertAbsent("После изменения текста исходное форматирование не сохранится.")
            scene.click(scene.action("Сохранить"))
            awaitLabel("Изменения сохранены")
            assertEquals("""{"rating":{"average":9}}""", reviews.patch)
            awaitLabel(preview)
            scene.click(scene.action(preview))
            awaitLabel("Удалить рецензию")
            scene.click(scene.readingIcon("Удалить рецензию"))
            settle()
            press(Key.Escape)
            assertTrue(!reviews.deleted)
            scene.click(scene.action("Удалить рецензию"))
            settle()
            scene.click(scene.action("Удалить"))
            awaitLabel("Рецензия удалена")
            awaitLabel("Нет отклонённых рецензий")
            assertTrue(reviews.deleted)
        }
    }

    @Test fun deletingReviewFromAnimeAlsoClosesTheDeletedArticleBackInProfile() = runBlocking(Dispatchers.Swing) {
        reviews.enabled = true
        reviews.written = true
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openProfileAction("Моя страница")
            awaitLabel("Мои рецензии")
            scene.click(scene.action("Мои рецензии"))
            awaitLabel("Нет опубликованных рецензий")
            scene.click(scene.collectionTitle("Статус рецензий"))
            awaitLabel("На проверке", clickable = true)
            scene.click(scene.action("На проверке"))
            val preview = "Тихий город раскрывается медленно. Каждый вечер здесь важнее громких событий."
            awaitLabel(preview)
            scene.click(scene.action(preview))
            awaitLabel("Изменить рецензию")
            scene.click(scene.collectionTitle("Тихий город"))
            state.awaitLoaded()
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel(preview)
            scene.click(scene.action(preview))
            awaitLabel("Удалить рецензию")
            scene.click(scene.action("Удалить рецензию"))
            settle()
            scene.click(scene.action("Удалить"))
            awaitLabel("Рецензия удалена")
            awaitLabel("У этого аниме пока нет рецензий")
            press(Key.Escape)
            press(Key.Escape)
            press(Key.Escape)
            awaitLabel("Нет рецензий на проверке")
            scene.assertAbsent("Удалить рецензию", "Повторить", preview)
            assertTrue(reviews.deleted)
            assertEquals(2, reviews.articleReads)
        }
    }

    @Test fun reviewEditorPreservesLongFormattedDraftAndWaitsForExplicitRetry() = runBlocking(Dispatchers.Swing) {
        reviews.enabled = true
        reviews.written = true
        reviews.failNextEdit = true
        val state = startOffline(signedIn = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 840, 480) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel("Юки")
            scene.click(scene.action("Юки"))
            awaitLabel("Изменить рецензию")
            scene.click(scene.action("Изменить рецензию"))
            awaitLabel("Текст рецензии")
            val body = (1..55).joinToString("\n\n") { "Глава $it. Здесь начинается история приморского города и его жителей." }
            typeInFocusedField(body)
            val warning = "После изменения текста исходное форматирование не сохранится."
            scene.visible(warning)
            capture("review-long-editor")
            press(Key.Enter, ctrl = true)
            scene.visible("Сохранить изменения в рецензии?")
            scene.visible(warning)
            scene.click(scene.action("Сохранить"))
            awaitLabel("Не удалось сохранить рецензию. Попробуйте ещё раз.")
            assertEquals(1, reviews.edits)
            scene.rightClick(scene.action("Отмена"))
            settle()
            scene.visible(warning)
            scene.click(scene.action("Сохранить"))
            settle()
            scene.click(scene.action("Сохранить"))
            awaitLabel("Изменения сохранены")
            assertEquals(2, reviews.edits)
            assertEquals(
                kotlinx.serialization.json.buildJsonObject { put("text", kotlinx.serialization.json.JsonPrimitive(body)) },
                Json.parseToJsonElement(checkNotNull(reviews.patch)),
            )
        }
    }

    @Test fun reviewEditorAndTokenAreDiscardedAfterAccountChange() = runBlocking(Dispatchers.Swing) {
        reviews.enabled = true
        val state = startOffline(signedIn = true)
        val oldSession = checkNotNull(state.reviewSession())
        state.open(3)
        state.awaitLoaded()
        withScene(state, 840, 480) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel("Написать рецензию")
            scene.click(scene.action("Написать рецензию"))
            awaitLabel("Текст рецензии")
            typeInFocusedField("Личный черновик")
            state.logout()
            state.awaitLoaded()
            settle()
            scene.assertAbsent("Текст рецензии", "Личный черновик", "Написать рецензию")
            val error = runCatching { oldSession.getAnimeReviewPage(3) }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertNull(reviews.created)
        }
    }

    @Test fun guestCanPageThroughALongReviewWithoutVoteActions() = runBlocking(Dispatchers.Swing) {
        fixtures.longReview = true
        val state = startOffline(signedIn = false)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 840, 480) {
            openTitleMaterials()
            scene.click(scene.action("Рецензии"))
            awaitLabel("Лена")
            scene.click(scene.action("Лена"))
            awaitLabel("Впечатления от фильма")
            assertTrue(SemanticsProperties.Heading in scene.visible("Впечатления от фильма").config)
            capture("review-long-start")
            val bottom = "Последний кадр"
            assertTrue(runCatching { scene.visible(bottom) }.isFailure)
            repeat(10) { press(Key.PageDown) }
            scene.visible(bottom)
            for (counter in listOf("Нравится · 4", "Не нравится · 2")) {
                assertTrue(SemanticsActions.OnClick !in scene.visible(counter).config)
            }
            capture("review-long")
            repeat(10) { press(Key.PageUp) }
            scene.visible("Впечатления от фильма")
            press(Key.Escape)
            scene.action("Лена")
            press(Key.Escape)
            scene.focused("Рецензии")
            press(Key.Escape)
            scene.focused("Материалы")
            assertEquals(3L, state.selected)
        }
    }
}
