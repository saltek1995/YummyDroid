package me.yummydroid.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import me.yummydroid.app.data.ApiHttpException
import me.yummydroid.app.data.CommunityUser
import me.yummydroid.app.data.FriendList
import me.yummydroid.app.data.PublicTitleLists
import me.yummydroid.app.data.UserWatchStat
import me.yummydroid.app.data.WatchStatGroup
import org.junit.Test
import org.robolectric.annotation.Config

@Config(qualifiers = "w480dp-h900dp-mdpi")
class PeopleNavigationInteractionTest : RobolectricComposeFixture() {
    private val author = CommunityUser(
        id = 7, nickname = "Mika", avatarUrl = "", about = "", banned = false, lastOnline = 0,
        registered = 0, daysOnline = null, watchSeconds = null, recentEpisodes = null,
    )

    @Test
    fun guestOpensTheAuthorsFavoritesAndReturnsToTheProfileIfTheLibraryBecomesUnavailable() {
        val navigation = PeopleNavigation(null, author.id)
        val profile = navigation.page
        val api = profileNavigationApi { request ->
            check(request.url.encodedPath == "/users/7/lists")
            check(request.header("Authorization") == null)
            """[{"anime_id":13,"user":{"list":{"list":{"id":1},"is_fav":true}}}]"""
        }
        val opened = mutableListOf<Pair<Long, List<Long>>>()
        val library = PeopleLibrary(
            PublicTitleLists(api, null), onAnime = { error("Unexpected title") },
            openList = { owner, titles -> opened += owner to titles.ids },
            openLibrary = { error("Guest opened a personal library") },
        )
        val available = mutableStateOf(true)
        show(navigation, library = { library.takeIf { available.value } })
        compose.onNodeWithText(author.nickname).assertIsDisplayed()
        compose.onNodeWithText("Message").assertDoesNotExist()
        compose.onNodeWithText("Add friend").assertDoesNotExist()
        compose.onNodeWithText("Anime lists").performClick()
        awaitDisplayedText("Total anime · 1")
        compose.onNodeWithText("Favorites").performClick()
        compose.runOnIdle {
            assertEquals(listOf(author.id to listOf(13L)), opened)
            available.value = false
        }
        compose.onNodeWithText(author.nickname).assertIsDisplayed()
        compose.onNodeWithText("Anime lists").assertDoesNotExist()
        compose.onNodeWithText("Friends").assertIsDisplayed()
        compose.runOnIdle {
            assertSame(profile, navigation.page)
            assertFalse(navigation.hasParent)
        }
    }

    @Test
    fun restrictedFriendsShowNoRetryOrPrivateListPickerAndBackReturnsToTheAuthor() {
        val navigation = PeopleNavigation(null, author.id)
        val profile = navigation.page
        show(navigation, friends = { owner, group ->
            assertEquals(author.id, owner)
            assertEquals(FriendList.Friends, group)
            throw ApiHttpException(403, "Restricted")
        })
        compose.onNodeWithText("Friends").performClick()
        compose.onNodeWithText("Friends · Mika").assertIsDisplayed()
        compose.onNodeWithText("This section is unavailable to you").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.onNodeWithContentDescription("Choose list").assertDoesNotExist()
        compose.runOnIdle { pressDialogBack() }
        compose.onNodeWithText(author.nickname).assertIsDisplayed()
        compose.runOnIdle { assertSame(profile, navigation.page) }
    }

