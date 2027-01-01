package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.R

class DesktopCommunityActionsTest {
    @Test
    fun retryKeepsTheVisibleRowsAndContinuesFromTheFailedOffset() {
        val offsets = CopyOnWriteArrayList<Int>()
        val nextPage = CompletableDeferred<CommunityBatch<Long>>()
        val feed = CommunityFeed<Long>({ it }) { offset ->
            offsets += offset
            when (offsets.size) {
                1 -> CommunityBatch(listOf(7L), 24)
                2 -> nextPage.await()
                3 -> CommunityBatch(listOf(7L, 8L), null)
                else -> throw AssertionError("Unexpected page at $offset")
            }
        }
        withSettingsWindow({
            Column(Modifier.desktopPageInset()) {
                DesktopListHeader { Text(caption("Публикации", " ", "Лена")) }
                CommunityList(feed, "Публикаций нет") { Text("Публикация $it") }
            }
        }) {
            renderUntil { shows(R.string.people_more) }
            assertTrue(shows("Публикации · Лена"))
            assertTrue(shows("Публикация 7"))
            activate(R.string.people_more)
            assertTrue(feed.loading)
            assertTrue(shows("Публикация 7"))
            assertFalse(shows(R.string.people_more))
            nextPage.completeExceptionally(IOException("Offline"))
            renderUntil { shows(R.string.ui_retry) }
            assertTrue(shows(R.string.desktop_community_load_failed))
            assertTrue(shows("Публикация 7"))
            assertFalse(shows("Публикаций нет"))

            focus(action(R.string.ui_retry))
            press(Key.Enter)
            renderUntil { shows("Публикация 8") }
            assertEquals(listOf(0, 24, 24), offsets.toList())
            assertEquals(1, nodes().count { it.hasTestLabel("Публикация 7") })
            assertFalse(shows(R.string.ui_retry))
            assertFalse(shows(R.string.people_more))
        }
    }

    @Test
    fun anEmptyPageOffersContinuationBeforeShowingTheFinalEmptyMessage() {
        val offsets = CopyOnWriteArrayList<Int>()
        val feed = CommunityFeed<Long>({ it }) { offset ->
            offsets += offset
            CommunityBatch(emptyList(), if (offset == 0) 24 else null)
        }
        withSettingsWindow({
            CommunityList(feed, "Пользователи не найдены", Modifier.communityTabEdge(null)) {
                error("Unexpected user")
            }
        }) {
            renderUntil { shows(R.string.people_more) }
            assertFalse(shows("Пользователи не найдены"))
            activate(R.string.people_more)
            renderUntil { shows("Пользователи не найдены") }
            assertEquals(listOf(0, 24), offsets.toList())
            assertFalse(shows(R.string.people_more))
            assertFalse(shows(R.string.ui_retry))
        }
    }

    @Test
    fun detailsRetryRestoresTheFooterAndReopeningUsesTheCachedArticle() {
        val attempts = AtomicInteger()
        val cached = mutableStateOf<String?>(null)
        val visible = mutableStateOf(true)
        val scroll = LazyListState()
        withSettingsWindow({
            if (visible.value) WithDialogScroll(scroll) {
                CommunityDetails(
                    load = {
                        if (attempts.incrementAndGet() == 1) throw IOException("Offline")
                        "Фестиваль"
                    },
                    cached = cached,
                    footer = { title -> Text("Обсуждение · $title") },
                ) { title ->
                    item { Text(title) }
                    items(40) { Text("Абзац $it") }
                }
            }
        }) {
            renderUntil { shows(R.string.ui_retry) }
            assertFalse(shows("Обсуждение · Фестиваль"))
            activate(R.string.ui_retry)
            renderUntil { shows("Обсуждение · Фестиваль") }
            assertEquals("Фестиваль", cached.value)
            assertTrue(shows("Фестиваль"))
            assertTrue(scroll.canScrollForward)
            visible.value = false
            settle()
            assertFalse(shows("Фестиваль"))
            visible.value = true
            settle()
            assertTrue(shows("Фестиваль"))
            assertTrue(shows("Обсуждение · Фестиваль"))
            assertEquals(2, attempts.get())
        }
    }

    private enum class CollectionTab { All, Mine }

    @Test
    fun theEmptyTabTakesKeyboardFocusAndArrowNavigationStopsAtEachEdge() {
        val changes = mutableListOf<CollectionTab>()
        var tab = CollectionTab.All
        fun step(direction: Int) = tab.stepCommunityTab(direction) {
            changes += it
            tab = it
        }
        withSettingsWindow({
            Column {
                Text("Коллекции", Modifier.communityTabPlaceholder(false))
                Text("Список пуст", Modifier.communityTabEdge(::step).communityTabPlaceholder(true))
            }
        }) {
            assertFalse(step(0))
            assertFalse(step(2))
            val target = nodes().single { SemanticsActions.RequestFocus in it.config }
            focus(target)
            press(Key.DirectionLeft)
            assertTrue(changes.isEmpty())
            press(Key.DirectionRight)
            press(Key.DirectionRight)
            assertEquals(listOf(CollectionTab.Mine), changes)
            press(Key.DirectionLeft)
            assertEquals(listOf(CollectionTab.Mine, CollectionTab.All), changes)
        }
    }

    private suspend fun SettingsTestWindow.renderUntil(ready: () -> Boolean) {
        withTimeout(5_000) {
            while (!ready()) settle()
        }
    }
}
