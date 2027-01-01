package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.CommunityDialog
import me.yummydroid.app.data.MessageSession
import me.yummydroid.app.data.PeoplePage
import me.yummydroid.app.data.SocialDraftKey
import me.yummydroid.app.data.SocialDraftKind
import me.yummydroid.app.formatNotificationTimestamp
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun ChatScreen(
    session: MessageSession?,
    initialUserId: Long?,
    initialName: String = "",
    visible: Boolean = true,
    canPoll: @Composable () -> Boolean,
    onRead: (Int) -> Unit,
    onUser: (Long) -> Unit,
    onPeerChanged: (Long?) -> Unit = {},
    loadName: suspend (Long) -> String,
    search: suspend (String, Int) -> PeoplePage,
    onDismiss: () -> Unit,
) {
    if (session == null) {
        ShelfDialog(uiText(R.string.community_messages), onDismiss) { Text(uiText(R.string.messages_sign_in)) }
        return
    }
    key(session, initialUserId) {
        val notifyRead by rememberUpdatedState(onRead)
        val shown by rememberUpdatedState(visible)
        val inbox = remember { ChatInbox(session, { notifyRead(it) }, { shown }) }
        val recipients = remember { PeopleRoute.Search() }
        var selected by remember {
            mutableStateOf(initialUserId?.takeIf { it > 0 }?.let { newPeer(it, initialName) })
        }
        var choosing by remember { mutableStateOf(false) }
        val peer = selected
        SideEffect { onPeerChanged(peer?.userId) }
        when {
            peer != null -> key(peer.userId) {
                // Without a storage provider the inbox outlives each individual conversation.
                val editor = if (LocalSocialDrafts.current == null) inbox.draft(peer.userId) else {
                    rememberSocialDraft(SocialDraftKey(session.profileId, SocialDraftKind.Message, peer.userId))
                }
                val chat = remember(inbox, editor) { ChatConversation(inbox, peer, editor) }
                Conversation(
                    chat, visible, canPoll, onUser, loadName,
                    onBack = {
                        when {
                            chat.editor.replyId != null -> chat.reply = null
                            initialUserId != null -> onDismiss()
                            else -> {
                                selected = null
                                inbox.restoreFocus(peer.userId)
                            }
                        }
                    },
                )
            }
            choosing -> PeopleSearchDialog(
                screen = recipients,
                title = uiText(R.string.messages_new),
                search = search,
                onDismiss = { choosing = false },
                onSelect = { user ->
                    choosing = false
                    recipients.selectedId = user.id
                    selected = inbox.dialogs.find { it.userId == user.id } ?: newPeer(user.id, user.nickname, user.avatarUrl)
                },
            )
            else -> InboxPanel(inbox, onDismiss, { choosing = true }) { selected = it }
        }
    }
}

@Composable
private fun InboxPanel(
    inbox: ChatInbox,
    onDismiss: () -> Unit,
    onNew: () -> Unit,
    onSelect: (CommunityDialog) -> Unit,
) {
    MessagePanel(
        title = uiText(R.string.community_messages),
        pages = inbox.pages,
        onDismiss = onDismiss,
        load = inbox::load,
        header = {
            val label = uiText(R.string.messages_new)
            Box(Modifier.weight(1f)) {
                DialogActionButton(
                    label, onNew,
                    modifier = Modifier.semantics { contentDescription = label },
                    primary = true,
                )
            }
        },
    ) { item, modifier, _ ->
        DialogPreview(item, modifier) { onSelect(item) }
    }
}

private fun newPeer(id: Long, name: String, avatar: String = "") =
    CommunityDialog(id, name, avatar, "", deleted = false, unreadCount = 0, date = 0, blocked = null)

