package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import me.yummydroid.app.data.PostDraft
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.getPostCategories

@Composable
internal fun PostEditorForm(
    repository: YummyAnimeRepository,
    initial: PostDraft,
    creating: Boolean,
    formatted: Boolean,
    onDismiss: () -> Unit,
    save: suspend (PostDraft) -> Unit,
) {
    PostEditorForm(collectionLookup(repository), repository::getPostCategories, initial, creating, formatted, onDismiss, save)
}
