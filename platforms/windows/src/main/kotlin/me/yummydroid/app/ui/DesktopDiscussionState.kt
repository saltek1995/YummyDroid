package me.yummydroid.app.ui

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import me.yummydroid.app.data.*

internal fun AnimeDiscussionState(
    api: YummyAnimeApi,
    animeId: Long,
    token: String?,
    viewerId: Long? = null,
    votes: DesktopVoteSession? = null,
    target: CommentTarget = CommentTarget.Anime,
    snapshots: CommentSnapshotStorage? = null,
    reported: MutableState<LongArray> = mutableStateOf(longArrayOf()),
): AnimeDiscussionState = AnimeDiscussionState(
    ClientCommentBackend.forSession(
        api, target, token, viewerId,
        votes?.let { CommentVotes(it.owner, it::submit, it::selection) },
    ),
    animeId, target, snapshots, reported,
)
