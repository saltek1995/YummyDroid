package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.FeedSection
import me.yummydroid.app.PersonalFeedPreferences
import me.yummydroid.app.PersonalFeedStorage
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AnimeCollectionSummary
import me.yummydroid.app.data.CollectionConflictException
import me.yummydroid.app.data.CollectionDraft
import me.yummydroid.app.data.CollectionEntry
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.ViewedCollection
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w412dp-h900dp-mdpi")
class CollectionEditTest {
    @get:Rule val compose = createComposeRule()
    private val initial = CollectionDraft(
        title = "Films", description = "[b]First[/b]", language = null, unknownLanguage = "ja",
        isPublic = null, entries = listOf(CollectionEntry(13, "Winter")),
    )
    private val remote = initial.copy(
        description = "[i]New[/i]\n  indented", language = ContentLanguage.Ukrainian, unknownLanguage = null,
        isPublic = true, entries = listOf(CollectionEntry(19, "Autumn"), CollectionEntry(13, "Winter")),
    )
    private var current = viewed(initial)
    private val writes = mutableListOf<Pair<ViewedCollection, CollectionDraft>>()
    private val counts = mutableListOf<Int>()

    @Test
    fun feedReopensItsCollectionAfterRecreationButClosesOnAccountChange() {
        val storage = PersonalFeedStorage(RuntimeEnvironment.getApplication())
        storage.save(null, PersonalFeedPreferences(hidden = FeedSection.entries.toSet() - FeedSection.Collections))
        var state by mutableStateOf(YummyDroidUiState())
        lateinit var open: MutableState<Boolean>
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val repository = remember {
                YummyAnimeRepository(api = profileNavigationApi { request ->
                    when (request.url.encodedPath) {
                        "/collection" -> """[{"id":7,"title":"Films"}]"""
                        "/collection/7" -> """{"id":7,"title":"Films","public":true,"animes":[]}"""
                        else -> error("Unexpected request")
                    }
                })
            }
            open = rememberPersonalFeedOpen(state)
            CompositionLocalProvider(
                LocalCommunity provides remember { CommunityContext(repository, null) { _, _ -> } },
                LocalPersonalFeedOpen provides open,
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    PersonalFeedHost(
                        state, remember { noOpActions(repository = repository) },
                        remember { YummyDroidAppModalState() }, blocked = false,
                    )
                }
            }
        }
        compose.runOnIdle { open.value = true }
        fun awaitText(text: String) {
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            }
        }
        awaitText("Films")
        compose.onNodeWithText("Anime (0)").assertDoesNotExist()
        tap("Films")
        val empty = "No anime in this collection yet"
        awaitText(empty)
        restoration.emulateSavedInstanceStateRestore()
        awaitText(empty)
        compose.runOnIdle { state = state.copy(auth = AuthUiState(profile = UserProfile(42, "Me", ""))) }
        compose.onNodeWithText(empty).assertDoesNotExist()
        compose.runOnIdle { assertFalse(open.value) }
    }

    @Test
    fun restoredTitleSurvivesIncompleteDetailsAndKeepsCurrentSourcePrivacyLanguageAndMembership() {
        val restoration = show()
        editTitle()
        current = viewed(remote).copy(editable = null)
        restoration.emulateSavedInstanceStateRestore()
        field("My films").assertExists()
        compose.onNodeWithText("Save").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit collection").assertDoesNotExist()
        current = viewed(remote)
        tap("Refresh")
        field(remote.description).assertExists()
        tap("Save")
        compose.runOnIdle {
            assertEquals(viewed(remote) to remote.copy(title = "My films"), writes.single())
        }
    }

    @Test
    fun conflictingRestoreKeepsTheDraftUntilTheUserChoosesToReloadOrDiscard() {
        val restoration = show()
        editTitle()
        current = viewed(remote.copy(title = "Their films"))
        restoration.emulateSavedInstanceStateRestore()
        field("My films").assertExists()
        compose.onNodeWithText("Save").assertDoesNotExist()
        tap("Review changes")
        tap("Discard my edits")
        field("Their films").assertExists()
        compose.onNodeWithText("Save").assertHasNoClickAction()
        field("Their films").performTextReplacement("One last edit")
        tap("Cancel")
        compose.onNodeWithText("Discard your unsaved changes?").assertExists()
        tap("Discard")
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertTrue(writes.isEmpty())
    }

    @Test
    fun writeConflictRequiresReviewAndAnotherSaveUsingTheLatestBaseline() {
        show()
        editTitle()
        val latest = remote.copy(title = "Their films")
        current = viewed(latest)
        tap("Save")
        tap("Review changes")
        tap("Keep my edits")
        field("My films").assertExists()
        field(remote.description).assertExists()
        compose.runOnIdle { assertEquals(1, writes.size) }
        tap("Save")
        compose.runOnIdle {
            assertEquals(2, writes.size)
            assertEquals(viewed(latest) to latest.copy(title = "My films"), writes.last())
        }
    }

    @Test
    fun membershipConflictShowsTheNewTitlesBeforeReplacingTheList() {
        val restoration = show()
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNodeWithContentDescription("Remove “Winter” from this collection").performClick()
        current = viewed(remote)
        restoration.emulateSavedInstanceStateRestore()
        tap("Review changes")
        compose.onNodeWithText("1. Autumn (#19)").assertExists()
        compose.onNodeWithText("2. Winter (#13)").assertExists()
        tap("Keep my edits")
        compose.runOnIdle { assertTrue(writes.isEmpty()) }
        tap("Save")
        compose.runOnIdle {
            assertEquals(viewed(remote) to remote.copy(entries = emptyList()), writes.single())
            assertEquals(listOf(1, 2, 0), counts)
        }
    }

    @Test
    fun addFromTitleNeverReplacesANewerOrIncompleteMembershipList() {
        val add = "Add this anime to the collection"
        show(animeId = 21)
        current = viewed(remote).copy(editable = null)
        tap(add)
        compose.onNodeWithText(add).assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete collection").assertDoesNotExist()
        current = viewed(remote)
        tap("Refresh")
        compose.onNodeWithText(add).assertExists()
        val latest = remote.withEntry(CollectionEntry(23, "Spring"))
        current = viewed(latest)
        tap(add)
        compose.onNodeWithText("This collection changed. Check the updated list before trying again.").assertExists()
        compose.runOnIdle { assertEquals(2, writes.size) }
        tap(add)
        compose.runOnIdle {
            assertEquals(viewed(latest) to latest.withEntry(CollectionEntry(21, "#21")), writes.last())
        }
        compose.onNodeWithText(add).assertDoesNotExist()
    }

    private fun editTitle() {
        compose.onNodeWithContentDescription("Edit collection").performClick()
        field("Films").performTextReplacement("My films")
    }

    private fun field(value: String) = compose.onNode(hasSetTextAction() and hasText(value))
    private fun tap(text: String) = compose.onNodeWithText(text).performClick()

    private fun show(animeId: Long? = null): StateRestorationTester {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    CollectionDialog(
                        id = 7, initialTitle = "Films", repository = remember {
                            YummyAnimeRepository(api = profileNavigationApi { error("Unexpected request") })
                        },
                        viewerId = 42, onVoted = {}, onChanged = {}, onOpenAnime = {}, animeId = animeId,
                        onCountLoaded = { counts += it },
                        load = { current },
                        save = { original, draft ->
                            writes += original to draft
                            if (original != current) throw CollectionConflictException(current)
                            current = viewed(draft)
                            current.summary.id
                        },
                        onDismiss = {},
                    )
                }
            }
        }
        return restoration
    }

    private fun viewed(draft: CollectionDraft) = ViewedCollection(
        summary = AnimeCollectionSummary(
            id = 7, title = draft.title, description = "", ownerName = "Me", ownerId = 42, posterUrl = "",
            animeCount = draft.entries.size, views = 0, likes = 0, dislikes = 0, createdAtSeconds = 0,
        ),
        viewerId = 42, editable = draft,
    )
}
