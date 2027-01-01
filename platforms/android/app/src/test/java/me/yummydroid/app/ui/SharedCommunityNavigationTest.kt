package me.yummydroid.app.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AnimeCollectionSummary
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.Blogger
import me.yummydroid.app.data.BloggerPage
import me.yummydroid.app.data.BloggerVideo
import me.yummydroid.app.data.CollectionDraft
import me.yummydroid.app.data.CollectionEntry
import me.yummydroid.app.data.CommentSnapshotStorage
import me.yummydroid.app.data.CommentThreadSnapshot
import me.yummydroid.app.data.ViewedCollection
import me.yummydroid.app.hostAnime
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.robolectric.annotation.Config

@Config(qualifiers = "w412dp-h900dp-port-mdpi")
class SharedCommunityNavigationTest : RobolectricComposeFixture() {
    @get:Rule val folder = TemporaryFolder()
    private val summary = AnimeCollectionSummary(
        id = 27, title = "River films", description = "", ownerName = "Iris", ownerId = 42,
        posterUrl = "", animeCount = 0, views = 8, likes = 2, dislikes = null, createdAtSeconds = 0,
    )
    private val events = mutableListOf<String>()

    @Test
    fun guestCanRecoverFromAFailedCollectionAndThenAMissingTitleList() {
        val requests = mutableListOf<Long>()
        val partial = summary.copy(animeCount = 1)
        showCollection { id ->
            requests += id
            when (requests.size) {
                1 -> throw IOException("offline")
                2 -> ViewedCollection(partial)
                else -> ViewedCollection(partial.copy(animes = listOf(hostAnime(71))))
            }
        }
        click("Retry")
        awaitDisplayedText("Iris")
        compose.onNodeWithText("No anime in this collection yet").assertDoesNotExist()
        click("Retry")
        awaitDisplayedText("Anime 71")
        compose.onNodeWithContentDescription("Edit collection").assertDoesNotExist()
        compose.onNodeWithText("Likes · 2").assertHasNoClickAction()
        click("Anime 71")
        compose.runOnIdle {
            assertEquals(listOf(27L, 27L, 27L), requests)
            assertEquals(listOf("title 71"), events)
        }
    }

    @Test
    fun confirmedVoteSurvivesCancellingAndRetryingDeletion() {
        val owner = ViewedCollection(summary, 42, editable = CollectionDraft(title = summary.title, language = null))
        val deleted = mutableListOf<ViewedCollection>()
        showCollection(
            viewer = 42,
            delete = {
                deleted += it
                if (deleted.size == 1) throw IOException("offline")
            },
            load = { owner },
        )
        click("Likes · 2")
        awaitDisplayedText("Likes · 3")
        val remove = compose.onNodeWithContentDescription("Delete collection")
        remove.performClick()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.runOnIdle { pressDialogBack() }
        compose.onNode(isDialog()).assertDoesNotExist()
        assertTrue(deleted.isEmpty())
        remove.performClick()
        click("Delete")
        awaitDisplayedText("Could not save your changes. Please try again.")
        compose.onNodeWithText("Likes · 3").assertIsSelected()
        assertEquals(listOf("likes 3"), events)
        remove.performClick()
        click("Delete")
        compose.runOnIdle {
            assertEquals(listOf(1, 1), deleted.map { it.vote })
            assertEquals(listOf("likes 3", "changed", "dismissed"), events)
        }
    }

    @Test
    fun pickerRefusesToAddATitleWhenTheCollectionBelongsToAnotherViewer() {
        showCollection(viewer = 7, adding = CollectionEntry(71, "Anime 71")) { ViewedCollection(summary, 7) }
        awaitDisplayedText("You cannot add anime to this collection.")
        compose.onNodeWithText("Add").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete collection").assertDoesNotExist()
        compose.runOnIdle { pressDialogBack() }
        compose.runOnIdle { assertEquals(listOf("dismissed"), events) }
    }

    private fun showCollection(
        viewer: Long? = null,
        adding: CollectionEntry? = null,
        delete: suspend (ViewedCollection) -> Unit = { error("Unexpected delete") },
        load: suspend (Long) -> ViewedCollection,
    ) {
        val selected = ClientSelectedCollection(summary.id)
        val source = ClientCollectionSource(
            viewer = viewer, feed = { _, _ -> error("Unexpected feed") }, load = load,
            save = { _, _ -> error("Unexpected edit") }, delete = delete,
            vote = { viewed, _, _ ->
                CollectionVoting(viewed) { action ->
                    viewed.copy(summary = viewed.summary.copy(likes = 3), vote = viewed.nextVote(action))
                }
            },
            lookup = CollectionLookup { error("Unexpected search") }, loadTitle = { error("Unexpected lookup") },
        )
        setEnglishContent(LocalImageNetworkAllowed provides false) {
            ClientCollectionDetail(
                selected, source, initialTitle = "", adding = adding, inPicker = adding != null,
                onVoted = { events += "likes ${it.likes}" }, onChanged = { events += "changed" },
                onOpenAnime = { events += "title $it" }, onDismiss = { events += "dismissed" },
            )
        }
    }

