package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark

class ClientCardMarksTest {
    private val watched = UserAnimeMark(list = UserAnimeListMark.Watched)
    private val favorite = UserAnimeMark(isFavorite = true)

    @Test
    fun concurrentConsumersShareOneResponseAndHonorEditsDuringLoading() = runBlocking {
        var requests = 0
        val response = CompletableDeferred<Map<Long, UserAnimeMark>>()
        var visible = CardMarksSnapshot()
        val cards = ClientCardMarks({ CardMarksViewer(42, 0) }, { visible = it }, {
            requests++
            response.await()
        })
        val readers = List(3) { launch(start = CoroutineStart.UNDISPATCHED) { cards.synchronize() } }
        cards.recordMark(42, 3, LoadState.Ready(favorite))
        cards.recordMark(42, 4, LoadState.Ready(null))
        response.complete(mapOf(3L to watched, 4L to favorite, 5L to watched))
        readers.forEach { it.join() }
        assertEquals(1, requests)
        assertTrue(visible.complete)
        assertEquals(mapOf(3L to favorite, 5L to watched), visible.marks)
    }

    @Test
    fun aNewerFullLibraryIndexSupersedesAPendingStartupRequest() = runBlocking {
        val response = CompletableDeferred<Map<Long, UserAnimeMark>>()
        var visible = CardMarksSnapshot()
        val cards = ClientCardMarks({ CardMarksViewer(42, 5) }, { visible = it }, { response.await() })
        val startup = launch(start = CoroutineStart.UNDISPATCHED) { cards.synchronize() }
        cards.beginIndex(42, 5)(mapOf(1L to watched))
        response.complete(mapOf(2L to favorite))
        startup.join()
        assertTrue(visible.ready)
        assertEquals(mapOf(1L to watched), visible.marks)
    }

    @Test
    fun anotherSessionOfTheSameViewerReleasesOldWaitersAndDiscardsOldPages() = runBlocking {
        val first = CompletableDeferred<Map<Long, UserAnimeMark>>()
        var viewer = CardMarksViewer(42, 1)
        var visible = CardMarksSnapshot()
        val cards = ClientCardMarks({ viewer }, { visible = it }, {
            if (viewer.revision == 1L) first.await() else mapOf(2L to watched)
        })
        val old = launch(start = CoroutineStart.UNDISPATCHED) { cards.synchronize() }
        cards.recordMark(42, 3, LoadState.Ready(favorite))
        val oldLibrary = cards.beginIndex(42, 1)
        viewer = viewer.copy(revision = 2)
        cards.bindViewer()
        assertFalse(visible.complete)
        assertTrue(visible.marks.isEmpty())
        cards.synchronize()
        oldLibrary(mapOf(9L to watched))
        first.complete(mapOf(1L to watched))
        old.join()
        assertEquals(mapOf(2L to watched), visible.marks)
        viewer = CardMarksViewer(null, 3)
        cards.synchronize()
        cards.beginIndex(42, 2)(mapOf(4L to favorite))
        assertTrue(visible.ready)
        assertTrue(visible.marks.isEmpty())
    }

    @Test
    fun newerRequestsSeeChangesFromOtherDevicesButCannotReplacePendingEdits() {
        var visible = CardMarksSnapshot()
        val cards = ClientCardMarks({ CardMarksViewer(42, 1) }, { visible = it }, { emptyMap() })
        cards.recordMark(42, 1, LoadState.Ready(watched))
        cards.recordMark(42, 2, LoadState.Ready(favorite), LoadState.Ready(null))
        val earlier = cards.beginIndex(42, 1)
        val later = cards.beginIndex(42, 1)
        cards.recordMark(42, 3, LoadState.Ready(null))
        later(mapOf(1L to favorite, 3L to watched))
        earlier(mapOf(1L to watched))
        assertEquals(mapOf(1L to favorite, 2L to favorite), visible.marks)
        cards.recordMark(42, 2, LoadState.Ready(favorite))
        cards.beginIndex(42, 1)(mapOf(3L to watched))
        assertEquals(mapOf(3L to watched), visible.marks)
    }

    @Test
    fun firstSuccessfulRetryKeepsIndividualMarksThenManualRefreshPicksUpSiteRemoval() = runBlocking {
        var visible = CardMarksSnapshot()
        var attempts = 0
        val cards = ClientCardMarks({ CardMarksViewer(42, 0) }, { visible = it }, {
            if (++attempts == 1) error("offline")
            emptyMap()
        })
        cards.synchronize()
        cards.recordMark(42, 2, LoadState.Ready(watched))
        assertFalse(visible.complete)
        cards.synchronize()
        assertTrue(visible.complete)
        assertEquals(watched, visible.marks[2])
        cards.synchronize(refresh = true)
        assertTrue(visible.marks.isEmpty())
    }
}
