package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.CommentSort
import me.yummydroid.app.data.CommentTarget
import okio.Buffer

class DesktopCommentActionsTest {
    @Test
    fun directReplyUsesSelectedRootAndKeepsFeedDraftAndPositionOnFailureAndSuccess() = runBlocking {
        var attempts = 0
        val api = offlineCommunityApi { request ->
            assertEquals("Bearer session", request.header("Authorization"))
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /comments/post/31" -> """{"comments":[{"id":2,"user_id":4,"children_count":2},
                    {"id":7,"user_id":8,"text":"Selected","likes":5}]}"""
                "POST /comments/post/31" -> {
                    val payload = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
                    assertEquals("""{"text":"[spoiler]Reply[/spoiler]","parent_comment":7,"reply_to_comment":7}""", payload)
                    if (++attempts == 1) throw IOException()
                    """{"id":9,"user_id":42,"text":"[spoiler]Reply[/spoiler]"}"""
                }
                "GET /comments/7/children" -> """{"comments":[{"id":9,"user_id":42,"text":"[spoiler]Reply[/spoiler]"}]}"""
                else -> throw AssertionError("Unexpected request")
            }
        }
        val discussion = AnimeDiscussionState(api, 31, "session", 42, target = CommentTarget.Post)
        val feed = discussion.feed
        feed.load()
        val before = feed.rows
        discussion.draft = "New top-level comment"
        discussion.openThread(7)
        assertNull(discussion.thread)
        discussion.begin(DiscussionAction.Edit, 7)
        discussion.begin(DiscussionAction.Delete, 7)
        assertNull(discussion.editor)
        discussion.begin(DiscussionAction.Reply, 7)
        assertTrue(discussion.back())
        assertFalse(discussion.back())
        discussion.begin(DiscussionAction.Reply, 7)
        val reply = assertNotNull(discussion.editor)
        reply.draft = " Reply "
        reply.spoiler = true
        discussion.send()
        discussion.sortBy(CommentSort.Popular)
        discussion.openThread(2)
        assertNull(discussion.thread)
        discussion.submitEditor()
        assertTrue(discussion.failed)
        assertEquals(" Reply ", discussion.editor?.draft)
        assertTrue(reply.spoiler)
        assertEquals(before, feed.rows)
        discussion.submitEditor()
        assertFalse(discussion.failed)
        assertNull(discussion.editor)
        assertNull(discussion.thread)
        assertEquals(feed, discussion.feed)
        assertEquals(listOf(before.first(), before.last().copy(childrenCount = 1)), feed.rows)
        assertEquals("New top-level comment", discussion.draft)
        discussion.openThread(7)
        val thread = assertNotNull(discussion.thread)
        thread.load()
        assertEquals(listOf(7L, 9L), thread.rows.map { it.id })
        assertTrue(thread.rows.last().spoiler)
        assertTrue(discussion.back())
        assertFalse(discussion.back())
        assertEquals(2, attempts)
    }

    @Test
    fun ownerCanEditAndDeleteFromFeedWhileRepliesRemainAccessible() = runBlocking {
        val api = offlineCommunityApi { request ->
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /comments/review/31" -> """{"comments":[{"id":2,"user_id":4},
                    {"id":7,"user_id":42,"text":"[spoiler]Old[/spoiler]","children_count":1}]}"""
                "PATCH /comments/7" -> """{"id":7,"text":"Changed"}"""
                "DELETE /comments/7" -> "true"
                "GET /comments/7/children" -> """{"comments":[{"id":9,"user_id":8,"text":"Reply"}]}"""
                else -> throw AssertionError("Unexpected request")
            }
        }
        val discussion = AnimeDiscussionState(api, 31, "session", 42, target = CommentTarget.Review)
        discussion.feed.load()
        discussion.begin(DiscussionAction.Edit, 7)
        val editor = assertNotNull(discussion.editor)
        assertEquals("[spoiler]Old[/spoiler]", editor.draft)
        editor.draft = "Changed"
        discussion.submitEditor()
        assertEquals("Changed", discussion.feed.rows.last().text)
        assertNull(discussion.thread)
        discussion.begin(DiscussionAction.Delete, 7)
        assertTrue(discussion.back())
        assertFalse(discussion.feed.rows.last().deleted)
        discussion.begin(DiscussionAction.Delete, 7)
        discussion.submitEditor()
        assertNull(discussion.thread)
        assertTrue(discussion.feed.rows.last().deleted)
        assertEquals(1, discussion.feed.rows.last().childrenCount)
        discussion.begin(DiscussionAction.Reply, 7)
        assertNull(discussion.editor)
        discussion.openThread(7)
        val thread = assertNotNull(discussion.thread)
        thread.load()
        assertEquals("Reply", thread.rows.last().text)
    }

    @Test
    fun postAndReviewKeepTheirTargetForPagesRepliesAndNewComments() = runBlocking {
        for ((target, path) in listOf(CommentTarget.Post to "post", CommentTarget.Review to "review")) {
            var writes = 0
            val api = offlineCommunityApi { request ->
                assertEquals("Bearer session", request.header("Authorization"))
                when ("${request.method} ${request.url.encodedPath}") {
                    "GET /comments/$path/31" -> {
                        assertEquals("nice", request.url.queryParameter("sort"))
                        assertEquals("0", request.url.queryParameter("skip"))
                        """{"comments":[{"id":7,"user_id":8,"text":"Root","children_count":1}]}"""
                    }
                    "GET /comments/7/children" -> """{"comments":[{"id":9,"user_id":5,"text":"Reply"}]}"""
                    "PUT /comments/9/vote" -> """{"likes":2,"dislikes":1,"success":true}"""
                    "POST /comments/$path/31" -> {
                        val payload = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
                        if (++writes == 1) {
                            assertEquals("""{"text":"Answer","parent_comment":7,"reply_to_comment":9}""", payload)
                            """{"id":10,"user_id":42,"text":"Answer"}"""
                        } else {
                            assertEquals("""{"text":"[spoiler]Draft[/spoiler]"}""", payload)
                            """{"comment":{"id":11,"user_id":42,"text":"[spoiler]Draft[/spoiler]"}}"""
                        }
                    }
                    else -> throw AssertionError("Unexpected route")
                }
            }
            val discussion = AnimeDiscussionState(api, 31, "session", 42, target = target)
            discussion.sortBy(CommentSort.Popular)
            discussion.feed.load()
            discussion.draft = " Draft "
            discussion.spoiler = true
            discussion.openThread(7)
            val thread = assertNotNull(discussion.thread)
            thread.load()
            discussion.vote(9, 1)
            assertEquals(2L, thread.rows.last().likes)
            discussion.begin(DiscussionAction.Reply, 9)
            assertNotNull(discussion.editor).draft = "Answer"
            discussion.submitEditor()
            assertEquals(listOf(7L, 9L, 10L), thread.rows.map { it.id })
            assertEquals(2, discussion.feed.rows.single().childrenCount)
            assertTrue(discussion.back())
            discussion.send()
            assertEquals(CommentSort.New, discussion.order)
            assertEquals(11L, discussion.feed.rows.single().id)
            assertTrue(discussion.feed.rows.single().spoiler)
            assertEquals("", discussion.draft)
            assertEquals(2, writes)
        }
    }

    @Test
    fun reportMustBeConfirmedAndOnlyPositiveAcknowledgementPreventsRetry() = runBlocking {
        var claims = 0
        val api = offlineCommunityApi { request ->
            assertEquals("Bearer session", request.header("Authorization"))
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /comments/review/31" -> """{"comments":[{"id":1,"user_id":42},{"id":2,"user_id":0},
                    {"id":3,"user_id":8,"deleted_at":123},{"id":4,"user_id":8,"text":"other","children_count":1}]}"""
                "GET /comments/4/children" -> """{"comments":[{"id":5,"user_id":7,"text":"Reply"}]}"""
                "PUT /comments/4/claim" -> if (++claims == 1) "false" else "true"
                else -> throw AssertionError("Unexpected request")
            }
        }
        val discussion = AnimeDiscussionState(api, 31, "session", 42, target = CommentTarget.Review)
        discussion.feed.load()
        discussion.openActions(3)
        assertNull(discussion.panel)
        for (id in listOf(1L, 2L)) {
            discussion.openActions(id)
            discussion.requestReport()
            assertIs<CommentPanel.Menu>(discussion.panel)
            discussion.confirmReport()
            assertTrue(discussion.back())
        }
        discussion.openActions(4)
        discussion.requestReport()
        assertIs<CommentPanel.Report>(discussion.panel)
        assertTrue(discussion.back())
        discussion.confirmReport()
        assertEquals(0, claims)
        discussion.requestReport()
        discussion.confirmReport()
        assertTrue(discussion.failed)
        assertFalse(discussion.hasReported(4))
        assertIs<CommentPanel.Report>(discussion.panel)
        discussion.confirmReport()
        assertFalse(discussion.failed)
        assertTrue(discussion.hasReported(4))
        assertIs<CommentPanel.Menu>(discussion.panel)
        assertTrue(discussion.back())
        discussion.openThread(4)
        assertNotNull(discussion.thread).load()
        discussion.openActions(4)
        discussion.requestReport()
        assertIs<CommentPanel.Menu>(discussion.panel)
        discussion.confirmReport()
        assertEquals(2, claims)
    }

    @Test
    fun guestsCanReadVotersButCannotReportPostOrOpenHistory() = runBlocking {
        var reads = 0
        val api = offlineCommunityApi { request ->
            assertNull(request.header("Authorization"))
            assertEquals("GET", request.method)
            when (request.url.encodedPath) {
                "/comments/post/31" -> """{"comments":[{"id":7,"user_id":8,"likes":21}]}"""
                "/comments/7/vote/users" -> {
                    reads++
                    (1..21).joinToString(prefix = "[", postfix = "]") { """{"user_id":$it,"vote":1}""" }
                }
                else -> throw AssertionError("Unexpected request")
            }
        }
        val discussion = AnimeDiscussionState(api, 31, "  ", 42, target = CommentTarget.Post)
        discussion.feed.load()
        assertFalse(discussion.canPost)
        discussion.draft = "Draft"
        discussion.send()
        discussion.openThread(7)
        assertNull(discussion.thread)
        discussion.begin(DiscussionAction.Reply, 7)
        assertNull(discussion.editor)
        discussion.openActions(7)
        discussion.openHistory()
        discussion.requestReport()
        discussion.confirmReport()
        assertIs<CommentPanel.Menu>(discussion.panel)
        discussion.openVoters()
        val voters = assertIs<CommentPanel.Voters>(discussion.panel).records.feed
        voters.load()
        assertEquals(20, voters.rows.size)
        voters.load()
        assertEquals((1L..21L).toList(), voters.rows.map { it.value.userId })
        assertNull(voters.nextOffset)
        assertEquals(1, reads)
        assertTrue(discussion.back())
        assertIs<CommentPanel.Menu>(discussion.panel)
        assertTrue(discussion.back())
        assertEquals("Draft", discussion.draft)
        assertFalse(discussion.back())
    }

    @Test
    fun revisionPagesRetryAndKeepEveryChangeEvenWhenCommentIdsRepeat() = runBlocking {
        var reads = 0
        val api = offlineCommunityApi { request ->
            assertEquals("Bearer session", request.header("Authorization"))
            assertEquals("GET", request.method)
            when (request.url.encodedPath) {
                "/comments/anime/31" -> """{"comments":[{"id":7,"user_id":42}]}"""
                "/comments/7/history" -> {
                    if (++reads == 1) throw IOException()
                    (1..21).joinToString(prefix = "[", postfix = "]") {
                        """{"id":7,"old_text":"[spoiler]previous[/spoiler]","new_text":"change $it"}"""
                    }
                }
                else -> throw AssertionError("Unexpected request")
            }
        }
        val discussion = AnimeDiscussionState(api, 31, "session", 42)
        discussion.feed.load()
        discussion.openActions(7)
        discussion.openHistory()
        val history = assertIs<CommentPanel.History>(discussion.panel).records
        history.feed.load()
        assertTrue(history.feed.failed)
        assertFalse(history.unavailable)
        history.feed.load()
        assertFalse(history.feed.failed)
        assertEquals(20, history.feed.rows.size)
        history.feed.load()
        assertEquals((1..21).map { "change $it" }, history.feed.rows.map { it.value.current.text })
        assertTrue(history.feed.rows.all { it.value.previous?.spoiler == true })
        assertNull(history.feed.nextOffset)
        assertEquals(2, reads)
    }

    @Test
    fun restrictedAndExplicitlyEmptyRecordsHaveDifferentMessages() = runBlocking {
        val restricted = CommentRecords<Int> { null }
        val empty = CommentRecords<Int> { emptyList() }
        restricted.feed.load()
        empty.feed.load()
        assertTrue(restricted.unavailable)
        assertFalse(empty.unavailable)
    }
}
