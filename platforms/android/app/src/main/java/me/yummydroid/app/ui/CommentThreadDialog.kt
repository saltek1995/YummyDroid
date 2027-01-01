package me.yummydroid.app.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.first
import me.yummydroid.app.data.*

@Composable
internal fun CommentDirectory(animeId: Long, onDismiss: () -> Unit) {
    CommentDirectory(animeId, CommentTarget.Anime, onDismiss)
}

@Composable
internal fun CommentDirectory(objectId: Long, target: CommentTarget, onDismiss: () -> Unit) {
    val context = LocalCommunity.current ?: return
    key(target, objectId, context.profile?.id) {
        AndroidComments(context, objectId, target, null, rememberCommentSession(), {
            if (target == CommentTarget.Anime) context.onCommentChanged(objectId, it)
        }, onDismiss)
    }
}

@Composable
internal fun CommentThreadDialog(
    community: CommunityContext,
    animeId: Long,
    root: AnimeComment,
    onUpdate: (AnimeComment) -> Unit,
    onDismiss: () -> Unit,
) {
    key(animeId, community.profile?.id) {
        CommentThreadDialog(community, animeId, CommentTarget.Anime, root, rememberCommentSession(), onUpdate, onDismiss)
    }
}

@Composable
internal fun CommentThreadDialog(
    community: CommunityContext, objectId: Long, target: CommentTarget, root: AnimeComment, session: CommentSession,
    onUpdate: (AnimeComment) -> Unit, onDismiss: () -> Unit,
) {
    key(target, objectId, root.id, community.profile?.id) {
        AndroidComments(community, objectId, target, root, session, onUpdate, onDismiss)
    }
}

@Composable
private fun AndroidComments(
    community: CommunityContext, objectId: Long, target: CommentTarget, root: AnimeComment?, session: CommentSession,
    onUpdate: (AnimeComment) -> Unit, onDismiss: () -> Unit,
) {
    val viewer = community.profile?.id
    val storage = if (viewer == null || viewer > 0) rememberThreadStorage(viewer) else null
    val change by rememberUpdatedState(onUpdate)
    val added by rememberUpdatedState(community.onCommentAdded)
    val discussion = rememberAndroidDiscussion(community.repository) {
        AnimeDiscussionState(
            community.repository.commentBackend(viewer), objectId, target,
            snapshots = storage, reported = session.reported, onChanged = { change(it) },
            onAdded = { if (target == CommentTarget.Anime) added(objectId, it) },
        ).apply { if (root != null) openRoot(root) }
    }
    AndroidDiscussionScreen(community, discussion, session, directThread = root != null, onDismiss)
}

@Composable
internal fun AndroidDiscussionScreen(
    community: CommunityContext, discussion: AnimeDiscussionState, session: CommentSession,
    directThread: Boolean, onDismiss: () -> Unit,
) {
    val viewer = discussion.viewer
    val objectId = discussion.objectId
    val context = LocalContext.current
    val openError = uiText(UiStringKey.CouldNotOpenTheSite)
    var author by rememberSaveable { mutableStateOf<Long?>(null) }
    CommentScreen(
        discussion, session, directThread = directThread,
        onUser = { author = it }, onDismiss = onDismiss,
        animeTitle = LocalEpisodeAnime.current?.takeIf { it.id == objectId }?.title.orEmpty(),
        voteState = { comment, confirm ->
            community.repository.voteStatus(viewer)?.comment(comment, confirm) ?: comment
        },
        openUrl = { openExternalUrl(context, it, openError, excludeApp = true) },
    )
    author?.let { CommunityPeople(community.repository, viewer, it, false) { author = null } }
}

/** Restore identifiers only. The session and comment contents must come from the active repository. */
@Composable
private fun rememberAndroidDiscussion(
    repository: YummyAnimeRepository, create: () -> AnimeDiscussionState,
): AnimeDiscussionState {
    val saver = listSaver<RestoredDiscussion, Any>(
        save = { restored ->
            val state = restored.discussion
            listOf(
                state.order.name, state.spoiler, state.thread?.rows?.firstOrNull()?.id ?: 0L,
                state.editor?.takeIf { it.action != DiscussionAction.Delete }?.target?.id ?: 0L,
                state.editor?.action == DiscussionAction.Edit,
            )
        },
        restore = { saved ->
            val discussion = create()
            discussion.sortBy(CommentSort.valueOf(saved[0] as String))
            discussion.spoiler = discussion.canPost && (saved[1] as Boolean)
            RestoredDiscussion(discussion, saved[2] as Long, saved[3] as Long, saved[4] as Boolean)
        },
    )
    val restored = rememberSaveable(repository, saver = saver) { RestoredDiscussion(create()) }
    LaunchedEffect(restored) { restored.restoreThreadAndEditor() }
    return restored.discussion
}

private class RestoredDiscussion(
    val discussion: AnimeDiscussionState,
    val root: Long = 0,
    val recipient: Long = 0,
    val editing: Boolean = false,
) {
    suspend fun restoreThreadAndEditor() {
        if (root > 0 && discussion.thread == null && !restoreRoot()) return
        if (recipient <= 0) return
        val source = discussion.thread ?: discussion.feed
        snapshotFlow { !source.loading || (discussion.thread ?: discussion.feed) !== source }.first { it }
        if ((discussion.thread ?: discussion.feed) === source) {
            discussion.begin(if (editing) DiscussionAction.Edit else DiscussionAction.Reply, recipient)
        }
    }

    private suspend fun restoreRoot(): Boolean {
        val feed = discussion.feed
        snapshotFlow { !feed.loading || feed !== discussion.feed }.first { it }
        if (feed !== discussion.feed) return false
        discussion.openRoot(feed.rows.firstOrNull { it.id == root } ?: return false)
        return true
    }
}
