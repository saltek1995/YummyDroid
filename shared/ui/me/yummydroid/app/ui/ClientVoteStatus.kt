package me.yummydroid.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import me.yummydroid.app.R
import me.yummydroid.app.data.*

/** A queued choice changes selection only. Counts always come from a server response. */
internal class ClientVoteStatus(
    private val viewer: Long,
    private val state: State<CommunityVoteState>,
    private val active: () -> Boolean = { true },
) {
    private val current get() = state.value.takeIf { it.profileId == viewer && active() }

    fun selection(target: VoteTarget, server: Int, revision: Long = 0L): Int =
        current?.selection(target, server, revision) ?: server

    @Composable
    private fun ObserveConfirmations(
        target: VoteTarget, revision: Long, onConfirmed: (ReadingVotes) -> Unit,
    ) {
        val confirmation = current?.confirmation(target, revision)?.takeIf { it.replayed } ?: return
        val update by rememberUpdatedState(onConfirmed)
        LaunchedEffect(target, confirmation) {
            if (current?.confirmation(target, revision) === confirmation) update(confirmation.result)
        }
    }

    @Composable
    private fun Message(target: VoteTarget) {
        val status = current ?: return
        val pending = target in status.pending
        if (!pending && target !in status.rejected) return
        Text(
            uiText(if (pending) R.string.vote_pending else R.string.vote_rejected),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = if (pending) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        )
    }

    @Composable
    fun comment(comment: AnimeComment, onConfirmed: (ReadingVotes) -> Unit): AnimeComment {
        val target = VoteTarget(VoteKind.Comment, comment.id)
        ObserveConfirmations(target, comment.voteRevision, onConfirmed)
        Message(target)
        val totals = current?.confirmation(target, comment.voteRevision)?.result
        val choice = selection(target, comment.vote, comment.voteRevision)
        if (totals == null && choice == comment.vote) return comment
        return comment.copy(
            vote = choice,
            likes = totals?.likes ?: comment.likes,
            dislikes = totals?.dislikes ?: comment.dislikes,
        )
    }

    @Composable
    fun collection(
        viewed: ViewedCollection, target: VoteTarget, onConfirmed: (ViewedCollection) -> Unit,
        submit: suspend (ViewedCollection, Int) -> ViewedCollection,
    ): CollectionVoting {
        fun confirmed(result: ReadingVotes) = viewed.copy(
            vote = result.vote,
            summary = viewed.summary.copy(likes = result.likes, dislikes = result.dislikes),
        )
        ObserveConfirmations(target, viewed.voteRevision) { onConfirmed(confirmed(it)) }
        Message(target)
        val original = current?.confirmation(target, viewed.voteRevision)?.result?.let(::confirmed) ?: viewed
        val choice = selection(target, original.vote, viewed.voteRevision)
        val shown = if (choice == original.vote) original else original.copy(vote = choice)
        return CollectionVoting(shown) { submit(shown, it) }
    }

    @Composable
    fun reading(
        target: VoteTarget, server: ReadingVotes?, onConfirmed: (ReadingVotes) -> Unit,
        submit: suspend (Int) -> ReadingVotes?,
    ): ReadingVoting {
        ObserveConfirmations(target, server?.voteRevision ?: 0L, onConfirmed)
        val latest by rememberUpdatedState(server)
        return reading(target, { latest }, submit)
    }

    fun reading(target: VoteTarget, server: () -> ReadingVotes?, submit: suspend (Int) -> ReadingVotes?) =
        ReadingVoting(
            choice = { server().let { selection(target, it?.vote ?: 0, it?.voteRevision ?: 0L) } },
            submit = submit,
            totals = current?.confirmation(target, server()?.voteRevision ?: 0L)?.result,
            status = { Message(target) },
        )
}
