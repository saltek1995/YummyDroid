package me.yummydroid.app.ui

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import me.yummydroid.app.data.CommunityDialog
import me.yummydroid.app.data.MessageSession
import me.yummydroid.app.data.PrivateMessage
import me.yummydroid.app.data.SocialDraft
import me.yummydroid.app.data.deletePrivateMessage
import me.yummydroid.app.data.editPrivateMessage
import me.yummydroid.app.data.getCommunityDialogs
import me.yummydroid.app.data.getPrivateDialogStatus
import me.yummydroid.app.data.getPrivateMessages
import me.yummydroid.app.data.markPrivateMessagesRead
import me.yummydroid.app.data.reportPrivateMessage
import me.yummydroid.app.data.restorePrivateMessage
import me.yummydroid.app.data.sendPrivateMessage
import me.yummydroid.app.data.setPrivateDialogBlocked

internal class ChatInbox(
    val session: MessageSession,
    val onRead: (Int) -> Unit = {},
    val isVisible: () -> Boolean = { true },
) {
    val pages = MessagePages(CommunityDialog::userId) { offset -> session.getCommunityDialogs(offset) }
    val dialogs get() = pages.items
    val next get() = pages.next
    val failedAt get() = pages.failedAt
    val readThrough = mutableMapOf<Long, Long>()
    private val drafts = mutableMapOf<Long, ChatDraft>()

    fun draft(userId: Long): ChatDraft = drafts.getOrPut(userId) { InMemoryChatDraft() }

    suspend fun load(offset: Long = 0) = pages.load(offset)

    fun update(peer: CommunityDialog, latest: PrivateMessage? = null, sent: Boolean = false) {
        val updated = if (latest == null) peer else peer.copy(
            date = latest.date.takeIf { it > 0 } ?: peer.date, preview = latest.text, deleted = latest.deleted,
        )
        pages.items = if (sent) {
            listOf(updated) + dialogs.filterNot { it.userId == updated.userId }
        } else {
            dialogs.map { if (it.userId == updated.userId) updated else it }.sortedByDescending { it.date }
        }
    }

    fun restoreFocus(userId: Long) {
        val index = dialogs.indexOfFirst { it.userId == userId }
        if (index < 0) return
        pages.focusId = userId
        if (pages.list.layoutInfo.visibleItemsInfo.none { it.index == index }) pages.list.requestScrollToItem(index)
    }
}

internal interface ChatDraft {
    val ready: Boolean
    val error: Boolean
    val value: SocialDraft
    val text get() = value.text
    val replyId get() = value.replyId
    fun change(text: String, replyId: Long? = null)
    fun clearSubmitted() = change("")
}

private class InMemoryChatDraft : ChatDraft {
    override val ready = true
    override val error = false
    override var value by mutableStateOf(SocialDraft(""))
        private set

    override fun change(text: String, replyId: Long?) {
        value = SocialDraft(text, replyId)
    }
}

internal sealed interface MessageAction {
    data class Edit(val message: PrivateMessage) : MessageAction
    data class Delete(val message: PrivateMessage) : MessageAction
    data class Restore(val message: PrivateMessage) : MessageAction
    data class Report(val message: PrivateMessage) : MessageAction
    data class Block(val blocked: Boolean) : MessageAction
}

