package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.CommunityMessagePage
import me.yummydroid.app.data.PrivateMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class MessagePagesTest {
    @Test
    fun duplicateAndFilteredInboxPagesRetainTheNextOffsetWithoutReplayingStaleClicks() = runBlocking {
        val requests = mutableListOf<Long>()
        val inbox = MessagePages<Long>({ it }) { cursor ->
            requests += cursor
            when (cursor) {
                0L -> page(20, 1, 2, 1)
                20L -> page(40, 2, 1)
                40L -> page(60)
                60L -> page(20, 2, 3, 3)
                else -> error("Unexpected offset")
            }
        }
        inbox.load(0)
        inbox.load(20)
        assertEquals(40L, inbox.next)
        assertEquals(listOf(1L, 2L), inbox.items)
        inbox.load(20)
        inbox.load(40)
        assertEquals(60L, inbox.next)
        inbox.load(60)
        assertEquals(listOf(1L, 2L, 3L), inbox.items)
        assertEquals(3L, inbox.focusId)
        assertNull(inbox.next)
        inbox.load(20)
        assertEquals(listOf(0L, 20L, 40L, 60L), requests)
    }

    @Test
    fun historyPrependsOnlyNewMessagesAndStopsAtARepeatedCursor() = runBlocking {
        val thread = MessagePages<Long>({ it }, history = true) { cursor ->
            when (cursor) {
                0L -> page(30, 30, 31)
                30L -> page(20, 30)
                20L -> page(20, 12, 14, 14, 30)
                else -> error("Unexpected cursor")
            }
        }
        thread.load(0)
        assertEquals(31L, thread.focusId)
        thread.load(30)
        assertEquals(20L, thread.next)
        thread.load(20)
        assertEquals(listOf(12L, 14L, 30L, 31L), thread.items)
        assertEquals(14L, thread.focusId)
        assertEquals(1, thread.refreshCount)
        assertNull(thread.next)
    }

    @Test
    fun aFailedRefreshPreservesTheCurrentPageUntilRetrySucceeds() = runBlocking {
        var refresh = 0
        val inbox = MessagePages<Long>({ it }) { cursor ->
            if (cursor != 0L) page(40, 2) else when (++refresh) {
                1 -> page(20, 1)
                2 -> throw IOException()
                else -> page(0, 3)
            }
        }
        inbox.load(0)
        inbox.load(20)
        inbox.load(0)
        assertEquals(listOf(1L, 2L), inbox.items)
        assertEquals(40L, inbox.next)
        assertEquals(0L, inbox.failedAt)
        assertEquals(1, inbox.refreshCount)
        inbox.load(checkNotNull(inbox.failedAt))
        assertNull(inbox.failedAt)
        assertNull(inbox.next)
        assertEquals(2, inbox.refreshCount)
        assertEquals(listOf(3L), inbox.items)
        assertEquals(3L, inbox.focusId)
    }

    @Test
    fun cancellationRejectsALateResultAndKeepsTheFailedPageRetryable() = runBlocking {
        var attempts = 0
        val inbox = MessagePages<Long>({ it }) { cursor ->
            if (cursor == 0L) return@MessagePages page(20, 1)
            when (++attempts) {
                1 -> throw IOException()
                2 -> try {
                    awaitCancellation()
                } catch (_: CancellationException) {
                    page(null, 99)
                }
                else -> page(null, 2)
            }
        }
        inbox.load(0)
        inbox.load(20)
        assertEquals(20L, inbox.failedAt)
        val retry = launch(start = CoroutineStart.UNDISPATCHED) { inbox.load(20) }
        assertTrue(inbox.busy)
        inbox.load(20)
        retry.cancelAndJoin()
        assertFalse(inbox.busy)
        assertEquals(listOf(1L), inbox.items)
        assertEquals(20L, inbox.next)
        assertEquals(20L, inbox.failedAt)
        inbox.load(20)
        assertEquals(listOf(1L, 2L), inbox.items)
        assertNull(inbox.failedAt)
        assertEquals(3, attempts)
    }

    @Test
    fun explicitHistoryRefreshKeepsTheLoadedPrefixAndStillFocusesTheNewestMessage() = runBlocking {
        var refresh = 0
        val thread = MessagePages(PrivateMessage::id, history = true) { cursor ->
            if (cursor != 0L) messages(10, 10, 11)
            else if (++refresh == 1) messages(30, 30, 31)
            else messages(31, 31, 32)
        }
        thread.load(0)
        thread.load(30)
        thread.load(0)
        assertEquals(listOf(10L, 11L, 30L, 31L, 32L), thread.items.map { it.id })
        assertEquals(10L, thread.next)
        assertEquals(32L, thread.focusId)
        assertEquals(2, thread.refreshCount)
    }

    @Test
    fun anOverlappingPollDoesNotReopenExhaustedHistory() = runBlocking {
        val thread = MessagePages(PrivateMessage::id, history = true) { cursor ->
            if (cursor == 0L) messages(30, 30, 31) else CommunityMessagePage(emptyList(), null)
        }
        thread.load(0)
        thread.load(30)
        assertNull(thread.next)
        thread.mergeLatest(messages(30, 30, 31, 32))
        assertEquals(32L, thread.items.last().id)
        assertNull(thread.next)
    }

    @Test
    fun pollingKeepsContiguousHistoryAndUsesTheFreshCursorAfterAGap() = runBlocking {
        val thread = MessagePages(PrivateMessage::id, history = true) { cursor ->
            if (cursor == 0L) messages(30, 30, 31) else messages(10, 10, 11)
        }
        thread.load(0)
        thread.load(30)
        thread.mergeLatest(messages(31, 31, 32))
        assertEquals(listOf(10L, 11L, 30L, 31L, 32L), thread.items.map { it.id })
        assertEquals(10L, thread.next)
        thread.mergeLatest(messages(2, 2, 3))
        assertEquals(32L, thread.items.last().id)
        assertEquals(2, thread.refreshCount)
        thread.mergeLatest(messages(90, 90, 91))
        assertEquals(listOf(90L, 91L), thread.items.map { it.id })
        assertEquals(90L, thread.next)
        assertEquals(3, thread.refreshCount)
    }

    private fun page(next: Long?, vararg ids: Long) = CommunityMessagePage(ids.toList(), next)

    private fun messages(next: Long, vararg ids: Long) = CommunityMessagePage(
        ids.map { PrivateMessage(it, "Message $it", it, outgoing = false, read = true, deleted = false, senderId = 7) },
        next,
    )
}
