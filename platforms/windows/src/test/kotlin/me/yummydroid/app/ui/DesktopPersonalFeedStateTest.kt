package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.FeedSection
import me.yummydroid.app.PersonalFeedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopPersonalFeedStateTest : DesktopRenderFixture() {
    @Test
    fun layoutAndStartupChoiceSurviveReopeningForOnlyTheirViewer() {
        val node = DesktopTestPreferences()
        val store = DesktopFeedStorage(node)
        val guest = PersonalFeedPreferences(hidden = setOf(FeedSection.Latest))
        val member = PersonalFeedPreferences(
            order = FeedSection.entries.reversed(),
            hidden = setOf(FeedSection.Upcoming, FeedSection.Schedule),
            onLaunch = true,
        )
        store.save(null, guest)
        store.save(42, member)
        val reopened = DesktopFeedStorage(node)
        assertEquals(guest, reopened.load(null))
        assertEquals(member, reopened.load(42))
        assertEquals(PersonalFeedPreferences(), reopened.load(7))
    }

    @Test
    fun guestLibraryHeadingOpensSignInAndEscapeReturnsToTheFeed() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.showOnly(FeedSection.Library)
        val feed = state.feed
        withScene(state, 960, 600) {
            val hint = "Войдите, чтобы увидеть свои списки"
            awaitLabel(hint, clickable = true)
            val heading = scene.action("Библиотека", hint, "Войти")
            assertTrue(SemanticsProperties.Heading in heading.config)
            scene.assertAbsent("Повторить")
            activate(hint)
            awaitLabel("Войти с телефона", clickable = true)
            assertEquals(DesktopPanel.Profile, state.panel)
            press(Key.Escape)
            awaitLabel(hint, clickable = true)
            assertNull(state.panel)
            assertSame(feed, state.feed)
            assertEquals(FeedSection.Library, feed.openedSection)
            scene.focused(hint)
        }
    }

    @Test
    fun retryAfterAnUnreadableGuestHistoryRestoresTheCardAndItsReturnFocus() = runBlocking(Dispatchers.Swing) {
        val directory = temporary.newFolder()
        val shelf = DesktopShelf(directory)
        val state = startWithCatalog(shelf = shelf)
        val anime = state.items.first()
        state.showOnly(FeedSection.History)
        withScene(state, 960, 600) {
            awaitLabel("История пуста")
            shelf.save(0, DesktopProgress(anime, 102, "2", "Студия|Ветер", 510_000, 1_400_000, 1))
            val file = directory.resolve("history-0.json")
            val intact = file.readText()
            file.writeText("{")
            state.refreshHistoryNow()
            awaitLabel("Не удалось загрузить раздел")
            scene.assertAbsent("История пуста")
            file.writeText(intact)
            activate("Повторить")
            awaitLabel(anime.title, clickable = true)
            assertNull(state.historyError)
            assertEquals(1, state.feed.revision)
            scene.assertAbsent("Повторить")
            activate(anime.title)
            awaitLabel("Серии", clickable = true)
            assertEquals(anime.id, state.selected)
            press(Key.Escape)
            awaitLabel(anime.title, clickable = true)
            assertEquals(FeedSection.History to anime.id, state.feed.opened)
            scene.focused(anime.title)
        }
    }

    @Test
    fun signedInLibraryPreviewLimitsTheCatalogToTheViewersTitles() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = true, library = true)
        state.showOnly(FeedSection.Library)
        withScene(state, 960, 600) {
            awaitLabel(titles.first(), clickable = true)
            scene.assertAbsent("Войдите, чтобы увидеть свои списки", titles[5])
            assertEquals((1L..5L).toList(), awaitRetainedIds(state.feed, FeedSection.Library).sorted())
        }
    }

    @Test
    fun guestFeedExcludesPrivateCollectionsAndReturnsToThePublicCard() = runBlocking(Dispatchers.Swing) {
        val state = startOffline(signedIn = false)
        state.showOnly(FeedSection.Collections)
        val title = fixtures.collections.publicTitle
        val feed = state.feed
        withScene(state, 960, 600) {
            awaitLabel(title, clickable = true)
            scene.assertAbsent(fixtures.collections.title)
            assertEquals(listOf(8L), awaitRetainedIds(feed, FeedSection.Collections))
            activate(title)
            awaitLabel(titles[1])
            scene.assertMainPage("Коллекция")
            assertEquals(FeedSection.Collections to 8L, feed.opened)
            press(Key.Escape)
            awaitLabel(title, clickable = true)
            assertSame(feed, state.feed)
            scene.assertAbsent(fixtures.collections.title)
            scene.focused(title)
        }
    }

    private fun DesktopState.showOnly(section: FeedSection) {
        preferences.feed.save(profile?.id, PersonalFeedPreferences(hidden = FeedSection.entries.toSet() - section))
        select(BrowseSection.Catalog, CatalogTarget.Feed)
    }

    // The grid can display a ready page one frame before the retention effect runs.
    private suspend fun RenderSession.awaitRetainedIds(feed: PersonalFeedSession, section: FeedSection) =
        withTimeout(5_000) {
            while (section !in feed.retained) {
                yield()
                settle()
            }
            feed.retained.getValue(section).map { it.id }
        }

    private fun RenderSession.activate(label: String) {
        assertTrue(scene.action(label).config[SemanticsActions.RequestFocus].action!!.invoke())
        settle()
        scene.focused(label)
        press(Key.Enter)
    }
}