@Composable
private fun DialogPreview(item: CommunityDialog, modifier: Modifier, onClick: () -> Unit) {
    DialogContentRow(modifier.navigationFocusTarget(), onClick) {
        if (item.avatarUrl.isBlank()) {
            Icon(Icons.Default.AccountCircle, contentDescription = null, modifier = Modifier.size(44.dp))
        } else {
            PosterImage(item.avatarUrl, null, Modifier.size(44.dp), cornerRadius = 22.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
            MessageHeading(item.nickname.ifBlank { uiText(R.string.ui_user) }, item.date, bold = true)
            if (item.blocked == true) {
                Text(uiText(R.string.messages_blocked), style = MaterialTheme.typography.labelMedium)
            }
            if (item.deleted || item.preview.isNotBlank()) {
                Text(
                    if (item.deleted) uiText(R.string.messages_deleted) else item.preview,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        item.unreadCount.notificationBadgeText()?.let { badge -> Badge { Text(badge) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MessageHeading(sender: String, date: Long, bold: Boolean = false) {
    // Let the timestamp wrap below the name when a date would crowd it out.
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            sender, Modifier.alignByBaseline().padding(end = YummySpacing.sm),
            style = if (bold) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelLarge,
            fontWeight = if (bold) FontWeight.Bold else null,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (date > 0) Text(
            formatNotificationTimestamp(date), Modifier.alignByBaseline(), style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
private fun Conversation(
    chat: ChatConversation,
    visible: Boolean,
    canPoll: @Composable () -> Boolean,
    onUser: (Long) -> Unit,
    loadName: suspend (Long) -> String,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val peer = chat.peer
    var nickname by remember(chat) { mutableStateOf(peer.nickname) }
    val name = nickname.ifBlank { "ID ${peer.userId}" }
    LaunchedEffect(chat) {
        if (nickname.isBlank()) {
            try {
                nickname = loadName(peer.userId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A missing public profile must not prevent a private conversation.
            }
        }
    }
    LaunchedEffect(chat, visible) {
        if (visible && chat.ready && !chat.busy) chat.markRead()
    }
    MessagePanel(
        title = name,
        pages = chat.pages,
        onDismiss = onBack,
        load = chat::load,
        header = {
            ConversationHeader(chat, name) { onUser(peer.userId) }
        },
        feedback = {
            ConversationPolling(chat, visible, canPoll)
            ConversationFeedback(chat) { scope.launch { chat.checkStatus() } }
        },
        composer = { compact, narrow -> MessageComposer(chat, compact, narrow) },
    ) { item, modifier, stackActions ->
        MessageBubble(chat, item, name, modifier, stackActions)
    }
    chat.action?.let { action -> MessageConfirmation(chat, action, name) }
}

@Composable
private fun RowScope.ConversationHeader(chat: ChatConversation, name: String, onUser: () -> Unit) {
    val peer = chat.peer
    DialogMenuRow(Icons.Default.Person, name, modifier = Modifier.weight(1f), onClick = onUser)
    if (chat.checkingStatus) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
    } else if (chat.canBlock) {
        val block = peer.blocked != true
        DialogActionIconButton(
            if (block) Icons.Default.Block else Icons.Default.LockOpen,
            uiText(if (block) R.string.messages_block else R.string.messages_unblock),
            { chat.prompt(MessageAction.Block(block)) }, enabled = !chat.busy,
        )
    }
}

@Composable
private fun ConversationPolling(chat: ChatConversation, visible: Boolean, canPoll: @Composable () -> Boolean) {
    // Read window focus inside this dialog. Its parent can be unfocused while the chat is active.
    val active = visible && canPoll()
    LaunchedEffect(chat, active) {
        if (!active) return@LaunchedEffect
        val list = chat.pages.list
        while (true) {
            delay(15_000)
            chat.poll { !list.canScrollForward && !list.isScrollInProgress }
        }
    }
}

@Composable
private fun ConversationFeedback(chat: ChatConversation, retryStatus: () -> Unit) {
    if (chat.statusFailed) {
        ProfileListRetry(uiText(R.string.messages_block_status_failed)) { retryStatus() }
    }
    if (chat.readFailed) ChatError(uiText(R.string.messages_read_failed))
    if (chat.sendFailed) ChatError(uiText(R.string.messages_send_failed))
    if (chat.changeFailed && chat.action == null) ChatError(uiText(R.string.messages_change_failed))
    if (chat.editor.error) ChatError(uiText(R.string.social_draft_failed))
}

@Composable
internal fun ChatError(message: String) {
    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun <T> MessagePanel(
    title: String,
    pages: MessagePages<T>,
    onDismiss: () -> Unit,
    load: suspend (Long) -> Unit,
    header: @Composable RowScope.() -> Unit,
    feedback: @Composable () -> Unit = {},
    composer: (@Composable (compact: Boolean, narrow: Boolean) -> Unit)? = null,
    row: @Composable (T, Modifier, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(pages) {
        if (pages.refreshCount == 0 && pages.failedAt == null) load(0)
    }
    ShelfDialog(
        maxPanelWidth = if (composer == null) 480.dp else 640.dp,
        paneTitle = title,
        onDismissRequest = onDismiss,
        confirmButton = null,
        actions = {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            ) {
                header()
                DialogActionIconButton(
                    Icons.Default.Refresh, uiText(R.string.ui_refresh), { scope.launch { load(0) } },
                    Modifier.navigationEntryFocus(pages.items.isEmpty() && !pages.busy), enabled = !pages.busy,
                )
            }
        },
        text = {
            BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 500.dp)) {
                val availableHeight = maxHeight
                val stackActions = maxWidth < 440.dp
                val narrow = maxWidth < 340.dp
                val emptyInbox = composer == null && pages.items.isEmpty()
                Column(Modifier.fillMaxWidth()) {
                    MessageStatus(pages, availableHeight, emptyInbox, feedback) { cursor ->
                        scope.launch { load(cursor) }
                    }
                    MessageList(pages, Modifier.weight(1f, fill = false), load, stackActions, row)
                    if (composer != null) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(max = availableHeight * 0.6f)
                                .dialogVerticalScroll(rememberScrollState()).padding(top = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            composer(availableHeight < 320.dp, narrow)
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun MessageStatus(
    pages: MessagePages<*>,
    availableHeight: Dp,
    emptyInbox: Boolean,
    feedback: @Composable () -> Unit,
    retry: (Long) -> Unit,
) {
    // Several failures can coexist. Keep the list and draft reachable even with the IME open.
    Column(
        Modifier.fillMaxWidth().heightIn(max = if (emptyInbox) availableHeight else availableHeight * 0.3f)
            .dialogVerticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val failed = pages.failedAt
        if (failed != null && !pages.loading) {
            ProfileListRetry(uiText(R.string.messages_load_failed)) { retry(failed) }
        }
        if (pages.busy) {
            Box(
                Modifier.fillMaxWidth().height(if (emptyInbox) YummySizes.actionSize else 36.dp),
                contentAlignment = Alignment.Center,
            ) { LoadingIndicator() }
        }
        feedback()
    }
}

private fun MessagePages<*>.showEmptyState(cursor: Long?) = items.isEmpty() && cursor == null && !busy && failedAt == null

@Composable
private fun MessagePageAction(pages: MessagePages<*>, onClick: () -> Unit) {
    CenteredListAction(
        text = uiText(if (pages.history) R.string.messages_older else R.string.messages_more),
        onClick = onClick,
        enabled = !pages.writing,
        loading = pages.loading,
    )
}

@Composable
private fun EmptyMessages(history: Boolean) {
    if (history) Text(uiText(R.string.messages_start))
    else Row(
        Modifier.fillMaxWidth().heightIn(min = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Icon(Icons.Default.Forum, null, Modifier.size(20.dp), tint = muted)
        Text(uiText(R.string.messages_empty), style = MaterialTheme.typography.bodyMedium, color = muted)
    }
}

@Composable
private fun <T> MessageList(
    pages: MessagePages<T>,
    modifier: Modifier,
    load: suspend (Long) -> Unit,
    stackActions: Boolean,
    row: @Composable (T, Modifier, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val next = pages.next
    LazyColumn(
        state = pages.list,
        modifier = modifier.fillMaxWidth().navigationScrollRegion(pages.list),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (pages.history && next != null) item {
            MessagePageAction(pages) { scope.launch { load(next) } }
        }
        if (pages.showEmptyState(next)) item { EmptyMessages(pages.history) }
        items(pages.items, key = pages.id) { item ->
            val id = pages.id(item)
            row(
                item,
                Modifier.navigationEntryFocus(pages.focusId == id)
                    .onFocusChanged { if (it.isFocused && pages.focusId == id) pages.focusId = null },
                stackActions,
            )
        }
        if (!pages.history && next != null) item {
            MessagePageAction(pages) { scope.launch { load(next) } }
        }
    }
}
