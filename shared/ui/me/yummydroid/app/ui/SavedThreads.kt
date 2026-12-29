package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import me.yummydroid.app.R
import me.yummydroid.app.data.CommentSnapshotStorage
import me.yummydroid.app.data.SavedCommentThread
import me.yummydroid.app.formatCommentTimestamp
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

private enum class ThreadRequest { Load, Enable, Clear, Disable }

private class ThreadPreferences {
    var pending by mutableStateOf<ThreadRequest?>(ThreadRequest.Load)
    var failed by mutableStateOf<ThreadRequest?>(null)
    var confirmation by mutableStateOf<ThreadRequest?>(null)
    var enabled by mutableStateOf(false)
    var cleared by mutableStateOf(false)

    fun toggle() {
        if (enabled) confirmation = ThreadRequest.Disable else pending = ThreadRequest.Enable
    }
}

@Composable
private fun rememberThreadPreferences(
    storage: CommentSnapshotStorage,
    onEnabled: (Long) -> Unit = {},
): ThreadPreferences {
    val state = remember(storage) { ThreadPreferences() }
    state.pending?.let { request ->
        LaunchedEffect(state, request) {
            try {
                when (request) {
                    ThreadRequest.Load -> Unit
                    ThreadRequest.Enable -> storage.setEnabled(true)?.let(onEnabled)
                    ThreadRequest.Clear -> storage.clear()
                    ThreadRequest.Disable -> storage.setEnabled(false)
                }
                state.enabled = storage.recordingGeneration() != null
                state.cleared = request == ThreadRequest.Clear
                state.failed = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state.failed = request
            }
            state.pending = null
        }
    }
    return state
}

@Composable
private fun ThreadRemovalDialog(state: ThreadPreferences, guest: Boolean) {
    val action = state.confirmation ?: return
    val disable = action == ThreadRequest.Disable
    val cancel = { state.confirmation = null }
    ShelfDialog(
        maxPanelWidth = 460.dp,
        paneTitle = uiText(if (disable) R.string.saved_threads_disable_title else R.string.saved_threads_remove_title),
        onDismissRequest = cancel,
        scrollBody = true,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                Text(uiText(if (guest) R.string.saved_threads_remove_guest else R.string.saved_threads_remove_profile))
                CommunityCaption(uiText(if (disable) R.string.saved_threads_stop_saving else R.string.saved_threads_keep_saving))
            }
        },
        confirmButton = {
            DialogActionRow {
                DialogActionButton(uiText(R.string.ui_cancel), cancel, Modifier.navigationEntryFocus(true), compact = true)
                DialogActionButton(
                    uiText(if (disable) R.string.saved_threads_turn_off else R.string.ui_delete),
                    { state.confirmation = null; state.pending = action }, primary = true, compact = true,
                )
            }
        },
    )
}

@Composable
private fun ThreadError(state: ThreadPreferences) {
    val retry = state.failed ?: return
    val message = when (retry) {
        ThreadRequest.Load -> R.string.saved_threads_load_failed
        ThreadRequest.Enable -> R.string.saved_threads_enable_failed
        ThreadRequest.Clear, ThreadRequest.Disable -> R.string.saved_threads_remove_failed
    }
    Text(uiText(message), color = MaterialTheme.colorScheme.error)
    DialogActionButton(uiText(R.string.ui_retry), { state.pending = retry }, Modifier.navigationEntryFocus(true))
}

@Composable
private fun ThreadPrivacy(guest: Boolean) {
    Text(
        uiText(R.string.saved_threads_policy) + "\n" +
            uiText(if (guest) R.string.saved_threads_guest else R.string.saved_threads_profile),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = YummySpacing.md, vertical = 6.dp),
    )
}

