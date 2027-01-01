package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.CommentBackend
import me.yummydroid.app.data.CommentRevision
import me.yummydroid.app.data.CommentSort
import me.yummydroid.app.data.CommentTarget
import me.yummydroid.app.data.CommentVoter

class InlineCommentPagingTest {
    @Test
    fun actionsReturnToTheSameMenuAndListForEveryDiscussionTarget() = runBlocking {
        val root = comment(7).copy(childrenCount = 1)
        val child = comment(9)
        for (target in CommentTarget.entries) {
            val backend = object : Backend({ _, _, _ -> listOf(root) }) {
                override suspend fun replies(id: Long) = listOf(child)
            }
            val discussion = AnimeDiscussionState(backend, 73, target)
            val feed = discussion.feed
            feed.load()
            discussion.draft = "Unsent"
            for (row in listOf(root, child)) {
                if (row == child) {
                    discussion.openThread(root.id)
                    assertNotNull(discussion.thread).load()
                }
                val source = discussion.thread ?: discussion.feed
                discussion.begin(DiscussionAction.Reply, row.id)
                val form = assertNotNull(discussion.editor)
                assertEquals(root.id, form.rootId)
                assertEquals(row.id, form.target.id)
                assertTrue(discussion.back())
                assertMenuRestored(discussion, row)
                assertSame(source, discussion.thread ?: discussion.feed)
                assertEquals("Unsent", discussion.draft)
            }
            assertTrue(discussion.back())
            assertNull(discussion.thread)
            assertSame(feed, discussion.feed)
            assertFalse(discussion.back())
        }
    }

    private fun assertMenuRestored(discussion: AnimeDiscussionState, row: AnimeComment) {
        discussion.openActions(row.id)
        for (action in CommentMenuAction.entries) {
            when (action) {
                CommentMenuAction.Voters -> discussion.openVoters()
                CommentMenuAction.History -> discussion.openHistory()
                CommentMenuAction.Report -> discussion.requestReport()
            }
            assertTrue(discussion.back())
            val menu = assertIs<CommentPanel.Menu>(discussion.panel)
            assertEquals(action, menu.preferred)
            assertEquals(row, menu.comment)
        }
        assertTrue(discussion.back())
        assertNull(discussion.panel)
    }

    @Test
    fun guestsCanInspectVotersButCannotOpenPrivateActionsOrWrite() = runBlocking {
        for (target in CommentTarget.entries) {
            val backend = object : Backend({ _, _, _ -> listOf(comment(7)) }) {
                override val signedIn = false
            }
            val discussion = AnimeDiscussionState(backend, 73, target)
            discussion.feed.load()
            assertNull(discussion.viewer)
            assertFalse(discussion.canPost)
            discussion.send("Unsent") { error("No acknowledgement") }
            discussion.requestPost("Unsent") { error("No guest write") }
            discussion.vote(7, 1)
            discussion.begin(DiscussionAction.Reply, 7)
            assertNull(discussion.editor)
            assertNull(discussion.error)
            discussion.openActions(7)
            discussion.openHistory()
            discussion.requestReport()
            assertIs<CommentPanel.Menu>(discussion.panel)
            discussion.openVoters()
            assertIs<CommentPanel.Voters>(discussion.panel)
            assertTrue(discussion.back())
            assertIs<CommentPanel.Menu>(discussion.panel)
            assertTrue(discussion.back())
            assertFalse(discussion.back())
        }
    }

