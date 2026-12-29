package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.CommentTarget
import me.yummydroid.app.data.SocialDraft
import me.yummydroid.app.data.SocialDraftKey
import me.yummydroid.app.data.SocialDraftKind

class SocialDraftsTest {
    private val key = SocialDraftKey(17, SocialDraftKind.Message, 23)
    private val storage = mutableMapOf<SocialDraftKey, SocialDraft>()

    private fun CoroutineScope.drafts(
        beforeRead: suspend () -> Unit = {},
        beforeSave: suspend () -> Unit = {},
        beforeClear: suspend () -> Unit = {},
    ) = SocialDrafts(
        read = {
            beforeRead()
            storage[it]
        },
        save = { target, draft ->
            beforeSave()
            if (draft == null) storage.remove(target) else storage[target] = draft
        },
        clear = { target, sent ->
            beforeClear()
            val stored = storage[target]
            if (stored != null && stored.replyId == sent.replyId && stored.text.trim() == sent.text.trim()) {
                storage.remove(target)
                true
            } else false
        },
        scope = this,
    )

    private fun SocialDrafts.open(target: SocialDraftKey = key) = editor(target).also { attach(it) }

    @Test
    fun inlineAndDiscussionShareOneEditorUntilBothClose() = runBlocking {
        val anime = key.copy(kind = SocialDraftKind.AnimeComment)
        val drafts = drafts()
        val inline = drafts.open(anime)
        val discussion = drafts.open(anime)
        inline.change("draft")
        assertEquals("draft", discussion.text)
        drafts.detach(inline)
        discussion.change("latest")
        drafts.flushAndAwait()
        assertEquals(SocialDraft("latest"), storage[anime])
        discussion.submitted("draft")
        drafts.detach(discussion)
        assertEquals("latest", drafts.open(anime).text)
    }

    @Test
    fun commentConfirmationCannotClearRetypedTextOrAnEditorReopenedForTheSameDestination() = runBlocking {
        val anime = key.copy(kind = SocialDraftKind.AnimeComment)
        val drafts = drafts()
        val editor = drafts.open(anime)
        editor.change("review")
        val sending = editor.asCommentDraft()
        editor.change("revision")
        editor.change("review")
        drafts.flushAndAwait()
        sending.submitted("review")
        assertEquals("review", editor.text)
        val late = editor.asCommentDraft()
        drafts.detach(editor)
        val current = drafts.open(anime)
        late.submitted("review")
        assertEquals("review", current.text)
        assertEquals(SocialDraft("review"), storage[anime])
        current.asCommentDraft().submitted("review")
        assertNull(storage[anime])
    }

    @Test
    fun confirmationAfterCollapsingInlineCommentsClearsTheStoredVersion() = runBlocking {
        val anime = key.copy(kind = SocialDraftKind.AnimeComment)
        val drafts = drafts()
        val editor = drafts.open(anime)
        editor.change("review")
        val sending = editor.asCommentDraft()
        drafts.detach(editor)
        assertEquals(SocialDraft("review"), storage[anime])
        sending.submitted("review")
        assertNull(storage[anime])
    }

    @Test
    fun immediateSuccessClearsThePreviousVersionWithoutSavingTheSentText() = runBlocking {
        storage[key] = SocialDraft("unfinished", 8)
        val drafts = drafts(beforeSave = { throw AssertionError("Sent text should never be saved") })
        val editor = drafts.open()
        editor.change("  finished  ", 9)
        editor.submitted("finished", 9)
        assertEquals("", editor.text)
        assertNull(editor.replyId)
        drafts.detach(editor)
        assertNull(storage[key])
        assertEquals("", drafts.open().text)
    }

    @Test
    fun queuedSaveFinishesBeforeSuccessAndReopening() = runBlocking {
        val permitSave = CompletableDeferred<Unit>()
        val drafts = drafts(beforeSave = { permitSave.await() })
        val editor = drafts.open()
        editor.change("intermediate")
        editor.flush()
        editor.change("final")
        editor.submitted("final")
        drafts.detach(editor)
        val reopened = drafts.open()
        assertFalse(reopened.ready)
        permitSave.complete(Unit)
        coroutineContext.job.children.toList().joinAll()
        assertTrue(reopened.ready)
        assertEquals("", reopened.text)
        assertNull(storage[key])
    }

