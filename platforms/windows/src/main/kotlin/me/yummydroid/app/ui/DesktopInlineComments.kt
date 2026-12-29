package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import me.yummydroid.app.data.YummyAnimeApi

@Composable
internal fun DesktopInlineComments(
    api: YummyAnimeApi, animeId: Long, commentsCount: Long, token: String?, viewerId: Long?,
    commentsOpen: Boolean,
) {
    val votes = LocalDesktopVotes.current
    val copies = discussionCopies(viewerId, token)
    key(api, animeId, token, viewerId, votes, copies) {
        val discussion = rememberSaveable {
            AnimeDiscussionState(api, animeId, token, viewerId, votes, snapshots = copies?.threads)
        }
        val active = LocalUiControlEffectsEnabled.current
        CommentSection(discussion, commentsCount, active = active, directoryOpen = commentsOpen) { session, dismiss ->
            if (!active) return@CommentSection
            DesktopDiscussionScreen(api, discussion, session, copies, onUser = null, onDismiss = dismiss, directThread = true)
        }
    }
}