internal class ChatConversation(
    private val inbox: ChatInbox,
    initialPeer: CommunityDialog,
    draftEditor: ChatDraft? = null,
) {
    private val session = inbox.session
    private val userId = initialPeer.userId
    val editor = draftEditor ?: inbox.draft(userId)
    val pages = MessagePages(PrivateMessage::id, history = true) { cursor -> session.getPrivateMessages(userId, cursor) }
    val messages get() = pages.items
    val byId by derivedStateOf { messages.associateBy { it.id } }
    val next get() = pages.next
    val failedAt get() = pages.failedAt
    val writing get() = pages.writing
    var peer by mutableStateOf(initialPeer)
        private set
    var ready by mutableStateOf(false)
        private set
    var checkingStatus by mutableStateOf(false)
        private set
    var statusFailed by mutableStateOf(false)
        private set
    var readFailed by mutableStateOf(false)
        private set
    var sendFailed by mutableStateOf(false)
        private set
    var action by mutableStateOf<MessageAction?>(null)
        private set
    var editText by mutableStateOf("")
    var changeFailed by mutableStateOf(false)
        private set
    var reported by mutableStateOf(emptySet<Long>())
        private set
    private var revision = 0
    private var reading = false

    var draft: String
        get() = editor.text
        set(value) = editor.change(value, editor.replyId)

    // Keep a selected quote across a gap in history. A restored ID on its own is not enough to send.
    private var selectedQuote by mutableStateOf<PrivateMessage?>(null)
    var reply: PrivateMessage?
        get() = editor.replyId?.let { id -> byId[id] ?: selectedQuote?.takeIf { it.id == id } }
        set(value) {
            selectedQuote = value
            editor.change(draft, value?.id)
        }

    val busy get() = pages.busy || checkingStatus
    val canSend get() = ready && editor.ready && !statusFailed && !busy && peer.blocked != true && action == null &&
        draft.isNotBlank() && reply?.id == editor.replyId && reply?.deleted != true
    val canBlock get() = userId != session.profileId && peer.blocked != null && !statusFailed
    val canConfirm get() = action != null && !busy && (action !is MessageAction.Edit || editText.isNotBlank())
    private val canPoll get() = ready && !statusFailed && !busy && action == null && failedAt == null && peer.blocked != true

    suspend fun load(cursor: Long = 0) {
        if (checkingStatus || !pages.canLoad(cursor)) return
        revision++
        if (cursor != 0L) {
            pages.load(cursor)
            return
        }
        // A blocked peer can have unavailable history. Both requests must be able to fail independently.
        coroutineScope {
            if (userId != session.profileId && (peer.blocked == null || ready)) {
                launch(start = CoroutineStart.UNDISPATCHED) { checkStatus() }
            }
            selectedQuote = reply
            pages.load(0)
        }
        ready = true
        if (failedAt != null) return
        updatePreview()
        markRead()
    }

    suspend fun checkStatus() {
        if (checkingStatus || userId == session.profileId) return
        val previousFailure = statusFailed
        checkingStatus = true
        statusFailed = false
        try {
            session.getPrivateDialogStatus(userId)?.let {
                peer = peer.copy(blocked = it.blocked, unreadCount = it.unreadCount)
                inbox.update(peer, messages.lastOrNull())
            }
        } catch (cancelled: CancellationException) {
            statusFailed = previousFailure
            throw cancelled
        } catch (_: Exception) {
            statusFailed = true
        } finally {
            checkingStatus = false
        }
    }

    // Polling must never overwrite a foreground change or pull a reader out of older history.
    suspend fun poll(onNew: () -> Unit = {}, atLatest: () -> Boolean) {
        if (!canPoll || !atLatest()) return
        val before = revision
        val page = fetchForPoll() ?: return
        if (revision != before || !canPoll || !atLatest()) return
        selectedQuote = reply
        if (pages.mergeLatest(page)) onNew()
        updatePreview()
        markRead()
    }

    private suspend fun fetchForPoll() = try {
        pages.fetch(0)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun updatePreview() {
        val latest = messages.lastOrNull() ?: return
        if (!statusFailed && peer.blocked == null && userId != session.profileId) peer = peer.copy(blocked = false)
        inbox.update(peer, latest)
    }

    suspend fun markRead() {
        if (reading || !inbox.isVisible()) return
        val latest = messages.lastOrNull()?.id ?: return
        val previous = inbox.readThrough[userId] ?: 0L
        val count = unreadCount(previous)
        if (latest > previous && count > 0) {
            if (!sendReceipt()) return
            inbox.readThrough[userId] = latest
            inbox.onRead(count)
        }
        readFailed = false
        if (peer.unreadCount > 0) {
            peer = peer.copy(unreadCount = 0)
            inbox.update(peer, messages.lastOrNull())
        }
    }

    private fun unreadCount(previous: Long): Int {
        val unread = messages.count { !it.outgoing && !it.read && it.id > previous }
        // A receipt covers the entire dialog, including messages before this page. Ignore stale counts on overlap.
        return if (messages.first().id > previous) maxOf(peer.unreadCount, unread) else unread
    }

    private suspend fun sendReceipt(): Boolean {
        reading = true
        try {
            session.markPrivateMessagesRead(userId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            readFailed = true
            return false
        } finally {
            reading = false
        }
        return true
    }

    suspend fun send(): Boolean {
        if (!canSend) return false
        val submitted = editor.value
        val quote = reply
        pages.writing = true
        revision++
        sendFailed = false
        try {
            val sent = session.sendPrivateMessage(userId, submitted.text, quote)
            pages.items = (messages + sent).distinctBy { it.id }
            if (userId != session.profileId) peer = peer.copy(blocked = false)
            inbox.update(peer, sent, sent = true)
            // Editing and then retyping the same text creates a new draft, even for the same quote.
            if (editor.value === submitted) editor.clearSubmitted()
            if (editor.replyId == null) selectedQuote = null
            pages.showNewest()
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            sendFailed = true
            return false
        } finally {
            pages.writing = false
        }
    }

    fun prompt(next: MessageAction?) {
        if (writing) return
        action = next
        changeFailed = false
        editText = (next as? MessageAction.Edit)?.message?.rawText.orEmpty()
    }

    suspend fun confirm() {
        val current = action ?: return
        if (!canConfirm) return
        revision++
        pages.writing = true
        changeFailed = false
        try {
            when (current) {
                is MessageAction.Edit -> replace(session.editPrivateMessage(current.message, editText))
                is MessageAction.Delete -> replace(session.deletePrivateMessage(current.message))
                is MessageAction.Restore -> replace(session.restorePrivateMessage(current.message))
                is MessageAction.Report -> {
                    session.reportPrivateMessage(userId, current.message)
                    reported += current.message.id
                }
                is MessageAction.Block -> {
                    session.setPrivateDialogBlocked(userId, current.blocked)
                    peer = peer.copy(blocked = current.blocked)
                    inbox.update(peer, messages.lastOrNull())
                }
            }
            action = null
            editText = ""
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            changeFailed = true
        } finally {
            pages.writing = false
        }
    }

    private fun replace(changed: PrivateMessage) {
        pages.items = messages.map { if (it.id == changed.id) changed else it }
        if (editor.replyId == changed.id) reply = changed.takeUnless { it.deleted }
        if (messages.lastOrNull()?.id == changed.id) inbox.update(peer, changed)
        pages.focusId = changed.id
    }
}
