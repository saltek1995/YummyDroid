package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.data.CommentTarget
import me.yummydroid.app.data.SocialDraft
import me.yummydroid.app.data.SocialDraftKey
import me.yummydroid.app.data.SocialDraftKind
import me.yummydroid.app.data.SocialDraftStorage

internal val LocalSocialDrafts = staticCompositionLocalOf<SocialDrafts?> { null }

// Main-thread ownership. The same comment may be edited on a page and in its discussion.
// Serialize the file operations, including the last write on disposal before a new read.
internal class SocialDrafts(
    private val read: suspend (SocialDraftKey) -> SocialDraft?,
    private val save: suspend (SocialDraftKey, SocialDraft?) -> Unit,
    private val clear: suspend (SocialDraftKey, SocialDraft) -> Boolean,
    internal val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    constructor(storage: SocialDraftStorage) : this(storage::read, storage::save, storage::clearSubmitted)

    private val operations = Mutex()
    private val editors = mutableMapOf<SocialDraftKey, SocialDraftEditor>()

    fun editor(key: SocialDraftKey) = editors.getOrPut(key) { SocialDraftEditor(key, this) }

    fun attach(editor: SocialDraftEditor) {
        editors[editor.key] = editor
        if (editor.views++ != 0 || editor.ready) return
        enqueue(editor) { editor.restore(read(editor.key)) }
    }

    fun detach(editor: SocialDraftEditor) {
        if (--editor.views != 0) return
        editor.flush()
        if (editors[editor.key] === editor) editors.remove(editor.key)
    }

    // On desktop the event loop can stop immediately after closing the last window.
    suspend fun flushAndAwait() {
        editors.values.forEach { it.flush() }
        operations.withLock { /* All earlier file operations have finished. */ }
    }

    private fun enqueue(editor: SocialDraftEditor?, operation: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            operations.withLock {
                try {
                    operation()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    editor?.failed()
                }
            }
        }
    }

    fun persist(editor: SocialDraftEditor, content: SocialDraft) {
        enqueue(editor) {
            save(editor.key, content.takeIf { it.text.isNotEmpty() })
            editor.saved(content)
        }
    }

    fun submitted(key: SocialDraftKey, content: SocialDraft, source: SocialDraftEditor? = null) {
        val editor = editors[key]
        if (source != null && editor != null && editor !== source) return
        val matched = editor?.acknowledge(content) == true
        enqueue(editor) {
            // A quick send can beat the debounce. Compare against the version this editor
            // actually stored, including any saves that were still queued at submission.
            val expected = if (matched) editor.stored ?: content else content
            if (clear(key, expected)) editor?.saved(SocialDraft(""))
        }
    }
}

internal class SocialDraftEditor(
    internal val key: SocialDraftKey,
    private val owner: SocialDrafts?,
    initial: SocialDraft = SocialDraft(""),
) : ChatDraft {
    internal var views = 0
    override var ready by mutableStateOf(owner == null)
        private set
    override var error by mutableStateOf(false)
        private set
    override var value by mutableStateOf(initial)
        private set
    private var pending: Job? = null
    private var readable = true
    internal var stored: SocialDraft? = null
        private set
    private val submittedWhileRestoring = mutableListOf<SocialDraft>()

    internal fun restore(draft: SocialDraft?) {
        stored = draft
        if (draft != null) value = draft
        ready = true
        // Apply confirmations before typing becomes possible, even if clearing disk is slow.
        submittedWhileRestoring.forEach { acknowledge(it) }
        submittedWhileRestoring.clear()
    }

    internal fun failed() {
        // Keep typing possible on a locked device, without replacing an unreadable draft.
        if (!ready) {
            readable = false
            submittedWhileRestoring.clear()
        }
        error = true
        ready = true
    }

    internal fun saved(content: SocialDraft) {
        stored = content.takeIf { it.text.isNotEmpty() }
        if (value == content) error = !readable
    }

    override fun change(text: String, replyId: Long?) {
        if (!ready) return
        val updated = SocialDraft(text, replyId)
        if (updated == value) return
        value = updated
        if (owner == null || !readable) return
        pending?.cancel()
        pending = owner.scope.launch {
            delay(300)
            pending = null
            owner.persist(this@SocialDraftEditor, updated)
        }
    }

    fun flush() {
        pending?.cancel() ?: return
        pending = null
        owner?.persist(this, value)
    }

    internal fun acknowledge(sent: SocialDraft): Boolean {
        if (!ready) {
            submittedWhileRestoring += sent
            return false
        }
        if (!value.matchesSubmission(sent)) return false
        pending?.cancel()
        pending = null
        value = SocialDraft("")
        error = !readable
        return true
    }

    fun submitted(text: String, replyId: Long? = null) {
        val sent = SocialDraft(text, replyId)
        if (owner == null) acknowledge(sent) else owner.submitted(key, sent, source = this)
    }

    override fun clearSubmitted() {
        if (owner == null) acknowledge(value) else owner.submitted(key, value, source = this)
    }
}

@Composable
internal fun rememberSocialDraft(key: SocialDraftKey): SocialDraftEditor {
    val owner = LocalSocialDrafts.current
    if (owner == null) {
        val saver = remember(key) {
            listSaver<SocialDraftEditor, Any>(
                save = { listOf(it.text, it.replyId ?: 0L) },
                restore = { SocialDraftEditor(key, null, SocialDraft(it[0] as String, (it[1] as Long).takeIf { id -> id > 0 })) },
            )
        }
        return rememberSaveable(key, saver = saver) { SocialDraftEditor(key, null) }
    }
    val editor = remember(owner, key) { owner.editor(key) }
    DisposableEffect(owner, editor) {
        owner.attach(editor)
        onDispose { owner.detach(editor) }
    }
    SocialDraftLifecycle(editor)
    return editor
}

@Composable
internal fun rememberCommentDraft(key: SocialDraftKey): CommentDraft = rememberSocialDraft(key).asCommentDraft()

internal fun SocialDraftEditor.asCommentDraft(): CommentDraft {
    val version = value
    return CommentDraft(text, ready, error, { change(it) }) { sent ->
        // Typing the same text again while the request is in flight creates a different version.
        if (value === version) submitted(sent)
    }
}

@Composable
internal fun AnimeDiscussionState.commentDraft(rootId: Long? = null, recipient: Long? = null): CommentDraft? {
    val owner = viewer ?: return null
    val key = when {
        recipient != null -> SocialDraftKey(
            owner, SocialDraftKind.Reply, objectId, threadId = checkNotNull(rootId),
            recipientId = recipient, target = target.name,
        )
        target == CommentTarget.Anime -> SocialDraftKey(owner, SocialDraftKind.AnimeComment, objectId)
        else -> SocialDraftKey(owner, SocialDraftKind.Discussion, objectId, target = target.name)
    }
    return rememberCommentDraft(key)
}