    @Test
    fun confirmationFromDetachedChatCannotClearTheReopenedEditor() = runBlocking {
        val drafts = drafts()
        val first = drafts.open()
        first.change("Answer", 7)
        drafts.detach(first)
        val current = drafts.open()
        first.clearSubmitted()
        assertEquals("Answer", current.text)
        assertEquals(7L, current.replyId)
        assertEquals(SocialDraft("Answer", 7), storage[key])
        current.clearSubmitted()
        assertEquals("", current.text)
        assertNull(current.replyId)
        assertNull(storage[key])
    }

    @Test
    fun successProtectsNewerTextAndTheSameTextForAnotherReply() = runBlocking {
        storage[key] = SocialDraft("sent", 8)
        val drafts = drafts()
        val editor = drafts.open()
        editor.change("sent", 9)
        editor.submitted("sent", 8)
        assertEquals("sent", editor.text)
        assertEquals(9L, editor.replyId)
        editor.flush()
        assertEquals(SocialDraft("sent", 9), storage[key])
        editor.change("next", 9)
        editor.submitted("sent", 9)
        drafts.detach(editor)
        assertEquals("next", drafts.open().text)
        assertEquals(SocialDraft("next", 9), storage[key])
    }

    @Test
    fun successDuringRestoreCannotClearAnIdenticalEditMadeWhileDiskClearIsPending() = runBlocking {
        storage[key] = SocialDraft("message", 8)
        val permitRead = CompletableDeferred<Unit>()
        val clearing = CompletableDeferred<Unit>()
        val permitClear = CompletableDeferred<Unit>()
        val drafts = drafts(
            beforeRead = { permitRead.await() },
            beforeClear = {
                clearing.complete(Unit)
                permitClear.await()
            },
        )
        val editor = drafts.open()
        drafts.submitted(key, SocialDraft("message", 8))
        permitRead.complete(Unit)
        withTimeout(5_000) { clearing.await() }
        assertEquals("", editor.text)
        editor.change("message", 8)
        permitClear.complete(Unit)
        drafts.detach(editor)
        val reopened = drafts.open()
        coroutineContext.job.children.toList().joinAll()
        assertEquals("message", editor.text)
        assertEquals("message", reopened.text)
        assertEquals(8L, reopened.replyId)
    }

    @Test
    fun successDoesNotRemoveAnotherWritersVersionOrAnotherRecipient() = runBlocking {
        val reply = SocialDraftKey(17, SocialDraftKind.Reply, 23, 12, 14, CommentTarget.Anime.name)
        val other = reply.copy(recipientId = 15)
        storage[reply] = SocialDraft("first version")
        storage[other] = SocialDraft("submitted")
        val drafts = drafts()
        val editor = drafts.open(reply)
        editor.change("submitted")
        storage[reply] = SocialDraft("another writer")
        editor.submitted("submitted")
        drafts.detach(editor)
        assertEquals("another writer", drafts.open(reply).text)
        assertEquals("submitted", drafts.open(other).text)
    }

    @Test
    fun failedReadLeavesTheUnreadDraftIntact() = runBlocking {
        storage[key] = SocialDraft("private")
        val drafts = drafts(beforeRead = { throw IOException() })
        val editor = drafts.open()
        assertTrue(editor.ready)
        assertTrue(editor.error)
        editor.change("new")
        editor.flush()
        editor.submitted("new")
        assertTrue(editor.error)
        drafts.detach(editor)
        assertEquals(SocialDraft("private"), storage[key])
    }

    @Test
    fun failedSaveDoesNotReplaceTheLastKnownStoredVersion() = runBlocking {
        storage[key] = SocialDraft("first")
        val drafts = drafts(beforeSave = { throw IOException() })
        val editor = drafts.open()
        editor.change("second")
        editor.flush()
        assertTrue(editor.error)
        editor.submitted("second")
        assertFalse(editor.error)
        assertNull(storage[key])
    }

    @Test
    fun failedClearReportsTheErrorUntilTheNextSuccessfulSave() = runBlocking {
        storage[key] = SocialDraft("first")
        val drafts = drafts(beforeClear = { throw IOException() })
        val editor = drafts.open()
        editor.change("sent")
        editor.submitted("sent")
        assertTrue(editor.error)
        assertEquals("", editor.text)
        assertEquals(SocialDraft("first"), storage[key])
        editor.change("next")
        editor.flush()
        assertFalse(editor.error)
        assertEquals(SocialDraft("next"), storage[key])
    }
}
