package me.yummydroid.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.PrivateMessage
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun MessageComposer(chat: ChatConversation, compact: Boolean, narrow: Boolean) {
    if (chat.peer.blocked == true) {
        Text(uiText(R.string.messages_blocked), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val scope = rememberCoroutineScope()
    val replyId = chat.editor.replyId
    if (replyId != null) ComposerReply(chat, compact)
    val send: () -> Unit = { scope.launch { chat.send() } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        OutlinedTextField(
            value = chat.draft,
            colors = shelfFieldColors(),
            onValueChange = { chat.draft = it },
            enabled = chat.editor.ready,
            modifier = Modifier.weight(1f).navigationEntryFocus(replyId != null, key = replyId ?: Unit)
                .navigationFocusTarget(textInput = true).submitOnEnter(submit = send),
            maxLines = if (compact) 1 else 3,
            label = { Text(uiText(R.string.messages_input)) },
            shape = YummyRadii.actionShape,
        )
        val label = uiText(R.string.ui_send)
        if (narrow) {
            DialogActionIconButton(
                Icons.AutoMirrored.Filled.Send, label, send, primary = true, enabled = chat.canSend,
            )
        } else {
            DialogActionButton(
                label, send, Modifier.semantics { contentDescription = label },
                primary = true, enabled = chat.canSend, loading = chat.writing,
            )
        }
    }
}

@Composable
private fun ComposerReply(chat: ChatConversation, compact: Boolean) {
    val reply = chat.reply
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        MessageQuote(
            text = reply?.displayText() ?: uiText(R.string.messages_reply_unavailable),
            modifier = Modifier.weight(1f),
            maxLines = if (compact) 1 else 2,
        )
        DialogActionIconButton(
            Icons.Default.Close, uiText(R.string.messages_cancel_reply),
            { chat.reply = null }, enabled = chat.editor.ready && !chat.writing,
        )
    }
}

@Composable
private fun PrivateMessage.displayText() = if (deleted) uiText(R.string.messages_deleted) else text

@Composable
internal fun MessageBubble(
    chat: ChatConversation,
    message: PrivateMessage,
    name: String,
    modifier: Modifier,
    stackActions: Boolean,
) {
    MessageSurface(message.outgoing, modifier) {
        Column(Modifier.padding(horizontal = YummySpacing.md, vertical = YummySpacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
                    MessageBody(chat, message, name)
                }
                if (!stackActions) MessageActions(chat, message)
            }
            if (stackActions) MessageActions(chat, message, Modifier.align(Alignment.End))
        }
    }
}

@Composable
private fun MessageSurface(outgoing: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth(), contentAlignment = if (outgoing) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            modifier = modifier.fillMaxWidth(0.9f).focusRing(YummyRadii.mediumShape).focusable(),
            shape = YummyRadii.mediumShape,
            color = if (outgoing) colors.primaryContainer else colors.surface,
            contentColor = if (outgoing) colors.onPrimaryContainer else colors.onSurface,
            content = content,
        )
    }
}

@Composable
private fun MessageBody(chat: ChatConversation, message: PrivateMessage, name: String) {
    MessageHeading(if (message.outgoing) uiText(R.string.messages_you) else name, message.date)
    if (!message.deleted) message.replyToId?.let { replyId ->
        MessageQuote(chat.byId[replyId]?.text ?: message.replyText)
    }
    SelectionContainer {
        Text(message.displayText())
    }
    if (message.id in chat.reported) {
        Text(uiText(R.string.messages_reported), style = MaterialTheme.typography.labelMedium)
    }
}

private fun ChatConversation.canReply(message: PrivateMessage) =
    editor.ready && !message.deleted && peer.blocked != true

private val PrivateMessage.canEditOrDelete get() = outgoing && !deleted