@Composable
internal fun SavedThreadSettings(storage: CommentSnapshotStorage, profileId: Long?) = key(profileId) {
    val state = rememberThreadPreferences(storage)
    var browse by rememberSaveable(storage) { mutableStateOf(false) }
    val ready = state.pending == null
    SettingsGroup {
        SettingsSwitchRow(uiText(R.string.saved_threads_enable), state.enabled, ready, null) { state.toggle() }
        ThreadPrivacy(profileId == null)
        if (ready && state.failed != null) {
            Text(uiText(R.string.saved_threads_error), color = MaterialTheme.colorScheme.error)
        }
        if (state.enabled) {
            SettingsActionRow(uiText(R.string.saved_threads_title), uiText(R.string.saved_threads_read_only), {
                if (ready) browse = true
            })
            DialogActionButton(
                uiText(if (state.cleared) R.string.saved_threads_cleared else R.string.saved_threads_clear),
                { state.confirmation = ThreadRequest.Clear }, enabled = ready && !state.cleared,
            )
        }
    }
    if (browse) SavedThreadsBrowser(storage, profileId, animeId = null, onDismiss = { browse = false })
    ThreadRemovalDialog(state, profileId == null)
}

@Composable
internal fun OfflineThreadActions(
    storage: CommentSnapshotStorage,
    profileId: Long?,
    animeId: Long,
    modifier: Modifier,
    browseModifier: Modifier,
    draftModifier: Modifier,
    draft: (@Composable () -> CommentDraft)?,
) = key(profileId, animeId) {
    var browse by rememberSaveable(storage) { mutableStateOf(false) }
    var composing by rememberSaveable(storage) { mutableStateOf(false) }
    FlowRow(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        DialogActionButton(uiText(R.string.saved_threads_title), { browse = true }, browseModifier, compact = true)
        if (draft != null) {
            DialogActionButton(uiText(R.string.offline_comment_draft), { composing = true }, draftModifier, compact = true)
        }
    }
    if (browse) SavedThreadsBrowser(storage, profileId, animeId, onDismiss = { browse = false })
    if (composing && draft != null) {
        val editor = draft()
        val dismiss = { composing = false }
        ShelfDialog(
            maxPanelWidth = 540.dp,
            paneTitle = uiText(R.string.offline_comment_draft),
            onDismissRequest = dismiss, scrollBody = true,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                    Text(uiText(R.string.offline_comment_draft_hint))
                    OutlinedTextField(
                        value = editor.text, onValueChange = editor.change,
                        colors = shelfFieldColors(),
                        enabled = editor.ready, minLines = 2, maxLines = 7,
                        label = { Text(uiText(R.string.ui_comment)) },
                        modifier = Modifier.fillMaxWidth().navigationEntryFocus(editor.ready)
                            .navigationFocusTarget(editor.ready, textInput = true),
                    )
                    if (editor.error) Text(uiText(R.string.social_draft_failed), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { DialogActionButton(uiText(R.string.ui_done), dismiss, primary = true) },
        )
    }
}

@Composable
internal fun SavedThreadsBrowser(
    storage: CommentSnapshotStorage,
    profileId: Long?,
    animeId: Long?,
    managedInSettings: Boolean = true,
    revision: Int = 0,
    saveFailed: Boolean = false,
    onEnabled: (Long) -> Unit = {},
    onDismiss: () -> Unit,
) = key(profileId, animeId) {
    val state = rememberThreadPreferences(storage, onEnabled)
    val scroll = rememberLazyListState()
    // Restore only the row identity. The active viewer's cache must still contain the copy.
    var returnTo by rememberSaveable(storage) { mutableStateOf<String?>(null) }
    var reading by rememberSaveable(storage) { mutableStateOf(false) }
    val threads = if (state.enabled && state.pending == null && state.failed == null) {
        produceState<List<SavedCommentThread>?>(null, storage, animeId, revision) {
            try {
                value = storage.list(animeId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state.failed = ThreadRequest.Load
            }
        }.value
    } else emptyList()
    val selected = threads?.firstOrNull { it.rowKey == returnTo }
    val guest = profileId == null
    when {
        reading && selected != null -> SavedThreadReader(selected) { reading = false }
        state.confirmation != null -> ThreadRemovalDialog(state, guest)
        else -> WithDialogScroll(scroll) {
            ShelfDialog(uiText(R.string.saved_threads_title), onDismiss, maxPanelWidth = 560.dp) {
                if (saveFailed) Text(uiText(R.string.saved_threads_error), color = MaterialTheme.colorScheme.error)
                when {
                    state.pending != null || threads == null -> LoadingIndicator()
                    state.failed != null -> ThreadError(state)
                    else -> ClientList(scroll, Modifier.heightIn(max = 480.dp)) {
                        if (!managedInSettings) {
                            item {
                                ThreadControls(state, preferred = selected == null)
                            }
                            item {
                                val scope = uiText(if (guest) R.string.saved_threads_guest else R.string.saved_threads_profile)
                                CommunityCaption(if (animeId == null) scope else scope + " " + uiText(R.string.saved_threads_all_titles))
                            }
                        } else if (!state.enabled) item {
                            Column {
                                ThreadPrivacy(guest)
                                DialogActionButton(
                                    uiText(R.string.saved_threads_enable), state::toggle, Modifier.navigationEntryFocus(true),
                                )
                            }
                        }
                        if (state.enabled && threads.isEmpty()) item {
                            Column(
                                Modifier.fillMaxWidth().padding(vertical = YummySpacing.md),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
                            ) {
                                Text(
                                    uiText(if (state.cleared) R.string.saved_threads_cleared else R.string.saved_threads_empty_title),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                CommunityCaption(uiText(R.string.saved_threads_empty_hint))
                            }
                        }
                        itemsIndexed(threads, key = { _, row -> row.rowKey }) { index, thread ->
                            val preferred = if (selected == null) managedInSettings && index == 0 else selected === thread
                            DialogContentRow(Modifier.navigationEntryFocus(preferred), {
                                returnTo = thread.rowKey
                                reading = true
                            }) { SavedThreadSummary(thread) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThreadControls(state: ThreadPreferences, preferred: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        DialogMenuRow(
            if (state.enabled) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
            uiText(R.string.saved_threads_enable),
            subtitle = uiText(R.string.saved_threads_summary),
            preferred = preferred,
            modifier = Modifier.weight(1f).semantics { selected = state.enabled },
            onClick = state::toggle,
        )
        if (state.enabled) DialogActionIconButton(
            Icons.Default.DeleteOutline, uiText(R.string.saved_threads_clear),
            { state.confirmation = ThreadRequest.Clear }, enabled = !state.cleared,
        )
    }
}

private val SavedCommentThread.rowKey get() = "${animeId}-$rootId"

@Composable
private fun SavedCommentThread.displayTitle() = animeTitle.ifBlank { uiText(R.string.saved_threads_anime, animeId) }

@Composable
private fun SnapshotTimestamp(thread: SavedCommentThread) {
    CommunityCaption(uiText(R.string.saved_threads_time, formatCommentTimestamp(thread.savedAtMillis)))
}

@Composable
private fun SavedThreadSummary(thread: SavedCommentThread) {
    val root = thread.comments.first()
    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
        Text(thread.displayTitle(), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!root.deleted) CommunityCaption(root.author.ifBlank { uiText(R.string.ui_user) })
        val preview = when {
            root.deleted -> uiText(R.string.social_removed)
            root.spoiler -> uiText(R.string.saved_threads_spoiler)
            else -> root.text
        }
        Text(preview, maxLines = 2, overflow = TextOverflow.Ellipsis)
        SnapshotTimestamp(thread)
    }
}

@Composable
private fun SavedThreadReader(thread: SavedCommentThread, back: () -> Unit) {
    val scroll = rememberLazyListState()
    WithDialogScroll(scroll) {
        ShelfDialog(thread.displayTitle(), back, maxPanelWidth = 600.dp) {
            ClientList(scroll, Modifier.heightIn(max = 500.dp)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
                        Text(thread.displayTitle(), style = MaterialTheme.typography.titleSmall)
                        SnapshotTimestamp(thread)
                        if (thread.truncated) CommunityCaption(uiText(R.string.saved_threads_truncated))
                    }
                }
                itemsIndexed(thread.comments) { index, row ->
                    Column(
                        Modifier.fillMaxWidth().padding(start = if (index == 0) 0.dp else YummySpacing.md)
                            .focusRing(YummyRadii.actionShape).focusable().padding(YummySpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
                    ) {
                        if (row.deleted) CommunityCaption(uiText(R.string.social_removed))
                        else Text(
                            row.author.ifBlank { uiText(R.string.ui_user) }, style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (row.createdAtSeconds > 0) CommunityCaption(formatCommentTimestamp(row.createdAtSeconds))
                        if (!row.deleted) DiscussionText(row.text, row.spoiler)
                    }
                }
            }
        }
    }
}
