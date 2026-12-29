package me.yummydroid.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters

class ClientHistoryBrowseTest {
    private val first = Anime(
        id = 1, title = "First", description = "", posterUrl = "", animeUrl = "", year = null,
        rating = null, views = 0, status = "", type = "", genres = emptyList(), blockedIn = emptyList(),
    )
    private val owner = ContentContext(42, 3)
    private fun input(context: ContentContext = owner, term: String = "Other") =
        context.historyRequest(LoadState.Ready(listOf(first)), term, BrowseFilters())

    @Test
    fun reprojectingWhileWaitingForMetadataUsesTheSameRequest() = runBlocking<Unit> {
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val results = mutableListOf<HistoryBrowseResult>()
        val loading = mutableListOf<Boolean>()
        val session = ClientHistoryBrowse(this, onResult = { results += it }, onLoading = { loading += it })
        session.update(input(), false) { ids, _, _ ->
            assertEquals(setOf(1L), ids)
            arrived.complete(Unit)
            release.await()
            listOf(first)
        }
        try {
            withTimeout(3_000) { arrived.await() }
            session.update(input(), true) { _, _, _ -> throw AssertionError("Repeated in-flight lookup") }
        } finally {
            release.complete(Unit)
        }
        yield()
        assertEquals(listOf(first), results.single().content.readyListOrEmpty())
        assertEquals(listOf(true, false), loading)
    }

    @Test
    fun obsoleteTransportCannotDelayTheNextViewerOrPublishIntoItsSnapshot() = runBlocking<Unit> {
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val results = mutableListOf<HistoryBrowseResult>()
        val session = ClientHistoryBrowse(this, onResult = { results += it })
        session.update(input(), false) { _, _, _ ->
            arrived.complete(Unit)
            withContext(NonCancellable) { release.await() }
            emptyList()
        }
        val next = input(ContentContext(7, 4), "First")
        try {
            withTimeout(3_000) { arrived.await() }
            session.update(next, false) { _, _, _ -> throw AssertionError("Local query used network") }
            assertEquals(next, results.single().request)
        } finally {
            release.complete(Unit)
        }
        yield()
        assertEquals(next, session.result?.request)
        assertEquals(1, results.size)
    }

    @Test
    fun errorsBelongToTheirExactQueryAndRetryClearsTheFailure() = runBlocking<Unit> {
        val failed = CompletableDeferred<Unit>()
        val session = ClientHistoryBrowse(this, onResult = { failed.complete(Unit) })
        session.update(input(), false) { _, _, _ -> error("offline") }
        withTimeout(3_000) { failed.await() }
        assertNotNull(input().filterError(session.result))
        assertNull(input(term = "First").filterError(session.result))
        assertNull(input().copy(revision = 1).filterError(session.result))
        session.update(input(), false) { _, _, _ -> listOf(first) }
        assertNull(input().filterError(session.result))
        assertFalse(session.result?.content?.readyListOrEmpty().isNullOrEmpty())
        session.invalidate()
        assertNull(session.result)
    }
}
