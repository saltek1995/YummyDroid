package me.yummydroid.app.ui

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.CommentSnapshotStorage
import me.yummydroid.app.data.CommentSort
import me.yummydroid.app.data.CommentTarget
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopDiscussionStateTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun discussion(
        storage: CommentSnapshotStorage,
        target: CommentTarget = CommentTarget.Anime,
        beforeReplies: () -> Unit = {},
    ): AnimeDiscussionState {
        val api = offlineCommunityApi { request ->
            when ("${request.method} ${request.url.encodedPath}") {
                "GET /comments/${target.path}/7" ->
                    """{"comments":[{"id":4,"user_id":42,"text":"Root","children_count":1}]}"""
                "GET /comments/4/children" -> {
                    beforeReplies()
                    """{"comments":[{"id":6,"user_id":8,"text":"[spoiler]Reply[/spoiler]"}]}"""
                }
                "PATCH /comments/4" -> """{"id":4,"text":"Updated"}"""
                "DELETE /comments/4" -> "true"
                else -> throw AssertionError("Unexpected request")
            }
        }
        return AnimeDiscussionState(api, 7, "session", 42, target = target, snapshots = storage)
    }

    @Test
    fun previewKeepsTheLastPageUntilAnEmptyRefreshSucceeds() = runBlocking {
        var requests = 0
        val discussion = AnimeDiscussionState(offlineCommunityApi { request ->
            assertEquals("nice", request.url.queryParameter("sort"))
            assertEquals("0", request.url.queryParameter("skip"))
            when (++requests) {
                1 -> """{"comments":[{"id":4,"text":"Root"}]}"""
                2 -> throw IOException("offline")
                else -> """{"comments":[]}"""
            }
        }, 7, "session", 42)
        discussion.sortBy(CommentSort.Popular)
        discussion.draft = "Unsent"
        discussion.spoiler = true
        val original = discussion.feed
        original.load()
        discussion.refresh()
        assertSame(original, discussion.feed)
        assertEquals("Root", discussion.feed.rows.single().text)
        assertTrue(discussion.refreshFailed)
        assertFalse(discussion.refreshing)
        assertFalse(discussion.failed)

        discussion.refresh()
        assertTrue(discussion.feed.rows.isEmpty())
        assertFalse(discussion.refreshFailed)
        assertFalse(discussion.refreshing)
        assertEquals(CommentSort.Popular, discussion.order)
        assertEquals("Unsent", discussion.draft)
        assertTrue(discussion.spoiler)
        assertEquals(3, requests)
    }

    private class DelayedRefresh(failPending: Boolean) {
        val reads = AtomicInteger()
        val arrived = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        val api = offlineCommunityApi { request ->
            when {
                request.method == "POST" -> """{"comment":{"id":8,"text":"New"}}"""
                reads.incrementAndGet() == 2 -> {
                    arrived.complete(Unit)
                    check(finish.await(5, TimeUnit.SECONDS))
                    if (failPending) throw IOException("obsolete")
                    """{"comments":[{"id":5,"text":"Stale"}]}"""
                }
                reads.get() == 1 -> """{"comments":[{"id":4,"text":"Root"}]}"""
                else -> """{"comments":[{"id":8,"text":"New"}]}"""
            }
        }
    }

    @Test
    fun duplicateRefreshAndLateResponsesCannotOverrideSortPostOrReopening() = runBlocking {
        for (change in listOf("sort", "post", "reopen")) {
            val refresh = DelayedRefresh(failPending = change == "post")
            val discussion = AnimeDiscussionState(refresh.api, 7, "session", 42)
            discussion.feed.load()
            val pending = launch { discussion.refresh() }
            try {
                withTimeout(5_000) { refresh.arrived.await() }
                assertTrue(discussion.refreshing)
                discussion.refresh()
                assertEquals(2, refresh.reads.get())
                assertEquals("Root", discussion.feed.rows.single().text)
                when (change) {
                    "sort" -> discussion.sortBy(CommentSort.Popular)
                    "post" -> {
                        discussion.draft = "New"
                        discussion.send()
                    }
                    else -> {
                        pending.cancel()
                        discussion.refresh()
                    }
                }
                if (discussion.feed.loading) discussion.feed.load()
                assertFalse(discussion.refreshing)
                assertEquals(8L, discussion.feed.rows.single().id)
            } finally {
                refresh.finish.countDown()
            }
            pending.join()
            assertEquals(8L, discussion.feed.rows.single().id)
            assertFalse(discussion.refreshFailed)
            assertEquals(3, refresh.reads.get())
        }
    }

    @Test
    fun successfulRetryAndConfirmedChangesReplaceTheCopyWithoutDrafts() = runBlocking {
        val storage = CommentSnapshotStorage(temporary.root, 42)
        storage.setEnabled(true)
        var attempts = 0
        val discussion = discussion(storage) { if (++attempts == 1) throw IOException() }
        discussion.draft = "Unsent"
        discussion.feed.load()
        discussion.openThread(4)
        val thread = assertNotNull(discussion.thread)
        discussion.saveReadThread(thread, "Title")
        thread.load()
        assertTrue(thread.failed)
        discussion.saveReadThread(thread, "Title")
        assertTrue(storage.list().isEmpty())
        thread.loading = true
        thread.load()
        discussion.begin(DiscussionAction.Edit, 4)
        assertNotNull(discussion.editor).draft = "New draft"
        discussion.saveReadThread(thread, "Title")
        val saved = storage.list(7).single()
        assertEquals("Title", saved.animeTitle)
        assertEquals(4L, saved.rootId)
        assertEquals(listOf("Root", "Reply"), saved.comments.map { it.text })
        assertTrue(saved.comments.last().spoiler)

        assertNotNull(discussion.editor).draft = "Updated"
        discussion.submitEditor()
        discussion.saveReadThread(thread, "Title")
        assertEquals("Updated", storage.list().single().comments.first().text)
        discussion.begin(DiscussionAction.Delete, 4)
        discussion.submitEditor()
        discussion.saveReadThread(thread, "Title")
        val deleted = storage.list().single().comments
        assertTrue(deleted.first().deleted)
        assertEquals(listOf("", "Reply"), deleted.map { it.text })
    }

    @Test
    fun enablingClearingOrDisablingCannotReviveAnAlreadyOpenedThread() = runBlocking {
        val storage = CommentSnapshotStorage(temporary.root, 42)
        var attempts = 0
        val discussion = discussion(storage) { if (++attempts == 2) throw IOException() }
        discussion.feed.load()
        discussion.openThread(4)
        val disabled = assertNotNull(discussion.thread)
        disabled.load()
        storage.setEnabled(true)
        discussion.saveReadThread(disabled, "Title")
        assertTrue(storage.list().isEmpty())

        discussion.back()
        discussion.openThread(4)
        val retry = assertNotNull(discussion.thread)
        retry.load()
        assertTrue(retry.failed)
        storage.clear()
        retry.loading = true
        retry.load()
        assertFalse(retry.failed)
        discussion.saveReadThread(retry, "Title")
        assertTrue(storage.list().isEmpty())

        discussion.back()
        discussion.openThread(4)
        val current = assertNotNull(discussion.thread)
        current.load()
        discussion.saveReadThread(current, "Title")
        assertEquals(1, storage.list().size)
        storage.setEnabled(false)
        storage.setEnabled(true)
        discussion.saveReadThread(current, "Title")
        assertTrue(storage.list().isEmpty())
    }

    @Test
    fun postAndReviewThreadsAreExcludedEvenWhenTheIdsMatchAnAnime() = runBlocking {
        val storage = CommentSnapshotStorage(temporary.root, 42)
        storage.setEnabled(true)
        for (target in listOf(CommentTarget.Post, CommentTarget.Review)) {
            val discussion = discussion(storage, target)
            discussion.feed.load()
            discussion.openThread(4)
            val thread = assertNotNull(discussion.thread)
            thread.load()
            assertEquals(2, thread.rows.size)
            discussion.saveReadThread(thread, "Other")
        }
        assertTrue(storage.list().isEmpty())
    }

    @Test
    fun failedLocalWriteDoesNotBreakLiveReplies() = runBlocking {
        val storage = CommentSnapshotStorage(temporary.root, 42)
        storage.setEnabled(true)
        temporary.newFile("comment_threads")
        val discussion = discussion(storage)
        discussion.feed.load()
        discussion.openThread(4)
        val thread = assertNotNull(discussion.thread)
        thread.load()
        discussion.saveReadThread(thread, "Title")
        assertTrue(discussion.snapshotFailed)
        assertFalse(thread.failed)
        assertFalse(discussion.failed)
        assertEquals(listOf(4L, 6L), thread.rows.map { it.id })
    }
}
