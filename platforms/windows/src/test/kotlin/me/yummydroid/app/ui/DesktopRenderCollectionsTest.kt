package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import me.yummydroid.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderCollectionsTest : DesktopRenderFixture() {
    private val collections = fixtures.collections

    @Test fun myCollectionKeepsTheDraftUntilSavedAndReturnsOneLevelAtATime() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openPrivateCollectionAndCancelDeletion()
            removeOnlyTitleAndKeepDraftUntilSaved()
            scene.rightClick(scene.action("Изменить коллекцию"))
            awaitDismissal("Изменить коллекцию")
            awaitLabel("0 аниме • Юки")
            scene.assertAbsent("В этой коллекции пока нет аниме")
            scene.click(scene.action(collections.title))
            awaitLabel("В этой коллекции пока нет аниме")
            press(Key.Escape)
            scene.assertAbsent("Изменить коллекцию")
            scene.action("Создать коллекцию")
            press(Key.Escape)
            scene.assertAbsent(collections.title)
            assertEquals(DesktopPanel.Shortcuts, state.panel)
            press(Key.Escape)
            assertNull(state.panel)
        }
    }

    private suspend fun RenderSession.openPrivateCollectionAndCancelDeletion() {
        openMyCollections()
        capture("my-collections")
        scene.action("Создать коллекцию")
        scene.click(scene.action(collections.title, russianText(R.string.collection_private), "1 аниме • Юки"))
        awaitLabel("Изменить коллекцию")
        // The collection grid claims focus on its next frame.
        withTimeout(5_000) {
            while (scene.focusedNodes().none { SemanticsActions.OnClick !in it.config }) {
                yield()
                settle()
            }
        }
        press(Key.Enter)
        settle()
        scene.action("Нравится")
        scene.action("Не нравится")
        scene.assertAbsent("Нравится · 0", "Не нравится · 0")
        capture("collection-details")
        scene.assertMainPage("Коллекция")
        scene.visible(collections.title)
        scene.click(scene.action("Удалить коллекцию"))
        settle()
        scene.focused("Отмена")
        assertTrue(scene.semanticsOwners.last().rootSemanticsNode.descendants().any { node ->
            !node.boundsInRoot.isEmpty && node.labels().any { collections.title in it && "Восстановить её не получится." in it }
        })
        scene.rightClick(scene.action("Удалить"))
        settle()
        scene.assertAbsent("Удалить")
    }

    private suspend fun RenderSession.removeOnlyTitleAndKeepDraftUntilSaved() {
        scene.click(scene.action("Изменить коллекцию"))
        awaitLabel("Название")
        scene.assertNoDialogHeader("Изменить коллекцию")
        scrollDownFrom("Название")
        capture("collection-edit")
        scene.click(scene.action("Убрать «${titles.first()}» из коллекции"))
        settle()
        scene.visible("Аниме · 0")
        scene.action("Сохранить")
        press(Key.Escape)
        scene.visible("Несохранённые изменения будут потеряны.")
        scene.action("Отменить изменения")
        scene.click(scene.action("Продолжить"))
        settle()
        assertTrue(collections.patches.isEmpty())
        scene.click(scene.action("Сохранить"))
        awaitDismissal("Сохранить")
        awaitLabel("В этой коллекции пока нет аниме")
        assertEquals(Json.parseToJsonElement("""{"anime_ids":[]}"""), collections.patches.single())
    }

    @Test fun titleFromMyCollectionReturnsToTheOpenCollectionThenSiteMenu() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openMyCollections()
            scene.click(scene.action(collections.title))
            awaitLabel("Изменить коллекцию")
            scene.click(scene.collectionTitle(titles.first()))
            state.awaitLoaded()
            awaitLabel("Серии", clickable = true)
            assertEquals(1L, state.selected)
            scene.assertAbsent("Удалить коллекцию", "Серия 1")
            scene.rightClick(scene.action("Серии"))
            awaitLabel("Изменить коллекцию")
            assertNull(state.selected)
            assertEquals(true, scene.collectionTitle(titles.first()).config.getOrNull(SemanticsProperties.Focused))
            press(Key.Escape)
            scene.action(collections.title)
            scene.assertAbsent("Удалить коллекцию")
            press(Key.Escape)
            scene.action("Коллекции")
            press(Key.Escape)
            assertNull(state.panel)
        }
    }

    @Test fun newPrivateCollectionKeepsTheSelectedTitlesInTheEditedOrder() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        val title = "Ветер и облака"
        withScene(state, 960, 540) {
            openMyCollections()
            scene.click(scene.action("Создать коллекцию"))
            awaitLabel("Название")
            scene.assertNoDialogHeader("Создать коллекцию")
            typeInFocusedField(title)
            scrollDownFrom("Название")
            scene.click(scene.action("Английский"))
            settle()
            scene.click(scene.action("Добавить аниме"))
            awaitLabel("Введите минимум 2 символа")
            typeInFocusedField("над")
            press(Key.Enter)
            awaitLabel("Добавить")
            scene.click(scene.action(titles[0], "Добавить"))
            awaitLabel("В коллекции · 1")
            scene.visible(titles[0], "В коллекции")
            capture("collection-search")
            scene.assertInsetClearButton()
            val first = scene.action(titles[0], "В коллекции").boundsInWindow
            val second = scene.action(titles[3], "Добавить").boundsInWindow
            val done = scene.action("Готово").boundsInWindow
            assertEquals(first.top, second.top, 1f)
            assertEquals(second.right, done.right, 2f)
            assertTrue("Extra space below results: $second, $done", done.top - second.bottom in 4f..20f)
            scene.click(scene.action(titles[3], "Добавить"))
            awaitLabel("В коллекции · 2")
            scene.click(scene.action("Готово"))
            settle()
            scrollDownFrom("Добавить аниме")
            scene.click(scene.action("Переместить «${titles[3]}» вверх"))
            settle()
            scene.click(scene.action("Сохранить"))
            awaitDismissal("Сохранить")
            awaitLabel("Изменить коллекцию")
            assertEquals(
                Json.parseToJsonElement("""{"title":"$title","description":"","public":false,"language":"en","anime_ids":[4,1]}"""),
                collections.creations.single(),
            )
            press(Key.Escape)
            awaitLabel(title)
            scene.assertAbsent("Изменить коллекцию")
            scene.action(title, russianText(R.string.collection_private), "2 аниме • Юки")
        }
    }

    @Test fun signedInTitleAddsToAnExistingCollectionOnlyOnce() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        state.open(3)
        state.awaitLoaded()
        withScene(state, 960, 540) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("В коллекцию"))
            awaitLabel(collections.title)
            scene.click(scene.action(collections.title))
            awaitLabel("Добавить")
            scene.click(scene.action("Добавить"))
            awaitLabel("Добавлено в коллекцию")
            scene.click(scene.action("Готово"))
            awaitLabel("2 аниме")
            scene.click(scene.action(collections.title))
            awaitLabel("Уже в коллекции")
            scene.click(scene.action("Готово"))
            awaitLabel(collections.title)
            press(Key.Escape)
            scene.assertAbsent(collections.title)
            scene.focused("В коллекцию")
            press(Key.Escape)
            scene.assertAbsent("В коллекцию")
            assertEquals(3L, state.selected)
            scene.action("Статус просмотра")
            assertEquals(Json.parseToJsonElement("""{"anime_ids":[1,3]}"""), collections.patches.single())
        }
    }

    @Test fun guestSeesOnlyPublicCollectionsWithoutOwnerOrVotingActions() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        withScene(state, 960, 540) {
            settle()
            val catalogCard = scene.action(titles.first()).size
            openSiteAction("Коллекции")
            awaitLabel(collections.publicTitle)
            scene.assertMainPage("Коллекции")
            val filter = scene.action("Поиск в загруженных коллекциях")
            assertEquals(scene.action("Меню").boundsInRoot.center.y, filter.boundsInRoot.center.y, 1f)
            scene.assertAbsent(titles.first(), "Обновить каталог", "Загружено · 1")
            scene.assertAbsent(collections.title, "Мои коллекции", "Только мои", "Создать коллекцию", "Люди", "Новости", "Рецензии")
            val card = scene.action(collections.publicTitle, "Мика")
            assertEquals(catalogCard, card.size)
            assertTrue(card.labels().none { it.endsWith(" аниме") })
            scene.click(card)
            awaitLabel("${russianText(R.string.collection_visible)}   ·   1 аниме")
            scene.assertAbsent("Скопировать ссылку для YummyDroid", "Поделиться коллекцией")
            scene.assertMainPage("Коллекция")
            scene.assertAbsent("Поиск в загруженных коллекциях", "Нравится · 0", "Не нравится · 0")
            scene.assertAbsent("Изменить коллекцию", "Удалить коллекцию", "Нравится", "Не нравится")
            scene.click(scene.collectionTitle(titles[1]))
            state.awaitLoaded()
            awaitLabel("Серии", clickable = true)
            assertEquals(2L, state.selected)
            press(Key.Escape)
            awaitLabel("${russianText(R.string.collection_visible)}   ·   1 аниме")
            scene.assertAbsent("Скопировать ссылку для YummyDroid", "Поделиться коллекцией")
            assertEquals(true, scene.collectionTitle(titles[1]).config.getOrNull(SemanticsProperties.Focused))
            press(Key.Escape)
            scene.assertAbsent("Скопировать ссылку для YummyDroid")
            awaitLabel(collections.publicTitle)
            scene.action(collections.publicTitle, "1 аниме • Мика")
            scene.focused(collections.publicTitle)
            scene.click(scene.action("Каталог"))
            settle()
            scene.action(titles.first())
            assertNull(state.accountNavigation)
        }
    }

    @Test fun compactCollectionTabsSwitchByArrowAndKeepLocalSearchSeparate() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 840, 480) {
            openSiteAction("Коллекции")
            awaitLabel(collections.publicTitle)
            scene.focused("Все")
            press(Key.DirectionDown)
            scene.focused(collections.publicTitle)
            press(Key.DirectionUp)
            scene.focused("Все")
            press(Key.DirectionRight)
            awaitLabel(collections.title)
            scene.focused("Мои коллекции")
            press(Key.DirectionDown)
            scene.focused(collections.title)
            press(Key.DirectionUp)
            scene.focused("Мои коллекции")
            press(Key.DirectionRight)
            scene.focused("Поиск в загруженных коллекциях")
            press(Key.Enter)
            press(Key.DirectionDown)
            scene.focused(collections.title)
            press(Key.DirectionUp)
            assertTrue(scene.focusedNodes().any { SemanticsActions.SetText in it.config })
            typeInFocusedField("запрос без совпадений")
            scene.visible("Среди загруженных ничего не найдено")
            scene.click(scene.action("Все"))
            awaitLabel(collections.publicTitle)
            scene.assertAbsent("Поиск по загруженным")
            press(Key.DirectionRight)
            awaitLabel("Среди загруженных ничего не найдено")
            press(Key.Escape)
            scene.action(collections.title)
            scene.assertAbsent("Поиск по загруженным")
            scene.assertMainPage("Коллекции")
            press(Key.DirectionDown)
            scene.focused(collections.title)
            press(Key.DirectionLeft)
            awaitLabel(collections.publicTitle)
            assertTrue(scene.action("Все").config[SemanticsProperties.Selected])
            scene.focused(collections.publicTitle)
            scene.assertAbsent("Поиск по загруженным")
            press(Key.DirectionRight)
            awaitDismissal(collections.publicTitle)
            assertTrue(scene.action("Мои коллекции").config[SemanticsProperties.Selected])
            scene.focused(collections.title)
            scene.assertAbsent("Поиск по загруженным", "Среди загруженных ничего не найдено")
            press(Key.DirectionUp)
            scene.focused("Мои коллекции")
        }
    }

    private suspend fun RenderSession.openMyCollections() {
        openSiteAction("Коллекции")
        awaitLabel(collections.publicTitle)
        scene.assertAbsent("Люди", "Новости", "Рецензии", "Поиск по загруженным", "Только мои")
        val all = scene.action("Все").boundsInRoot
        val mine = scene.action("Мои коллекции").boundsInRoot
        val search = scene.action("Поиск в загруженных коллекциях").boundsInRoot
        val create = scene.action("Создать коллекцию").boundsInRoot
        assertTrue(all.right < mine.left && mine.right < search.left && search.right < create.left)
        assertTrue(mine.right < create.right / 2)
        assertEquals(all.center.y, create.center.y, 1f)
        scene.click(scene.action("Мои коллекции"))
        awaitLabel(collections.title)
        scene.assertAbsent(collections.publicTitle)
        assertEquals(true, scene.action("Мои коллекции").config.getOrNull(SemanticsProperties.Selected))
    }
}
