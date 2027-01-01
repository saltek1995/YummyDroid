package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import me.yummydroid.app.R
import me.yummydroid.app.data.CommunityUser
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.FriendList

class DesktopFriendshipPresentationTest {
    @Test
    fun acceptingAnIncomingRequestLocksBothActionsUntilTheRelationshipReloads() {
        val pending = CompletableDeferred<Unit>()
        val profile = Relationship(FriendList.Requests)
        profile.update = {
            pending.await()
            profile.status = FriendList.Friends
        }
        withSettingsWindow({ profile.Rows() }) {
            assertTrue(shows(R.string.people_incoming))
            val accept = checkNotNull(action(R.string.people_accept).config[SemanticsActions.OnClick].action)
            assertTrue(accept())
            assertTrue(accept())
            settle()
            assertEquals(listOf(true), profile.writes)
            assertTrue(disabled(R.string.people_accept))
            assertTrue(disabled(R.string.people_decline))
            assertEquals(1, profile.reads)

            pending.complete(Unit)
            settle()
            assertEquals(2, profile.reads)
            assertTrue(shows(R.string.people_already_friends))
            assertFalse(shows(R.string.people_accept))
        }
    }

    @Test
    fun losingTheResponseRefreshesTheStatusWithoutResendingTheRequest() {
        val profile = Relationship(null)
        profile.update = {
            profile.status = FriendList.SentRequests
            throw IOException("Lost response")
        }
        withSettingsWindow({ profile.Rows() }) {
            activate(R.string.people_add)
            assertEquals(listOf(true), profile.writes)
            assertEquals(2, profile.reads)
            assertTrue(shows(R.string.people_update_failed))
            assertTrue(shows(R.string.people_outgoing))
            assertFalse(shows(R.string.people_add))
        }
    }

    @Test
    fun cancellationReleasesTheActionWithoutShowingAnErrorOrStartingAnotherRead() {
        val profile = Relationship(null)
        profile.update = { throw CancellationException("Left the profile") }
        withSettingsWindow({ profile.Rows() }) {
            activate(R.string.people_add)
            assertEquals(listOf(true), profile.writes)
            assertEquals(1, profile.reads)
            assertFalse(shows(R.string.people_update_failed))
            assertTrue(shows(R.string.people_add))
            assertFalse(disabled(R.string.people_add))
        }
    }

    @Test
    fun blockedFollowerRetainsTheRelationshipLabelWithoutAnAddAction() {
        val profile = Relationship(FriendList.Followers, banned = true)
        withSettingsWindow({ profile.Rows() }) {
            assertTrue(shows(R.string.people_follows_you))
            assertFalse(shows(R.string.people_add))
            assertTrue(profile.writes.isEmpty())
        }
    }

    @Test
    fun cancellingAChangeKeepsTheRelationshipAndNamesTheCorrectPerson() {
        val prompts = listOf(
            Triple(FriendList.Friends, R.string.people_remove, R.string.people_remove_prompt),
            Triple(FriendList.Requests, R.string.people_decline, R.string.people_decline_prompt),
            Triple(FriendList.SentRequests, R.string.people_cancel_request, R.string.people_cancel_request_prompt),
            Triple(FriendList.Following, R.string.people_unfollow, R.string.people_unfollow_prompt),
        )
        for ((status, action, prompt) in prompts) {
            val profile = Relationship(status)
            withSettingsWindow({ profile.Rows() }) {
                activate(action)
                val message = desktopText(ContentLanguage.Russian, prompt, profile.user.nickname)
                assertTrue(shows(message), message)
                activate(R.string.ui_cancel)
                assertFalse(shows(message))
                assertTrue(shows(action))
                assertTrue(profile.writes.isEmpty())
                assertEquals(1, profile.reads)
            }
        }
    }

    @Test
    fun removingAFriendRequiresConfirmationAndRefreshesTheAvailableActions() {
        val profile = Relationship(FriendList.Friends)
        profile.update = { profile.status = null }
        withSettingsWindow({ profile.Rows() }) {
            val rowId = action(R.string.people_remove).id
            activate(R.string.people_remove)
            assertTrue(profile.writes.isEmpty())
            val confirm = nodes().single {
                it.id != rowId && it.hasTestLabel(russianText(R.string.people_remove)) &&
                    SemanticsActions.OnClick in it.config
            }
            assertTrue(checkNotNull(confirm.config[SemanticsActions.OnClick].action).invoke())
            settle()
            assertEquals(listOf(false), profile.writes)
            assertEquals(2, profile.reads)
            assertTrue(shows(R.string.people_add))
            assertFalse(shows(R.string.people_remove))
        }
    }

    private class Relationship(var status: FriendList?, banned: Boolean = false) {
        val user = CommunityUser(
            id = 7, nickname = "Мика", avatarUrl = "", about = "", banned = banned, lastOnline = 0,
            registered = 0, daysOnline = null, watchSeconds = null, recentEpisodes = null,
        )
        var reads = 0
        val writes = mutableListOf<Boolean>()
        var update: suspend () -> Unit = {}

        @Composable
        fun Rows() {
            Column {
                FriendshipActions(
                    user = user,
                    load = {
                        reads++
                        status
                    },
                    update = { add ->
                        writes += add
                        update()
                    },
                )
            }
        }
    }
}