    @Test
    fun acceptingARequestRefreshesTheDirectoryOnlyAfterAConfirmedWrite() {
        val navigation = PeopleNavigation(42, null)
        val directory = navigation.page as PeopleRoute.Friends
        directory.list = FriendList.Requests
        var relation = FriendList.Requests
        var directoryReads = 0
        val reads = mutableListOf<FriendList>()
        val writes = mutableListOf<Triple<Long, Long, Boolean>>()
        show(
            navigation, viewer = 42,
            friends = { owner, group ->
                assertEquals(42L, owner)
                assertEquals(FriendList.Requests, group)
                directoryReads++
                if (relation == FriendList.Requests) listOf(author) else emptyList()
            },
            friendship = { viewer, person ->
                assertEquals(42L to author.id, viewer to person)
                reads += relation
                relation
            },
            update = { viewer, person, add ->
                writes += Triple(viewer, person, add)
                if (writes.size == 1) throw IOException("Lost response")
                relation = FriendList.Friends
            },
        )
        compose.onNodeWithText(author.nickname).performClick()
        compose.onNodeWithText("Accept request").performClick()
        compose.onNodeWithText("Could not confirm the change").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(Triple(42L, author.id, true)), writes)
            assertEquals(listOf(author), directory.page?.users)
            assertEquals(author.id, directory.selectedId)
        }
        compose.onNodeWithText("Accept request").performClick()
        compose.onNodeWithText("Remove friend").assertIsDisplayed()
        compose.onNodeWithText("Could not confirm the change").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(List(2) { Triple(42L, author.id, true) }, writes)
            assertEquals(listOf(FriendList.Requests, FriendList.Requests, FriendList.Friends), reads)
            assertNull(directory.page)
            assertNull(directory.selectedId)
            pressDialogBack()
        }
        compose.onNodeWithText("Requests").assertIsDisplayed()
        compose.onNodeWithText("This list is empty").assertIsDisplayed()
        compose.onNodeWithText(author.nickname).assertDoesNotExist()
        compose.runOnIdle {
            assertSame(directory, navigation.page)
            assertEquals(2, directoryReads)
        }
    }

    @Test
    fun standaloneStatsCancelTheOldTabAndOnlyOfferRetryForATemporaryFailure() {
        val navigation = PeopleNavigation(null, null)
        val search = navigation.page
        navigation.open(PeopleRoute.Stats(author.id))
        var cancelled = false
        var formats = 0
        show(navigation, stats = { owner, group ->
            assertEquals(author.id, owner)
            when (group) {
                WatchStatGroup.Genres -> try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
                WatchStatGroup.Ratings -> null
                WatchStatGroup.Formats -> {
                    if (++formats == 1) throw IOException("Interrupted")
                    listOf(UserWatchStat("OVA", 7200))
                }
                WatchStatGroup.ListTimes -> error("Unexpected tab")
            }
        })
        compose.onNodeWithText("Genres").assertIsSelected()
        compose.onNodeWithText("Ratings").performClick()
        compose.onNodeWithText("These statistics are unavailable").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.runOnIdle { assertTrue(cancelled) }
        compose.onNodeWithText("Formats").performClick()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("OVA").assertIsDisplayed()
        compose.onNodeWithText("Formats").assertIsSelected()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(2, formats)
            pressDialogBack()
        }
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.runOnIdle { assertSame(search, navigation.page) }
    }

    private fun show(
        navigation: PeopleNavigation,
        viewer: Long? = null,
        library: () -> PeopleLibrary? = { null },
        friends: suspend (Long, FriendList) -> List<CommunityUser> = { _, _ -> error("Unexpected directory") },
        friendship: suspend (Long, Long) -> FriendList? = { _, _ -> error("Unexpected relationship") },
        update: suspend (Long, Long, Boolean) -> Unit = { _, _, _ -> error("Unexpected write") },
        stats: suspend (Long, WatchStatGroup) -> List<UserWatchStat>? = { _, _ -> error("Unexpected stats") },
    ) {
        val source = PeopleSource(
            viewer = viewer, search = { _, _ -> error("Unexpected search") }, friends = friends,
            profile = { id ->
                assertEquals(author.id, id)
                author
            },
            stats = stats, friendship = friendship, updateFriendship = update,
        )
        setEnglishContent {
            PeopleDialog(
                source, navigation, onDismiss = { error("Dismissed the parent") },
                onMessage = { error("Unexpected message") },
                work = { _, _ -> UserWorkActions(null, {}, {}) }, library = library(),
            )
        }
    }
}