    @Test
    fun onlyAConfirmedSendAcknowledgesTheOriginalDraftAndKeepsLaterTyping() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        val acknowledged = mutableListOf<String>()
        val backend = object : Backend({ _, _, _ -> emptyList() }) {
            override suspend fun post(
                target: CommentTarget, objectId: Long, text: String, parentId: Long?, replyTo: Long?,
            ): AnimeComment? {
                writes += text
                if (writes.size == 1) throw IOException("offline")
                started.complete(Unit)
                finish.await()
                return null
            }
        }
        val discussion = AnimeDiscussionState(backend, 73)
        discussion.spoiler = true
        val raw = "  Finale  "
        discussion.send(raw) { acknowledged += it }
        assertEquals(CommentFailure.Send, discussion.error)
        assertEquals(raw, discussion.draft)
        assertTrue(acknowledged.isEmpty())
        val retry = launch { discussion.send(raw) { acknowledged += it } }
        started.await()
        discussion.draft = "Next draft"
        discussion.send("Duplicate")
        finish.complete(Unit)
        retry.join()
        assertEquals(listOf("[spoiler]Finale[/spoiler]", "[spoiler]Finale[/spoiler]"), writes)
        assertEquals(listOf(raw), acknowledged)
        assertEquals("Next draft", discussion.draft)
        assertTrue(discussion.spoiler)
        assertNull(discussion.error)
        assertEquals(1, discussion.posted)
    }

    @Test
    fun retryUsesTheServerOffsetAndARepeatedPageStopsAutomaticPaging() = runBlocking {
        val calls = mutableListOf<Int>()
        val discussion = AnimeDiscussionState(Backend { sort, offset, limit ->
            assertEquals(CommentSort.New, sort)
            assertEquals(20, limit)
            calls += offset
            when (calls.size) {
                1 -> List(limit) { comment(if (it == 0) 0 else 1) }
                2 -> throw IOException("offline")
                else -> List(limit) { comment(if (it == 0) 1 else 2) }
            }
        }, 73)
        val feed = discussion.feed
        feed.load()
        assertEquals(listOf(1L), feed.rows.map { it.id })
        assertEquals(20, feed.nextOffset)
        feed.load()
        assertTrue(feed.failed)
        assertEquals(listOf(1L), feed.rows.map { it.id })
        assertEquals(20, feed.nextOffset)
        feed.load()
        assertFalse(feed.failed)
        assertEquals(listOf(1L, 2L), feed.rows.map { it.id })
        assertEquals(40, feed.nextOffset)
        feed.load()
        assertNull(feed.nextOffset)
        feed.load()
        assertEquals(listOf(0, 20, 20, 40), calls)
    }

    @Test
    fun sortingRestartsPagingWithoutClearingTheEditorOrLeakingThePreviousPage() = runBlocking {
        val discussion = AnimeDiscussionState(Backend { sort, offset, _ ->
            assertEquals(0, offset)
            listOf(comment(sort.ordinal + 1L))
        }, 73)
        discussion.draft = "Ending"
        discussion.spoiler = true
        for (sort in CommentSort.entries) {
            discussion.sortBy(sort)
            assertTrue(discussion.feed.rows.isEmpty())
            discussion.feed.load()
            assertEquals(sort.ordinal + 1L, discussion.feed.rows.single().id)
            assertNull(discussion.feed.nextOffset)
        }
        var body = ""
        discussion.requestPost(discussion.draft) { body = it }
        assertEquals("[spoiler]Ending[/spoiler]", body)
        discussion.draft = "Another draft"
        discussion.acknowledgePost(body, comment(10))
        discussion.acknowledgePost(body, comment(10))
        assertEquals("Another draft", discussion.draft)
        assertTrue(discussion.spoiler)
        assertEquals(1, discussion.posted)
        assertEquals(CommentSort.New, discussion.order)
        assertEquals(10L, discussion.feed.rows.single().id)
    }

    @Test
    fun returnFromDirectoryKeepsTheCursorAndPreviousPagesIfRefreshFailsHalfway() = runBlocking {
        var attempt = 0
        val discussion = AnimeDiscussionState(Backend { sort, offset, limit ->
            assertEquals(CommentSort.Popular, sort)
            if (offset == 0) attempt++
            if (attempt == 2 && offset == limit) throw IOException("offline")
            List(limit) { comment(offset.toLong() + it + 1).copy(text = "Version $attempt") }
        }, 73)
        discussion.sortBy(CommentSort.Popular)
        discussion.draft = "Unsent"
        discussion.feed.load()
        discussion.feed.load()
        val previous = discussion.feed
        discussion.refresh()
        assertTrue(discussion.refreshFailed)
        assertTrue(previous === discussion.feed)
        assertEquals(40, discussion.feed.nextOffset)
        discussion.refresh()
        assertFalse(discussion.refreshFailed)
        assertEquals(40, discussion.feed.rows.size)
        assertEquals(40, discussion.feed.nextOffset)
        assertEquals("Version 3", discussion.feed.rows.last().text)
        assertEquals("Unsent", discussion.draft)
    }

    private fun comment(id: Long) = AnimeComment(id, 1, "User", "", "Message $id", 0, 0, 0, 0)

    private open class Backend(
        private val load: suspend (CommentSort, Int, Int) -> List<AnimeComment>,
    ) : CommentBackend {
        override val viewer = 42L
        override val signedIn = true
        override suspend fun page(target: CommentTarget, objectId: Long, sort: CommentSort, offset: Int, limit: Int) =
            load(sort, offset, limit)
        override suspend fun replies(id: Long): List<AnimeComment> = error("No thread")
        override suspend fun voters(id: Long): List<CommentVoter>? = error("No votes")
        override suspend fun history(id: Long): List<CommentRevision>? = error("No edits")
        override suspend fun report(comment: AnimeComment) = error("No reports")
        override suspend fun post(
            target: CommentTarget, objectId: Long, text: String, parentId: Long?, replyTo: Long?,
        ): AnimeComment? = error("No post")
        override suspend fun edit(comment: AnimeComment, text: String): AnimeComment = error("No edits")
        override suspend fun delete(comment: AnimeComment) = error("No deletion")
        override suspend fun vote(comment: AnimeComment, value: Int): AnimeComment? = error("No votes")
    }
}
