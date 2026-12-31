package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun CommentEditor(
    discussion: AnimeDiscussionState,
    form: DiscussionEditor,
    draft: CommentDraft?,
    dismiss: () -> Unit,
    submit: (String) -> Unit,
) {
    val deleting = form.action == DiscussionAction.Delete
    val cancelFocus = remember { FocusRequester() }
    val enabled = !discussion.sending && draft?.ready != false
    val title = when (form.action) {
        DiscussionAction.Reply -> uiText(R.string.social_reply_to, form.target.authorName())
        DiscussionAction.Edit -> uiText(R.string.client_comment_edit)
        DiscussionAction.Delete -> uiText(R.string.social_remove)
    }
    val action = when (form.action) {
        DiscussionAction.Edit -> R.string.social_save
        DiscussionAction.Delete -> R.string.ui_delete
        else -> R.string.ui_send
    }
    var local by rememberSaveable { mutableStateOf(form.draft) }
    var spoiler by rememberSaveable { mutableStateOf(form.spoiler) }
    val text = draft?.text ?: local
    ShelfDialog(
        maxPanelWidth = 540.dp,
        onDismissRequest = dismiss,
        paneTitle = title,
        scrollBody = true,
        messageReturnFocus = cancelFocus.takeIf { deleting },
        text = {
            Column {
                if (deleting) {
                    Text(uiText(R.string.client_comment_delete))
                    Text(
                        if (!form.target.spoiler) form.target.text.take(160)
                        else uiText(R.string.client_comment_contains_spoiler),
                    )
                } else {
                    val label = when {
                        form.action == DiscussionAction.Reply && spoiler ->
                            uiText(R.string.client_comment_reply_spoiler, form.target.authorName())
                        form.action == DiscussionAction.Reply -> title
                        else -> uiText(R.string.ui_comment)
                    }
                    OutlinedTextField(
                        shape = YummyRadii.actionShape,
                        colors = shelfFieldColors(),
                        value = text, onValueChange = {
                            form.draft = it
                            if (draft == null) local = it else draft.change(it)
                        },
                        enabled = enabled, minLines = 2, maxLines = 7,
                        label = { Text(label) },
                        modifier = Modifier.fillMaxWidth().navigationEntryFocus(enabled)
                            .navigationFocusTarget(enabled, textInput = true),
                    )
                    if (draft?.error == true) {
                        Text(uiText(R.string.social_draft_failed), color = MaterialTheme.colorScheme.error)
                    }
                }
                CommentError(discussion)
            }
        },
        confirmButton = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (form.action == DiscussionAction.Reply) {
                    SpoilerToggle(spoiler, enabled) {
                        spoiler = !spoiler
                        form.spoiler = spoiler
                    }
                }
                DialogActionGroup(Modifier.weight(1f)) {
                    DialogActionButton(
                        uiText(R.string.ui_cancel), dismiss,
                        Modifier.focusRequester(cancelFocus).navigationEntryFocus(deleting), enabled = !discussion.sending,
                    )
                    DialogActionButton(
                        uiText(action), { form.spoiler = spoiler; submit(text) }, primary = true, loading = discussion.sending,
                        enabled = enabled && (deleting || text.isNotBlank()),
                    )
                }
            }
        },
    )
}
