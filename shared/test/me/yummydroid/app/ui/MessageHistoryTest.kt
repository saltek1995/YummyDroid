package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.CommunityMessagePage
import me.yummydroid.app.data.PrivateMessage

class MessageHistoryTest {
    private fun message(id: Long, text: String = "Message $id") =
        PrivateMessage(id, text, id, outgoing = false, read = true, deleted = false, senderId = 7)

    private val current = listOf(message(10), message(20), message(30))

    @Test
    fun emptyStaleAndUnchangedPagesDoNotReplaceHistory() {
        val pages = listOf(
            emptyList(),
            listOf(message(10), message(20, "old")),
            current.takeLast(2),
        )
        for (page in pages) {
            assertNull(mergeLatestMessages(current, 10, CommunityMessagePage(page, 20), PrivateMessage::id))
        }
    }

    @Test
    fun editsAtTheSameBoundaryDoNotReopenExhaustedHistoryOrSignalNewMessages() {
        val edited = current.dropLast(1) + message(30, "edited")
        val update = assertNotNull(
            mergeLatestMessages(current, null, CommunityMessagePage(edited, 10), PrivateMessage::id),
        )
        assertEquals(edited, update.items)
        assertNull(update.next)
        assertFalse(update.hasNewMessages)
    }

    @Test
    fun overlapReplacesTheTailOnceAndKeepsTheCursorOfTheLoadedPrefix() {
        val tail = listOf(message(20, "edited"), message(30), message(40))
        val page = CommunityMessagePage(tail + message(40), 20)
        val update = assertNotNull(mergeLatestMessages(current, 10, page, PrivateMessage::id))
        assertEquals(current.take(1) + tail, update.items)
        assertEquals(10L, update.next)
        assertTrue(update.hasNewMessages)
    }

    @Test
    fun firstLoadAndGapsUseTheFreshPageAndOnlyPositiveCursors() {
        val latest = listOf(message(50), message(60))
        val page = CommunityMessagePage(latest, 50)
        for (history in listOf(emptyList(), current)) {
            val update = assertNotNull(mergeLatestMessages(history, null, page, PrivateMessage::id))
            assertEquals(latest, update.items)
            assertEquals(50L, update.next)
            assertTrue(update.hasNewMessages)
        }
        val end = assertNotNull(mergeLatestMessages(current, 10, page.copy(next = 0), PrivateMessage::id))
        assertNull(end.next)
    }
}
