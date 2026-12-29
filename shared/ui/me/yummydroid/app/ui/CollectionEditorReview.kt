package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.CollectionDraft
import me.yummydroid.app.data.CollectionEntry

@Composable
internal fun CollectionDiscardDialog(heading: String, resume: Boolean, dismiss: () -> Unit, confirm: () -> Unit) {
    ShelfDialog(
        maxPanelWidth = 460.dp,
        scrollBody = true,
        paneTitle = heading,
        text = { Text(uiText(if (resume) R.string.collection_discard_warning else R.string.reading_discard_prompt)) },
        onDismissRequest = dismiss,
        confirmButton = {
            DialogActionRow {
                DialogActionButton(
                    uiText(if (resume) R.string.ui_continue else R.string.ui_cancel),
                    dismiss, Modifier.navigationEntryFocus(true), primary = !resume,
                )
                DialogActionButton(uiText(R.string.reading_discard), confirm, primary = resume)
            }
        },
    )
}

@Composable
internal fun CollectionConflictReview(
    edit: CollectionEdit,
    latest: CollectionDraft,
    onDismiss: () -> Unit,
    onResolve: (CollectionDraft) -> Unit,
) {
    val mine = remember(edit.draft, edit.baseline, latest) {
        checkNotNull(edit.draft.rebase(edit.baseline, latest, keepLocalConflicts = true))
    }
    val differentEntries = mine.entries.map(CollectionEntry::id) != latest.entries.map(CollectionEntry::id)
    val list = rememberLazyListState()
    ShelfDialog(
        maxPanelWidth = 540.dp,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.collection_review),
        text = {
            LazyColumn(
                state = list,
                modifier = Modifier.navigationScrollRegion(list).fillMaxWidth().heightIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val versions = listOf(R.string.collection_my_version to mine, R.string.collection_latest to latest)
                for ((heading, version) in versions) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(uiText(heading), style = MaterialTheme.typography.titleMedium)
                            if (mine.title != latest.title) ReviewField(uiText(R.string.collection_title), version.title)
                            if (mine.description != latest.description) {
                                ReviewField(uiText(R.string.collection_description), version.description)
                            }
                            if (mine.isPublic != latest.isPublic) {
                                ReviewField(uiText(R.string.collection_public), when (version.isPublic) {
                                    true -> uiText(R.string.collection_visible)
                                    false -> uiText(R.string.collection_private)
                                    null -> uiText(R.string.collection_unspecified_visibility)
                                })
                            }
                            if (mine.language != latest.language || mine.unknownLanguage != latest.unknownLanguage) {
                                ReviewField(
                                    uiText(R.string.collection_language),
                                    version.language?.collectionLabel() ?: version.unknownLanguage.orEmpty(),
                                )
                            }
                            if (differentEntries) Text(uiText(R.string.collection_size, version.entries.size))
                        }
                    }
                    if (differentEntries) itemsIndexed(version.entries) { index, entry ->
                        Text("${index + 1}. ${entry.title} (#${entry.id})")
                    }
                }
                if (differentEntries) {
                    item { Text(uiText(R.string.collection_order_warning), color = MaterialTheme.colorScheme.primary) }
                }
                item {
                    Text(
                        uiText(R.string.collection_review_prompt),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            DialogActionRow {
                DialogActionButton(
                    uiText(R.string.ui_cancel),
                    onDismiss, Modifier.navigationEntryFocus(true),
                )
                DialogActionButton(
                    uiText(R.string.collection_discard_reload),
                    { onResolve(latest) },
                )
                DialogActionButton(
                    uiText(R.string.collection_keep_edits),
                    { onResolve(mine) }, primary = true,
                )
            }
        },
    )
}

@Composable
private fun ReviewField(label: String, value: String) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Text(value.ifBlank { "—" })
}