private fun ChatConversation.canReport(message: PrivateMessage) =
    message.senderId == peer.userId && !message.outgoing && !message.deleted && message.id !in reported

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageActions(
    chat: ChatConversation,
    message: PrivateMessage,
    modifier: Modifier = Modifier,
) {
    val enabled = !chat.busy
    val target = Modifier.size(YummySizes.actionSize)
    FlowRow(modifier, horizontalArrangement = Arrangement.End) {
        if (chat.canReply(message)) {
            DialogHeaderAction(
                Icons.AutoMirrored.Filled.Reply, uiText(R.string.social_reply), { chat.reply = message }, target, enabled,
            )
        }
        when {
            message.canEditOrDelete -> {
                DialogHeaderAction(Icons.Default.Edit, uiText(R.string.messages_edit), {
                    chat.prompt(MessageAction.Edit(message))
                }, target, enabled)
                DialogHeaderAction(Icons.Default.Delete, uiText(R.string.messages_remove), {
                    chat.prompt(MessageAction.Delete(message))
                }, target, enabled)
            }
            message.canRestore -> DialogHeaderAction(
                Icons.Default.Restore, uiText(R.string.messages_restore),
                { chat.prompt(MessageAction.Restore(message)) }, target, enabled,
            )
            chat.canReport(message) ->
                DialogHeaderAction(Icons.Default.Flag, uiText(R.string.messages_report), {
                    chat.prompt(MessageAction.Report(message))
                }, target, enabled)
        }
    }
}

@Composable
private fun MessageQuote(text: String, modifier: Modifier = Modifier, maxLines: Int = 2) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.AutoMirrored.Filled.Reply, null, Modifier.size(18.dp))
        Text(
            text.ifBlank { uiText(R.string.messages_deleted) }, style = MaterialTheme.typography.bodySmall,
            maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun messageActionLabels(action: MessageAction, name: String): Pair<String, String> = when (action) {
    is MessageAction.Edit -> uiText(R.string.messages_edit) to uiText(R.string.social_save)
    is MessageAction.Delete -> uiText(R.string.messages_confirm_delete) to uiText(R.string.ui_delete)
    is MessageAction.Restore -> uiText(R.string.messages_confirm_restore) to uiText(R.string.messages_restore_action)
    is MessageAction.Report -> uiText(R.string.messages_report_title) to uiText(R.string.messages_report_send)
    is MessageAction.Block -> if (action.blocked) {
        uiText(R.string.messages_block_title, name) to uiText(R.string.messages_block)
    } else {
        uiText(R.string.messages_unblock_title, name) to uiText(R.string.messages_unblock)
    }
}

@Composable
private fun MessageActionContent(chat: ChatConversation, action: MessageAction, title: String, name: String) {
    when (action) {
        is MessageAction.Edit -> OutlinedTextField(
            shape = YummyRadii.actionShape,
            value = chat.editText,
            colors = shelfFieldColors(),
            onValueChange = { chat.editText = it },
            label = { Text(uiText(R.string.messages_input)) },
            enabled = !chat.writing,
            minLines = 2,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth().navigationEntryFocus(true).navigationFocusTarget(textInput = true),
        )
        is MessageAction.Delete -> Text("$title\n${action.message.text.take(160)}")
        is MessageAction.Report -> Text("$title\n${action.message.text.take(160)}")
        is MessageAction.Restore -> Text(uiText(R.string.messages_restore_hint, name))
        is MessageAction.Block -> {
            val hint = uiText(if (action.blocked) R.string.messages_block_hint else R.string.messages_unblock_hint)
            Text("$title\n$hint")
        }
    }
}

@Composable
private fun MessageConfirmationBody(chat: ChatConversation, action: MessageAction, title: String, name: String) {
    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        MessageActionContent(chat, action, title, name)
        if (chat.changeFailed) {
            val error = if (action is MessageAction.Edit) R.string.messages_change_failed else R.string.messages_safety_failed
            ChatError(uiText(error))
        }
    }
}

@Composable
internal fun MessageConfirmation(chat: ChatConversation, action: MessageAction, name: String) {
    val scope = rememberCoroutineScope()
    val cancel = { chat.prompt(null) }
    val cancelFocus = remember { FocusRequester() }
    val edit = action is MessageAction.Edit
    val (title, button) = messageActionLabels(action, name)
    ShelfDialog(
        maxPanelWidth = if (edit) 540.dp else 460.dp,
        scrollBody = true,
        messageReturnFocus = cancelFocus.takeUnless { edit },
        onDismissRequest = cancel,
        paneTitle = title,
        text = { MessageConfirmationBody(chat, action, title, name) },
        dismissButton = {
            DialogActionButton(
                uiText(R.string.ui_cancel), cancel, Modifier.focusRequester(cancelFocus).navigationEntryFocus(!edit && !chat.writing),
                primary = !edit, enabled = !chat.writing,
            )
        },
        confirmButton = {
            DialogActionButton(
                text = if (chat.changeFailed && !edit) uiText(R.string.ui_retry) else button,
                onClick = { scope.launch { chat.confirm() } },
                enabled = chat.canConfirm,
                primary = edit,
                loading = chat.writing,
            )
        },
    )
}
