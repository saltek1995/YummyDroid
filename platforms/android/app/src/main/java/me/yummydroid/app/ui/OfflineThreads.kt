package me.yummydroid.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.data.CommentSnapshotStorage
import me.yummydroid.app.data.SocialDraftKey
import me.yummydroid.app.data.SocialDraftKind

@Composable
internal fun rememberThreadStorage(profileId: Long?): CommentSnapshotStorage {
    val context = LocalContext.current.applicationContext
    return remember(context, profileId) { CommentSnapshotStorage(context, profileId) }
}

@Composable
internal fun OfflineThreadsDialog(profileId: Long?, onDismiss: () -> Unit) {
    SavedThreadsBrowser(rememberThreadStorage(profileId), profileId, animeId = null, onDismiss = onDismiss)
}

@Composable
internal fun OfflineCommentThreadsButton(
    animeId: Long,
    profileId: Long?,
    focusGridState: VisualFocusGridState,
    focusIndex: Int,
) {
    fun actionModifier(index: Int) = Modifier.visualFocusGridItem(
        focusGridState, index, vertical = true, blockKey = DetailsFocusBlockKey.Community,
        blockEntryIndex = focusIndex,
    )
    OfflineThreadActions(
        rememberThreadStorage(profileId), profileId, animeId,
        modifier = Modifier.fillMaxWidth(),
        browseModifier = actionModifier(focusIndex), draftModifier = actionModifier(focusIndex + 1),
        draft = if (profileId != null && LocalSocialDrafts.current != null) ({
            rememberCommentDraft(SocialDraftKey(profileId, SocialDraftKind.AnimeComment, animeId))
        }) else null,
    )
}
