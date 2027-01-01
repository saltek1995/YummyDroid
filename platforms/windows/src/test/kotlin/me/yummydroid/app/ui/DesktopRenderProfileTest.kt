package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.R
import me.yummydroid.app.data.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderProfileTest : DesktopRenderFixture() {
    @Test fun accountChatProfileAndBackKeepTheReplyAndCloseOneDialogAtATime() = runBlocking(Dispatchers.Swing) {
        val state = startWithCatalog(
            profile = UserProfile(42, "Юки", "", "Собираю коллекцию любимых сериалов", unreadMessages = 3,
                unreadNotifications = 5),
        )
        withScene(state, 1280, 780) {
            openProfileAndCheckActions()
            scene.focused("Библиотека")
            press(Key.DirectionRight)
            scene.focused("Сообщения")
            press(Key.Enter)
            awaitLabel("Мика")
            capture("inbox")
            scene.assertNoDialogHeader("Сообщения")
            scene.click(scene.visible("Мика"))
            awaitLabel("Ответить")
            scene.click(scene.action("Ответить"))
            settle()
            scene.action("Отменить ответ")
            capture("chat")
            scene.click(scene.action("Мика"))
            awaitLabel("Написать")
            awaitLabel("Вы друзья")
            capture("person")
            scene.click(scene.action("Написать"))
            settle()
            scene.action("Отменить ответ")
            scene.click(scene.action("Мика"))
            awaitLabel("Написать")
            scene.rightClick(scene.action("Написать"))
            settle()
            scene.action("Отменить ответ")
            press(Key.Escape)
            scene.action("Ответить")
            press(Key.Escape)
            scene.action("Новый диалог")
            press(Key.Escape)
            assertEquals(DesktopPanel.Profile, state.panel)
            scene.focused("Сообщения")
            scene.action("Уведомления")
            press(Key.Escape)
            assertNull(state.panel)
        }
    }

    private fun RenderSession.openProfileAndCheckActions() {
        settle()
        scene.click(scene.action("Профиль"))
        capture("profile")
        scene.assertNoDialogHeader("Профиль")
        val columns = listOf(
            "Библиотека" to "Сообщения",
            "Подписки" to "Друзья",
            "Уведомления" to "Профиль на сайте",
            "Редактировать профиль" to "Изменить пароль",
            "Аккаунты" to "Выйти",
        )
        for ((first, second) in columns) {
            val left = scene.action(first).boundsInWindow
            val right = scene.action(second).boundsInWindow
            assertEquals(first, left.center.y, right.center.y, 1f)
            assertTrue(first, left.right < right.left && minOf(left.height, right.height) >= 48f)
        }
        scene.assertAbsent("Коллекции", "Новости", "Поиск пользователей", "История на сайте", "Сообщество", "Видеоблогеры")
        scene.assertAbsent("Новые серии")
        scene.assertAbsent("Мои коллекции")
        scene.action("Моя страница")
        scene.action("Уведомления")
    }

    @Test fun notificationsOpenFromProfileAndEscapePreservesTheUnderlyingAccountMenu() = runBlocking(Dispatchers.Swing) {
        val state = startWithCatalog(profile = UserProfile(42, "Юки", "", unreadNotifications = 2))
        withScene(state, 960, 540) {
            openProfileAction("Уведомления")
            awaitLabel(russianText(R.string.ui_no_notifications))
            capture("notifications")
            scene.assertNoDialogHeader("Уведомления")
            scene.click(scene.action(russianText(R.string.notification_filter_title)))
            settle()
            scene.assertNoDialogHeader(russianText(R.string.notification_filter_title))
            scene.focused("Новые серии")
            scene.action("Другое")
            press(Key.Escape)
            scene.action(russianText(R.string.notification_filter_title))
            press(Key.Escape)
            scene.focused("Уведомления")
            scene.action("Сообщения")
            press(Key.Escape)
            assertNull(state.panel)
            assertEquals(0, state.profile?.unreadNotifications)
        }
    }

    @Test fun profileListsKeepActionsBesideContentAndSwitchFriendGroups() = runBlocking(Dispatchers.Swing) {
        fixtures.populatedInbox = true
        val state = startOffline(signedIn = true)
        withScene(state, 960, 540) {
            openProfileAction("Уведомления")
            awaitLabel("Вышла новая серия")
            scene.action(russianText(R.string.ui_mark_read))
            scene.action("Прочитать все")
            capture("notification-list")
            scene.click(scene.action("Сад воспоминаний"))
            settle()
            scene.assertAbsent("Назад", "Прочитать все")
            scene.rightClick(scene.visible("Доступна третья серия"))
            awaitLabel("Прочитать все", clickable = true)
            press(Key.Escape)
            scene.click(scene.action("Друзья"))
            awaitLabel("Мика")
            capture("friend-list")
            scene.click(scene.action("Выбрать список"))
            awaitLabel("Входящие заявки", clickable = true)
            capture("friend-filters")
            scene.click(scene.action("Входящие заявки"))
            awaitLabel("Алиса")
            scene.action("Выбрать список")
        }
    }

    @Test fun ownPublicProfileRestoresTheAccountMenuOnBack() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true)
        withScene(state, 1280, 780) {
            openProfileAction("Моя страница")
            awaitLabel("Пишу о тихих историях.")
            scene.focused("Статистика просмотров")
            scene.action("Мои рецензии")
            scene.action("Мои публикации")
            scene.assertAbsent("Написать")
            press(Key.Escape)
            scene.focused("Моя страница")
            scene.assertAbsent("Пишу о тихих историях.")
            press(Key.Escape)
            assertNull(state.accountNavigation)
        }
    }
}
