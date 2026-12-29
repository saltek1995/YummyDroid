package me.yummydroid.app.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import me.yummydroid.app.AnimeCommentSubmission
import me.yummydroid.app.CommentSubmissionStatus
import me.yummydroid.app.data.commentBackend
import me.yummydroid.app.data.YummyAnimeRepository

// The route retains loaded pages, the selected sort and the editor on a trip to another title.
internal class DetailsDiscussionState {
    var directoryOpen by mutableStateOf(false)
    var discussion by mutableStateOf<AnimeDiscussionState?>(null)
        private set
    private var repository: YummyAnimeRepository? = null

    fun bind(owner: YummyAnimeRepository, animeId: Long, viewer: Long?, create: () -> AnimeDiscussionState) =
        discussion?.takeIf { repository === owner && it.objectId == animeId && it.viewer == viewer }
            ?: create().also {
                repository = owner
                discussion = it
            }
}

@Composable
internal fun DetailsCommentsSection(
    animeId: Long,
    profileId: Long?,
    submission: AnimeCommentSubmission?,
    totalComments: Long,
    onAddAnimeComment: (String) -> Unit,
    state: DetailsDiscussionState = remember { DetailsDiscussionState() },
    active: Boolean = true,
    focusGridState: VisualFocusGridState? = null,
    focusIndexOffset: Int = 0,
    focusBlockKey: Any? = null,
    onOpenAnime: ((Long) -> Unit)? = null,
) {
    val community = LocalCommunity.current ?: return
    val viewer = profileId?.takeIf { it > 0 }
    val storage = rememberThreadStorage(viewer)
    val repository = community.repository
    val discussion = remember(state, repository, animeId, viewer) {
        state.bind(repository, animeId, viewer) {
            AnimeDiscussionState(
                repository.commentBackend(viewer), animeId,
                snapshots = storage, onChanged = { community.onCommentChanged(animeId, it) },
            )
        }
    }
    val current = submission?.takeIf { it.animeId == animeId && it.profileId == viewer }
    if (current?.status == CommentSubmissionStatus.Sent) LaunchedEffect(discussion, current) {
        discussion.acknowledgePost(current.text, current.created)
    }
    CommentSection(
        discussion, totalComments, active, directoryOpen = state.directoryOpen,
        item = { index, entry ->
            Modifier.visualFocusGridItemIfPresent(
                focusGridState, focusIndexOffset + index, focusBlockKey, focusIndexOffset + entry,
            )
        },
        post = onAddAnimeComment,
        posting = current?.status == CommentSubmissionStatus.Sending,
        failedText = current?.takeIf { it.status == CommentSubmissionStatus.Failed }?.text,
    ) { session, dismiss ->
        val open: (Long) -> Unit = { id ->
            dismiss()
            if (id != animeId) onOpenAnime?.invoke(id)
        }
        CompositionLocalProvider(LocalOpenCommunityAnime provides open.takeIf { onOpenAnime != null }) {
            AndroidDiscussionScreen(community, discussion, session, directThread = true, onDismiss = dismiss)
        }
    }
}
