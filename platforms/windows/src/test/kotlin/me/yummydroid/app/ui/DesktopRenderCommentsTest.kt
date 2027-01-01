package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.CommentSnapshotStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopRenderCommentsTest : DesktopRenderFixture() {
    @Test fun guestCanReadTheCommentAuthorProfileAndReturnToTheDiscussion() = runBlocking(Dispatchers.Swing) {
        withGuestDiscussion(960, 720) { state ->
            awaitLabel("Мика", clickable = true)
            scene.click(scene.action("Мика"))
            awaitLabel("Люблю старую анимацию и истории о космосе.")
            scene.focused("Друзья")
            scene.action("Списки аниме")
            scene.assertAbsent("Написать", "Добавить в друзья")
            scene.rightClick(scene.action("Друзья"))
            awaitDismissal("Люблю старую анимацию и истории о космосе.")
            scene.action("Ответы · 1")
            assertEquals(DesktopPanel.Comments, state.panel)
        }
    }

    @Test fun guestThreadFromNarrowTitleReturnsToTheComment() = runBlocking(Dispatchers.Swing) {
        val state = startAtTitle(3L, signedIn = false)
        withScene(state, 360, 640) {
            val comment = "Особенно понравился эпизод у пристани."
            settle()
            scrollToTitleSection("Комментарии")
            awaitLabel(comment, clickable = true)
            scene.click(scene.action(comment))
            awaitLabel("Показать спойлер", clickable = true)
            scene.assertAbsent("Сохранённые обсуждения")
            capture("live-thread")
            scene.click(scene.action("Показать спойлер"))
            settle()
            capture("live-thread-revealed")
            press(Key.Escape)
            awaitDismissal("Рен")
            scene.action(comment)
        }
    }

    @Test fun guestThreadCopiesAreOptInHideSpoilersAndRespectClearing() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        val threads = state.socialCopies().threads
        assertNull(threads.recordingGeneration())
        withScene(state, 960, 540) {
            val switch = "Сохранять открытые обсуждения"
            enableThreadCopies(switch)
            val title = readAndSaveThread(state, threads)
            revealSpoilerInSavedCopy(title)
            scene.click(scene.action("Очистить обсуждения"))
            awaitLabel("Новые обсуждения продолжат сохраняться.")
            scene.focused("Отмена")
            press(Key.Escape)
            assertEquals(1, threads.list().size)
            scene.click(scene.action("Очистить обсуждения"))
            awaitLabel("Новые обсуждения продолжат сохраняться.")
            scene.click(scene.action("Удалить"))
            awaitLabel("Копии удалены")
            assertTrue(threads.list().isEmpty())
            assertTrue(threads.recordingGeneration() != null)
            scene.click(scene.action(switch))
            awaitLabel("Новые обсуждения больше не будут сохраняться.")
            scene.click(scene.action("Отключить и удалить"))
            awaitLabel(switch)
            assertNull(threads.recordingGeneration())
            press(Key.Escape)
            assertNull(state.panel)
        }
    }

    private suspend fun RenderSession.enableThreadCopies(switch: String) {
        settle()
        scene.click(scene.action("Настройки"))
        settle()
        goToSettingsSection("Сохранённые обсуждения")
        awaitLabel(switch, clickable = true)
        scene.click(scene.action(switch))
        awaitLabel("Только чтение", clickable = true)
        scene.click(scene.action("Только чтение"))
        awaitLabel("Сохранённых обсуждений пока нет.")
        capture("offline-threads")
        press(Key.Escape)
        press(Key.Escape)
    }

    private suspend fun RenderSession.readAndSaveThread(state: DesktopState, threads: CommentSnapshotStorage): String {
        state.open(3)
        state.awaitLoaded()
        val title = checkNotNull(state.details).info.title
        openTitleMaterials()
        scene.click(scene.action("Все обсуждения"))
        awaitLabel("Ответы · 1")
        scene.assertAbsent("Сохранённые обсуждения")
        scene.click(scene.action("Ответы · 1"))
        awaitLabel("Показать спойлер")
        scene.assertAbsent("Сохранённые обсуждения")
        capture("live-thread")
        withTimeout(5_000) { while (threads.list().isEmpty()) { delay(5); settle() } }
        assertEquals(title, threads.list().single().animeTitle)
        press(Key.Escape)
        assertEquals(3L, state.selected)
        assertEquals(DesktopPanel.Comments, state.panel)
        scene.focused("Ответы · 1")
        press(Key.Escape)
        assertNull(state.panel)
        scene.focused("Все обсуждения")
        press(Key.Escape)
        scene.focused("Материалы")
        press(Key.Escape)
        return title
    }

    private suspend fun RenderSession.revealSpoilerInSavedCopy(title: String) {
        scene.click(scene.action("Настройки"))
        settle()
        goToSettingsSection("Сохранённые обсуждения")
        awaitLabel("Только чтение", clickable = true)
        scene.click(scene.action("Только чтение"))
        withTimeout(5_000) {
            while (scene.semanticsOwners.last().rootSemanticsNode.descendants().none {
                title in it.labels() && it.isEnabledAction() && !it.boundsInRoot.isEmpty
            }) {
                delay(5)
                settle()
            }
        }
        scene.click(scene.collectionTitle(title))
        awaitLabel("Показать спойлер", clickable = true)
        val spoiler = "Последний паром вернётся в город."
        scene.assertAbsent(spoiler)
        scene.click(scene.action("Показать спойлер"))
        awaitLabel(spoiler)
        press(Key.Escape)
        press(Key.Escape)
    }
}