    @Test
    fun guestRetriesTheSamePageAndReturnsFromAVideoWithoutReloadingItsAuthor() {
        val pages = CopyOnWriteArrayList<Int>()
        val clip = BloggerVideo(
            7, "Sketchbook", "Art", "In the studio", "android.resource://android/drawable/ic_menu_gallery",
            "Unknown", null, false, 0, 40,
        )
        val back = showBloggers(videos = listOf(clip)) { offset ->
            pages += offset
            when (pages.size) {
                1 -> throw IOException("offline")
                2 -> BloggerPage(emptyList(), 20)
                else -> BloggerPage(listOf(creator), null)
            }
        }
        awaitDisplayedText("Could not load the list. Try again.")
        click("Retry")
        click("Load more")
        click(creator.name)
        awaitDisplayedText(clip.title)
        compose.onNodeWithText("Subscribe").assertDoesNotExist()
        click(clip.title)
        awaitDisplayedText("No supported watch link is available for this video.")
        compose.runOnIdle { back.onBackPressed() }
        compose.onNodeWithText(clip.title).assertHasClickAction()
        compose.runOnIdle { back.onBackPressed() }
        compose.onNodeWithText(creator.name).assertHasClickAction()
        assertEquals(listOf(0, 0, 20), pages.toList())
        assertTrue(events.isEmpty())
        compose.runOnIdle { back.onBackPressed() }
        compose.runOnIdle { assertEquals(listOf("dismissed"), events) }
    }

    @Test
    fun failedSubscriptionLeavesTheSameActionAndRetryUpdatesTheCount() {
        val attempts = mutableListOf<Pair<Long, Boolean>>()
        showBloggers(subscribe = { id, choice ->
            attempts += id to choice
            if (attempts.size == 1) throw IOException("offline")
            9L
        }) { BloggerPage(listOf(creator), null) }
        click(creator.name)
        click("Subscribe")
        awaitDisplayedText("Could not change your subscription. Try again.")
        compose.onNodeWithText("8 subscribers", substring = true).assertIsDisplayed()
        click("Subscribe")
        awaitDisplayedText("Unsubscribe")
        compose.onNodeWithText("9 subscribers", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Could not change your subscription. Try again.").assertDoesNotExist()
        assertEquals(listOf(creator.id to true, creator.id to true), attempts)
    }

    private val creator = Blogger(31, "Mira", "Studio diary", "", 1, 8, false)

    private fun showBloggers(
        videos: List<BloggerVideo> = emptyList(),
        subscribe: (suspend (Long, Boolean) -> Long)? = null,
        catalog: suspend (Int) -> BloggerPage<Blogger>,
    ): OnBackPressedDispatcher {
        val state = BloggerState(
            animeId = null, bloggers = catalog, subscribe = subscribe,
            authorVideos = { id, offset ->
                assertEquals(creator.id to 0, id to offset)
                BloggerPage(videos, null)
            },
            animeVideos = { _, _ -> error("Unexpected title request") },
        )
        lateinit var back: OnBackPressedDispatcher
        setEnglishContent(LocalImageNetworkAllowed provides false) {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            BloggerScreen(state, { events += "dismissed" }, { error("Unexpected browser") }) { _, _ -> null }
        }
        return back
    }

    @Test
    fun guestCanRetryTurningOnOfflineCopiesWhenStorageBecomesWritable() {
        val blocked = folder.newFile("preferences")
        val storage = CommentSnapshotStorage(folder.newFolder("threads"), blocked, null)
        setEnglishContent { SavedThreadsBrowser(storage, null, animeId = 11) { events += "dismissed" } }
        click("Save discussions I open")
        awaitDisplayedText("Could not turn on discussion saving.")
        assertNull(runBlocking { storage.recordingGeneration() })
        assertTrue(blocked.delete())
        click("Retry")
        awaitDisplayedText("No saved discussions yet.")
        assertTrue(runBlocking { storage.recordingGeneration() != null })
        compose.runOnIdle { pressDialogBack() }
        compose.runOnIdle { assertEquals(listOf("dismissed"), events) }
    }

    @Test
    fun disablingSavedDiscussionsStaysOffWhenTheLastCacheEntryCannotBeRemoved() {
        val cache = folder.newFolder("threads")
        val storage = CommentSnapshotStorage(cache, folder.newFolder("preferences"), null)
        val root = AnimeComment(12, 4, "Mira", "", "Archived comment", 1, 0, 0, 0)
        val thread = CommentThreadSnapshot(11, "Archive", root, emptyList())
        val generation = runBlocking { checkNotNull(storage.setEnabled(true)) }
        assertTrue(runBlocking { storage.save(generation, thread) })
        // A nonempty directory cannot be unlinked, even on hosts that ignore read-only attributes.
        val blocked = folder.newFolder("threads", "guest-blocked")
        val item = blocked.resolve("remaining").apply { writeText("fixture") }
        setEnglishContent { SavedThreadSettings(storage, profileId = null) }
        awaitDisplayedText("Clear saved discussions")
        val saving = compose.onNodeWithText("Save discussions I open")
        saving.assertIsOn().performClick()
        click("Turn off and delete")
        awaitDisplayedText("Could not delete all saved discussions.")
        runBlocking {
            assertNull(storage.recordingGeneration())
            assertTrue(storage.list().isEmpty())
            assertFalse(storage.save(generation, thread))
        }
        saving.assertIsOff()
        assertTrue(item.delete())
        click("Retry")
        compose.waitUntil(5_000) { !blocked.exists() }
        compose.waitForIdle()
        compose.onNodeWithText("Could not delete all saved discussions.").assertDoesNotExist()
        saving.assertIsOff()
        assertNull(runBlocking { storage.recordingGeneration() })
    }

    private fun click(text: String) {
        awaitText(text)
        compose.onNodeWithText(text).performClick()
    }
}
