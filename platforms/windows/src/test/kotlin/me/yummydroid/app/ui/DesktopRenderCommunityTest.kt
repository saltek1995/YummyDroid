package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderCommunityTest : DesktopRenderFixture() {
    @Test fun siteMenuOpensPublicPagesDirectlyAndReturnsOneLevelAtATime() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 1280, 780) {
            openSiteAction("Пользователи")
            awaitLabel("Никнейм")
            press(Key.Escape)
            chooseMenuItem("Новости")
            awaitLabel("Пока нет новостей")
            scene.assertSectionPage("Новости")
            scene.assertAbsent("Рецензии", "Люди", "Коллекции")
            scene.click(scene.action("Настройки"))
            settle()
            scene.assertSectionPage("Настройки", "Пока нет новостей")
            press(Key.Escape)
            settle()
            scene.assertSectionPage("Новости")
            scene.visible("Пока нет новостей")
            press(Key.Escape)
            scene.focused("Новости")
            chooseMenuItem("Видео")
            awaitLabel("Мария")
            scene.click(scene.action("Мария"))
            awaitLabel("Первый взгляд")
            scene.action("Отписаться")
            capture("blogger-author")
            scene.click(scene.action("Первый взгляд"))
            awaitLabel("Смотреть на YouTube")
            capture("bloggers")
            scene.rightClick(scene.action("Смотреть на YouTube"))
            settle()
            scene.action("Первый взгляд")
            press(Key.Escape)
            scene.action("Мария")
            press(Key.Escape)
            assertEquals(DesktopPanel.Shortcuts, state.panel)
            scene.action("Пользователи")
            press(Key.Escape)
            assertNull(state.panel)
        }
    }

    @Test fun bloggerCountersShareTheHeaderWithSubscriptionAtBothWidths() = runBlocking(Dispatchers.Swing) {
        for (width in listOf(320, 760)) {
            val state = startOffline(signedIn = true)
            withScene(state, width, 640) {
                openSiteAction("Видео")
                awaitLabel("Орбита")
                scene.click(scene.action("Орбита"))
                awaitLabel("Первый взгляд")
                val stats = scene.visible(if (width == 320) "10 видео\n2 подписчика" else "10 видео · 2 подписчика").boundsInWindow
                val subscribe = scene.action("Подписаться").boundsInWindow
                assertTrue(stats.right <= subscribe.left && stats.center.y in subscribe.top..subscribe.bottom)
                assertTrue(subscribe.right <= width && subscribe.bottom <= scene.action("Первый взгляд").boundsInWindow.top)
                capture("blogger-summary")
                press(Key.Escape)
                scene.focused("Орбита")
            }
        }
    }

    @Test fun offlineBloggerVoteKeepsRealTotalsAndCanBeRemovedBeforeReconnect() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openSiteAction("Видео")
            awaitLabel("Мария")
            scene.click(scene.action("Мария"))
            awaitLabel("Первый взгляд")
            scene.click(scene.action("Первый взгляд"))
            awaitLabel("Нравится · 11")
            scene.click(scene.action("Не нравится · 2"))
            awaitLabel(russianText(R.string.vote_pending))
            val initial = scene.action("Не нравится · 2")
            assertEquals(true, initial.config.getOrNull(SemanticsProperties.Selected))
            capture("vote-queued")
            scene.click(initial)
            withTimeout(5_000) {
                while (true) {
                    settle()
                    val label = scene.visible("Не нравится · 2")
                    if (label.config.getOrNull(SemanticsProperties.Selected) == false &&
                        SemanticsProperties.Disabled !in label.config) break
                    delay(5)
                }
            }
            assertEquals(false, scene.action("Нравится · 11").config.getOrNull(SemanticsProperties.Selected))
            press(Key.Escape)
            scene.action("Первый взгляд")
        }
    }

    @Test fun guestTitleMaterialsReturnFocusToTheStripOnCancel() = runBlocking(Dispatchers.Swing) {
        val state = startAtTitle(3L, signedIn = false)
        withScene(state, 840, 480) {
            settle()
            scene.assertAbsent("На сайт", "Любимые", "Статус просмотра", "Подписки на новые серии")
            scene.assertAbsent("Ещё", "Видео о тайтле", "Рецензии", "Новости", "Все обсуждения")
            openTitleMaterials()
            scene.assertNoDialogHeader(
                "Материалы и обсуждения", "Оценить аниме", "В коллекцию",
                "Любимые", "Статус просмотра", "Подписки на новые серии",
            )
            val rows = listOf("Трейлеры", "Коллекции", "Рецензии", "Новости", "Все обсуждения", "В списках зрителей", "Видео о тайтле")
            val positions = rows.map { scene.collectionTitle(it).boundsInWindow.top }
            assertTrue(positions.zipWithNext().all { (first, next) -> first < next })
            scene.focused("Трейлеры")
            press(Key.Escape)
            scene.focused("Материалы")
            press(Key.Enter)
            scene.focused("Трейлеры")
            scene.rightClick(scene.action("Новости"))
            settle()
            scene.assertAbsent(*rows.toTypedArray())
            scene.focused("Материалы")
            assertEquals(3L, state.selected)
        }
    }

    @Test fun guestTitleMaterialsOpenTheCurrentDiscussionAndRestoreItsRow() = runBlocking(Dispatchers.Swing) {
        withGuestDiscussion(840, 480) { state ->
            awaitLabel("Ответы · 1", clickable = true)
            assertEquals(DesktopPanel.Comments, state.panel)
            scene.assertAbsent("Сохранённые обсуждения", "Все обсуждения", "Рецензии", "Новости", "Видео о тайтле")
        }
    }

    @Test fun titleVideoReturnsToMaterialsThenToTheSameTitle() = runBlocking(Dispatchers.Swing) {
        val state = startAtTitle(3L, signedIn = true)
        withScene(state, 960, 540) {
            awaitLabel("В планах")
            openTitleMaterials()
            scene.click(scene.action("Видео о тайтле"))
            awaitLabel("Первый взгляд")
            scene.rightClick(scene.action("Первый взгляд"))
            settle()
            scene.focused("Видео о тайтле")
            press(Key.Escape)
            scene.focused("Материалы")
            assertEquals(3L, state.selected)
            scene.action("Статус просмотра")
        }
    }
}
