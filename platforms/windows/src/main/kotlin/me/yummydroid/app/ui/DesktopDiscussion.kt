package me.yummydroid.app.ui

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalUriHandler
import me.yummydroid.app.R
import me.yummydroid.app.data.CommentTarget
import me.yummydroid.app.data.YummyAnimeApi

@Composable
internal fun discussionCopies(viewerId: Long?, token: String?) = LocalSocialCopies.current?.takeIf {
    it.profileId == viewerId && (viewerId == null) == token.isNullOrBlank()
}

@Composable
internal fun AnimeDiscussion(
    api: YummyAnimeApi, animeId: Long, token: String?, viewerId: Long?,
    onUser: ((Long) -> Unit)?, onDismiss: () -> Unit,
    target: CommentTarget = CommentTarget.Anime,
) {
    val votes = LocalDesktopVotes.current
    val copies = discussionCopies(viewerId, token)
    val snapshots = copies?.threads
    key(api, animeId, token, viewerId, votes, target, snapshots) {
        val session = rememberCommentSession()
        val discussion = remember {
            AnimeDiscussionState(api, animeId, token, viewerId, votes, target, snapshots, session.reported)
        }
        DesktopDiscussionScreen(api, discussion, session, copies, onUser, onDismiss)
    }
}

@Composable
internal fun DesktopDiscussionScreen(
    api: YummyAnimeApi, discussion: AnimeDiscussionState, session: CommentSession, copies: DesktopSocialCopies?,
    onUser: ((Long) -> Unit)?, onDismiss: () -> Unit, directThread: Boolean = false,
) {
    var profile by remember { mutableStateOf<Long?>(null) }
    val userId = profile
    if (userId != null) DesktopDialog(uiText(R.string.ui_profile), { profile = null }) {
        ProfileDetails(api, userId)
    } else CompositionLocalProvider(LocalArticleScroll provides null) {
        val votes = LocalDesktopVotes.current?.takeIf { it.owner == discussion.viewer }?.voteStatus
        CommentScreen(
            discussion, session, onUser ?: { profile = it }, onDismiss, directThread = directThread,
            animeTitle = copies?.takeIf { it.animeId == discussion.objectId }?.animeTitle.orEmpty(),
            openUrl = LocalUriHandler.current::openUri,
            voteState = { comment, confirm -> votes?.comment(comment, confirm) ?: comment },
        )
    }
}
