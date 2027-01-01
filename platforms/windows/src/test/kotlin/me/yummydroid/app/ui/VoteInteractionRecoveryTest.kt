package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeCollectionSummary
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.CommunityVoteState
import me.yummydroid.app.data.CommunityVotes
import me.yummydroid.app.data.ReadingVotes
import me.yummydroid.app.data.ViewedCollection
import me.yummydroid.app.data.VoteKind
import me.yummydroid.app.data.VoteTarget
import me.yummydroid.app.data.submitVote
import okhttp3.Request
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class VoteInteractionRecoveryTest {
    @get:Rule val temporary = TemporaryFolder()
    private var online = false

    private fun queue(reply: (Request) -> String) = CommunityVotes(
        offlineCommunityApi(reply), temporary.newFolder(), token = { "session-$it" },
        isNetworkAvailable = { online },
    )

    @Test
    fun hiddenCommentReceivesItsReplayOnReturnAndRejectionKeepsTheConfirmedCounts() {
        val original = AnimeComment(7, 3, "Аня", "", "Комментарий", 123, 8, 2, 1)
        val target = VoteTarget(VoteKind.Comment, original.id)
        val row = mutableStateOf(original)
        val confirmations = mutableListOf<ReadingVotes>()
        var accepted = true
        val votes = queue {
            if (accepted) """{"success":true,"likes":9,"dislikes":2}"""
            else """{"success":false,"likes":0,"dislikes":0}"""
        }
        lateinit var shown: AnimeComment
        withSettingsWindow({
            val state = votes.state.collectAsState()
            val status = remember { ClientVoteStatus(42, state) }
            val comment = status.comment(row.value) { confirmations += it }
            SideEffect { shown = comment }
        }) {
            assertSame(original, shown)
            assertNull(votes.submit(42, target, 1))
            settle()
            assertEquals(original.copy(vote = 1), shown)
            assertAnnouncement(R.string.vote_pending)
            row.value = original.copy(id = 8, text = "Другой комментарий")
            settle()
            assertFalse(shows(R.string.vote_pending))
            online = true
            votes.flush(42)
            settle()
            assertSame(row.value, shown)
            assertTrue(confirmations.isEmpty())

            row.value = original
            settle()
            val confirmed = original.copy(vote = 1, likes = 9)
            assertEquals(confirmed, shown)
            assertEquals(listOf(ReadingVotes(9, 2, 1)), confirmations)
            online = false
            assertNull(votes.submit(42, target, -1))
            settle()
            assertEquals(confirmed.copy(vote = -1), shown)
            assertAnnouncement(R.string.vote_pending)
            accepted = false
            online = true
            votes.flush(42)
            settle()
            assertFalse(shows(R.string.vote_pending))
            assertAnnouncement(R.string.vote_rejected)
            assertEquals(confirmed, shown)
            assertEquals(1, confirmations.size)

            row.value = original.copy(vote = -1, likes = 12, dislikes = 4)
            settle()
            assertSame(row.value, shown)
            assertEquals(1, confirmations.size)
            votes.restore(43)
            settle()
            assertFalse(shows(R.string.vote_rejected))
        }
    }

    @Test
    fun collectionTogglesUseTheDisplayedChoiceAndOnlyReplaysNotifyTheOwner() {
        val summary = AnimeCollectionSummary(9, "Весна", "Описание", "Лена", "", null, 47, 8, 1, 123)
        val original = ViewedCollection(summary, viewerId = 42)
        val target = VoteTarget(VoteKind.Collection, summary.id)
        val confirmations = mutableListOf<ViewedCollection>()
        val votes = queue { request ->
            when (request.method) {
                "PUT" -> """{"likes":8,"dislikes":2}"""
                "DELETE" -> """{"likes":10,"dislikes":1}"""
                else -> error(request.method)
            }
        }
        lateinit var voting: CollectionVoting
        withSettingsWindow({
            val state = votes.state.collectAsState()
            val status = remember { ClientVoteStatus(42, state) }
            val controls = status.collection(original, target, { confirmations += it }) { shown, action ->
                shown.submitVote(42, action) { item, value -> votes.submit(42, item, value) }
            }
            SideEffect { voting = controls }
        }) {
            assertSame(original, voting.submit(1))
            settle()
            assertEquals(original.copy(vote = 1), voting.shown)
            voting.submit(1)
            settle()
            assertEquals(0, votes.state.value.pending[target])
            assertEquals(original, voting.shown)
            voting.submit(-1)
            settle()
            assertEquals(original.copy(vote = -1), voting.shown)
            assertAnnouncement(R.string.vote_pending)
            assertTrue(confirmations.isEmpty())

            online = true
            votes.flush(42)
            settle()
            val accepted = original.copy(vote = -1, summary = summary.copy(dislikes = 2))
            assertEquals(accepted, voting.shown)
            assertEquals(listOf(accepted), confirmations)
            assertFalse(shows(R.string.vote_pending))
            val cleared = original.copy(summary = summary.copy(likes = 10))
            assertEquals(cleared, voting.submit(-1))
            settle()
            assertEquals(cleared, voting.shown)
            assertEquals(listOf(accepted), confirmations)
        }
    }

    @Test
    fun readingActionsIgnoreAnotherKindOrViewerAndRetryTheFailedRemoval() {
        val post = VoteTarget(VoteKind.Post, 11)
        val review = VoteTarget(VoteKind.Review, post.id)
        val target = mutableStateOf(review)
        val active = mutableStateOf(true)
        val pending = CommunityVoteState(profileId = 42, pending = mapOf(post to -1))
        val state = mutableStateOf(pending)
        val status = ClientVoteStatus(42, state) { active.value }
        val server = mutableStateOf(ReadingVotes(6, 2, 1))
        val attempts = mutableListOf<Pair<VoteTarget, Int>>()
        val confirmed = ReadingVotes(7, 1, 0)
        withSettingsWindow({
            val item = target.value
            val apply: (ReadingVotes) -> Unit = { server.value = it }
            val voting = status.reading(item, server.value, apply) { value ->
                attempts += item to value
                if (attempts.size == 1) error("Could not save")
                state.value = CommunityVoteState(42)
                confirmed
            }
            Column { ReadingVoteBar(item, server.value, apply, voting) }
        }) {
            fun option(label: Int, count: Long) = nodes().single {
                it.hasTestLabel("${russianText(label)} · $count") && SemanticsActions.OnClick in it.config
            }
            fun removeDislike() {
                val control = option(R.string.social_dislike, 2)
                assertTrue(control.config[SemanticsProperties.Selected])
                assertTrue(checkNotNull(control.config[SemanticsActions.OnClick].action).invoke())
            }
            assertTrue(option(R.string.social_like, 6).config[SemanticsProperties.Selected])
            assertFalse(shows(R.string.vote_pending))
            target.value = post
            settle()
            assertAnnouncement(R.string.vote_pending)
            assertEquals(-1, status.selection(post, server = 1))
            active.value = false
            settle()
            assertFalse(shows(R.string.vote_pending))
            assertTrue(option(R.string.social_like, 6).config[SemanticsProperties.Selected])
            state.value = pending.copy(profileId = 43)
            active.value = true
            settle()
            assertEquals(1, status.selection(post, server = 1))
            assertFalse(shows(R.string.vote_pending))
            state.value = pending
            settle()
            removeDislike()
            settle()
            assertAnnouncement(R.string.reading_vote_failed)
            assertFalse(shows(R.string.vote_pending))
            removeDislike()
            settle()
            assertFalse(shows(R.string.reading_vote_failed))
            assertFalse(shows(R.string.vote_pending))
            assertEquals(listOf(post to 0, post to 0), attempts)
            assertSame(confirmed, server.value)
            assertFalse(option(R.string.social_like, 7).config[SemanticsProperties.Selected])
            assertFalse(option(R.string.social_dislike, 1).config[SemanticsProperties.Selected])
        }
    }

    private fun SettingsTestWindow.assertAnnouncement(id: Int) {
        val message = nodes().single { it.hasTestLabel(russianText(id)) }
        assertEquals(LiveRegionMode.Polite, message.config[SemanticsProperties.LiveRegion])
    }
}
